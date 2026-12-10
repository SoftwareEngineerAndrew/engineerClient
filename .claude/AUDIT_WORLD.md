# Audit report: 3D world except entity models (read-only, perf-waves @ f2b08a0b)
  
  ## Scope and sources
  - I audited systems 1, 2, 4 and 6 myself, checking the code against the decompiled Sodium 0.9.4 tree at `C:\Users\jonah\AppData\Local\Temp\claude\s\534947033468\scratchpad\sodium\out\` and against vanilla bytecode via javap.
  - Systems 3 (Terrain MDI) and 5 (World Overlays) went to two sub-agents. I re-checked one key claim from each (Overlays V1 and Terrain B1); both are correct.
  - Nothing in the repo was edited, built or committed.
  
  ## How the user's Sodium is set up (needed for rule 3)
  - Sodium's own default for chunk-build defer mode is **ALWAYS**: `SodiumOptions.java:102 chunkBuildDeferMode = DeferMode.ALWAYS`. Under ALWAYS, important rebuilds are never waited for.
  - The TEST instance's `sodium-options.json` has `"chunk_build_defer_mode": "ONE_FRAME"`. The ONE_FRAME baseline below is the user's own config, not Sodium's default.
  - `terrain_sorting_enabled` is false, so sort tasks are OFF.
  
  ---
  
  ## 1. Chunk Build Engine (`ChunkBuildEngine.kt`, `ChunkBuildState.java`, `ChunkBuildManagerMixin.java`)
  
  ### CONTRACT VIOLATIONS
  
  **C1-1: Refresh-deadline waits can show a player-changed block up to one frame interval later than ONE_FRAME. HIGH, on by default (`ChunkBuildEngine.kt:38`).**
  - What vanilla Sodium does on frame N+1 (`RenderSectionManager.updateChunks` 618-640): it blocks on frame N's ONE_FRAME set. The mesh is then uploaded by `processChunkBuilds` in that same `setupTerrain` (`SodiumWorldRenderer.java:199-201`), so the change is on frame N+1, presented at about t0+B+R.
    - t0 = frame N's start, B = build time, R = render time.
  - What the deadline does (`ChunkBuildManagerMixin.java:102-168`): it skips the wait unless `now + lastFrameInterval >= t0 + P`, where P is the refresh period (`ChunkBuildState.java:157-165`). The mesh then lands on the first frame that *starts* after the job finishes.
    - Results are still collected every frame, which bounds the loss.
    - That frame can start up to one frame interval I after completion. On screen, the change appears up to I later than with ONE_FRAME, and in frame terms it is N+1+⌈B/I⌉ instead of N+1.
  - Why "submit + one refresh period" is the wrong model: the next vblank can fall anywhere in (t0, t0+P]. With a fraction ≈ I/P of events (about 7% at 2000 fps / 144 Hz), a vblank lands in that window and the block change shows **one whole refresh (6.9 ms) late**. With tearing (immediate present) it is late on part of the screen every time.
  - Inert cases:
    - Vsync, or any cap where I ≥ P/2: `due()` is true on N+1, so it behaves the same as ONE_FRAME.
    - Sodium's real default (ALWAYS): there is no ONE_FRAME set. Against ALWAYS it is never later.
  - Fix (end architecture): a late-latch.
    - Don't wait at `updateChunks` HEAD. Move the carried-set wait and a second `processChunkBuilds` to just before the terrain pass is recorded, after entity extraction.
    - For a section already in the lists whose render-pass flags are unchanged (most player block edits), this gives zero added latency and hides the build behind extraction work.
    - If the flags changed, re-run `finalizeRenderLists` for that case.
  - Interim: until then, either default the switch off or say "up to one frame later" in its description.
  
  **C1-2: Pre-mesh competes with visible rebuilds that the server causes. LOW-MEDIUM, on by default (`:41`), only while the grid is filling.**
  - Pre-mesh jobs are non-important and go to the back of the queue (`ChunkJobQueue.add`). They use up `deferredCollector`'s remaining-duration budget (`ChunkBuildManagerMixin.java:231-246`).
  - That budget is `threads*avgFrame − queued` (`ChunkBuilder.getTotalRemainingDuration`). Next frame, Sodium's own visible deferred tasks get less budget, and server-driven visible rebuilds (doors opened by others, levers, ghost-block reverts) queue behind pre-mesh jobs that haven't started.
  - Delay is at most about one frame of build work, during the burst after entering the dungeon.
  - Fix: a separate idle-priority lane that workers only take from when Sodium's queue is empty, and that is not counted in `getJobDurationSum`.
  
  ### BUGS
  - **C1-3 (LOW): the hang-free await can return early.**
    - `ChunkBuildState.await/complete` (`:180-228`) leave out cancelled jobs, including jobs that *started* and then got cancelled.
    - A started-then-cancelled meshing task that gets past its last cancellation check (`ChunkBuilderMeshingTask.java:105,167`) still releases a permit (`ChunkJobCollector.onJobFinished`).
    - `acquire(need)` / `complete()` can then succeed while a real job is still running, and that block change shows late.
    - Needs a chunk unload inside the same blocking set, so it is rare.
    - Fix: make every job exit path release exactly one permit (inject at `ChunkJobTyped.execute` on the null-return path, and on `setCancelled` when not started). The semaphore is then exact and Sodium's own hang is fixed at the root.
  - **The "Sodium hang on cancelled jobs" claim is VERIFIED.**
    - `awaitCompletion` acquires `submitted.size()` permits.
    - `ChunkJobTyped.execute` never calls the consumer when the job was cancelled before it started, or when the task returns null after a cancel.
    - `RenderSection.delete` (`:122-129`) cancels running jobs.
    - `processChunkEvents` (which runs `onChunkRemoved`) runs at `setupTerrain` HEAD (`SodiumWorldRenderer.java:147`), before N+1's `updateChunks` awaits N's ONE_FRAME set.
    - The carried deadline sets widen that window from 1 frame to several.
  - **Kept arena / ring buffers after a warp: no new hazard class.**
    - Sodium already reuses freed arena buffers the same way inside a session (`ArenaAggregator.freeBuffers` / `getBufferOfSizeAtLeast`). Reusing them after a warp is equally safe.
    - The ring is safe because the next renderer's first `prepareRender` waits on the fence before any write.
    - Real issue (LOW): up to 8 arenas (up to 256 MB each) plus the ring stay held in VRAM while on the title screen or in limbo, until the next renderer starts or the switch is turned off (`SodiumRendererPool.java`). Free the pool on disconnect, `setLevel(null)`.
  - **Pre-mesh correctness is OK.**
    - Same `submitSectionTask` path as Sodium; the queue is cleared on `destroy`.
    - Sections join the queue through `onSectionAdded` and `scheduleRebuild`.
    - The fallback walk delegates to `VisibleChunkCollector.visit`, so it still applies the room mask.
  - **Stale-graph fallback epochs are OK.**
    - One `findVisible` per `CullTask`, and a new task is scheduled only after the previous one is consumed (`RenderSectionManager.java:247-260`).
  
  ### LOSSLESS PERF
  - **C1-4 (MEDIUM): each pre-mesh result dirties Sodium's graph.**
    - `setRenderState` always reports change bit 1 (a new `visibilityData` array, `RenderSection.java:143`), then `markGraphDirty` is called.
    - During the pre-mesh burst this means one async graph pass per frame. While a pass is pending and `syncRender` is true, `finalizeRenderLists` also runs the full frustum walk (`renderOutOfGraph`) every frame.
    - Fix: skip `markGraphDirty` when every changed section is in a mask-culled column. Mask growth already forces a graph update.
  
  ---
  
  ## 2. Chunk culling (`CullState`, `DungeonCullEngine`, `PortalRule`, `PortalBfs`, `LinkTable`, Sodium cull mixins)
  
  ### CONTRACT VIOLATIONS
  
  **C2-1: The sightline solver uses the base FOV option, not the real FOV. CRITICAL, on by default.**
  - `ChunkCulling.kt:134` and `DungeonCullEngine.kt:83` pass `mc.options.fov().get()`.
  - The real FOV is option × `fovModifier`, clamped to 0.1..1.5 (javap `Camera.tickFov`/`calculateFov`). `getFieldOfViewModifier` scales with movement speed (`(speed/walk+1)/2`), and FOV Effects defaults to 1.0.
  - The solver uses option + 15° (`PortalRule.kt:112`). At FOV 70 that is 85°, while any SkyBlock player above about 143 speed actually sees up to 105°.
  - What the player sees: a band about 8-10° wide at each screen edge where rooms behind doorways are not drawn. Through those doorways you see sky or fog, plus missing chests, skulls and particles.
    - The same mask feeds the block-entity filter, particle cull, and the Sodium `isBoxVisible` entity cull (`ChunkCullingFrameMixin`).
  - Also: `fov` and `aspect` are not in the re-solve key (`DungeonCullEngine.kt:117-130`), so a window resize or a speed change does not re-solve until the camera turns.
  - Fix: pass `camera.getFov()` (and the real projection), and put the effective FOV and aspect in the re-solve key.
  
  **C2-2: How much is culled depends on guessed geometry. MEDIUM, on by default, residual risk.**
  - Visibility rests on guessed values: margin 1.5, extra FOV 15°, roof Y 105, max 5 doorway hops, GAP meaning "solid wall".
  - Moving within the same block (up to 1.73 blocks) does not re-solve (block-level key), but the margin only covers 1.5 blocks.
  - Fix: precompute room-to-room visibility offline from the known Hypixel room shapes in dungeonpack, per door state, instead of a runtime frustum with guessed margins.
  - Instrumentation: a frame-level tripwire that counts kept-vs-culled disagreements against a ray-cast check on sampled frames.
  
  ### Event / timing answers (no violation found)
  - **Door open (door block → barrier → air):**
    - Barrier is not `isSolidRender`, so step 1 already reads as OPEN (`DungeonCullEngine.kt:228`).
    - `sendBlockUpdated`, then `graphVersion++`, then a re-solve in the *same frame's* `prepareFrame`, then `needsGraphUpdate` + stale-graph fallback (a frustum walk, filtered by the room mask).
    - The revealed room is listed the frame the block changes, as long as its sections are built; pre-mesh makes sure of that.
  - **Teleport, leap, camera jump:** the mask is recomputed from this frame's camera before the lists; the fallback covers the async graph.
  - **Mask change mid-pass:** the mask is snapshotted per pass, and the epoch ordering is correct.
  - **Hidden-room rendering:** identical to vanilla when the room really is hidden. Sodium already exempts glowing and name-tagged entities before `isBoxVisible`.
  - **Risk if pre-mesh is off and culling is on:** culled rooms are never built (the BFS prune), so leaping into them shows holes more often than vanilla.
  
  ### BUGS
  - LOW: the correctness hooks use `require = 0` (`ChunkCullingFrameMixin`, `ChunkCullingOcclusionMixin`, `ChunkCullingCollectorMixin`). If a target changes, the mask can go stale with no error. Make them required and add a loud tripwire.
  - LOW: the "Keep Nearby" radius (`16.0`, `ParticleCulling.kt:80,93`) is a guessed constant that is not on the overlay or in config.
  
  ---
  
  ## 3. Terrain Draw MDI (sub-agent; B1 re-checked by me)
  - **No contract violations.**
    - Same shader `main()`, the same int→float region offset bits, and the same per-face commands as Sodium.
    - Translucent order is preserved (draws inside one multi-draw-indirect keep their order).
    - Fade time sampled once per pass versus per region makes no visible difference.
    - Uses this frame's lists, so no added frame. On by default.
  - **B1 (MEDIUM, crash path):**
    - `TerrainMdiPipelines.compiled()` is called outside `tryRender`'s try (`TerrainMdiRenderer.java:110`, confirmed).
    - A synchronous throw in `derive`/`compilePipeline`/`getShader` goes up into Sodium's render and repeats every frame.
    - Fix: guard it, mark the entry failed, fall back.
  - **LOW:**
    - B2: a draw failing after earlier groups were issued makes Sodium redraw the pass, so translucent terrain blends twice for one frame.
    - B3: a null region index buffer on an indexed draw is never bound (`:243`); fall back explicitly.
    - B4: the capability probe doesn't check `shaderDrawParameters` (`:361`).
    - B5: twin pipelines leak whenever spherical fog is toggled (identity map, `TerrainMdiPipelines.java:128`).
    - B6: `gGeom`/`gIndex` and the ring are kept across world swaps.
  - **Perf P1 (MEDIUM):**
    - Polydium forces Sodium's `VK_INDIRECT` backend, so commands are copied twice per frame.
    - End architecture: stable region slots, a per-region origin/creation table written once, and a per-pass camera-int + time uniform. Then draw straight from Sodium's own ring slices.
  - **Perf P3:** GPU time for the MDI path is not measured; add it before claiming a win.
  
  ---
  
  ## 4. Block entities (`BlockEntityFilter`, Sodium/vanilla filter mixins, skull residency)
  
  ### CONTRACT VIOLATIONS
  
  **C4-1: Skull lighting is up to 10 ticks (500 ms) late. HIGH, on by default (Aeterna on, `gpuRetained` and `retainSkullBlocks` true).**
  - Cached and GPU-retained skulls keep `lastLightCoords`. Light is only rechecked every `Tunables.skullLightRecheck` = 10 ticks (`BlockEntityFilter.java:274-284`, `BlockEntityRenderDispatcherMixin.java:82,101`).
  - Vanilla re-reads light on every extract. Any light change (block broken, torch, light update) shows on cached skulls up to 500 ms later.
  - Fix (event-driven, also less work): hook the client light update per section (`ClientChunkCache.onLightUpdate(LightLayer, SectionPos)`), keep an index of residents by section, and invalidate and bump that same frame. Then delete the 10-tick sweep and its guessed constant.
  
  ### Other checks
  - Chest/skull latency otherwise: the cull key includes `visibleTiles` (changed same frame).
    - Block state, data, removal, destruction, animation and invalidate events all bump the version.
    - Vanilla only appends cached skulls when section visibility ≥ 0.3.
    - Sodium has no such gate. OK.
  - C2-1 (FOV) also culls chests and skulls in visible rooms at the screen edges.
  
  ---
  
  ## 5. World Overlays (sub-agent; V1 re-checked by me)
  - **V1 (HIGH, on by default, rule 3): DoorHighlight's cache key is missing its inputs.**
    - `doorsKey` (`DoorHighlight.kt:146`) only uses `locksEpoch`. That is bumped when the *counts* of DungeonScan doors or predicted doors change, and only in `TickEvent.End` (`:130-139`, confirmed).
    - A door added from the map packet appears up to 1 tick late.
    - A prediction with the same count but different doors (computed on a background thread), or a door whose type changes in place (`MapScan.kt:288`), stays stale until shadow verify catches it (up to 30 draws).
    - Fix: a content version on the sources, mixed into the key; or use `drawContent`.
  - **V2/V3 (LOW): draw-order changes.**
    - Retained see-through layers draw at HEAD of `executeSeeThrough`, ahead of old-path no-depth fills.
    - Retained translucent lines draw at RETURN of `executeTranslucent`.
    - Blend order differs where they overlap.
    - Fix: a pooled marker submit at the submission position.
  - **QUADS_OPAQUE:** only alpha-255 colours go there, so no colour change. Moving them into the SOLID phase only changes how they look behind translucent entities, which is more correct.
  - **Etherwarp and BlockOverlay: zero added latency.** They use this frame's `hitResult`/look angle and this frame's camera.
  - **Nothing in the overlay pipeline itself adds a frame.**
  - **`lateSkips` (MEDIUM bug):**
    - No overlay goes missing; a fresh submit replaces the skipped entry.
    - But a pool entry that is never drawn keeps `consumed=false` forever, so the pool grows without limit (`NoDepthFeatureRenderer.kt:79-103`).
    - Fix: a frame stamp and free everything per frame.
  - **Biggest perf item (HIGH gain):**
    - `improvedTransparency` defaults to false, so every translucent fill layer is refused from the GPU path (`OverlayGpuBatchManager.java:396`) and drawn on the CPU path.
    - End architecture: retained vertices plus a per-frame sorted index buffer.
  - **Other perf:** a new instance slab per frame (MEDIUM), byte copy loops, per-call lambdas and `GpuBufferSlice[]` allocations (LOW).
  - **LOW tech debt:** identity-hash keys in MapInfo and BlazeSolver; BossWaypoints keys on identity, so boxes edited in place go stale.
  
  ---
  
  ## 6. Items, particles, level swap
  
  **C6-1: Particle spawn culling depends on where the camera is looking. MEDIUM, on by default (Particle Culling + "Skip Room Spawns").**
  - `cullsSpawn` (`ParticleCulling.kt:72`, `adm/mixin/mixins/ClientLevelMixin.java:32`) never creates particles in tiles that are hidden *right now*.
  - `visibleTiles` depends on the camera's yaw (the sightline solver). Turn toward a room within a particle's lifetime and the particles vanilla would show are missing.
  - Fix: keep spawn culling only for rooms that are hidden whatever the view direction (closed doors / topology, no frustum), or drop spawn culling and keep only render culling.
  - C2-1 affects particles the same way.
  
  **ItemModelMemo (LOW): in-place edits are missed.**
  - The fast path at `ItemModelMemo.java:232` treats "same stack object + same count" as a hit.
  - A component change in place (same object) keeps a stale leaf.
  - `PatchedDataComponentMapMixin` already provides `aeterna$componentVersion()`; add it to the check.
  - Everything else matched vanilla: properties are evaluated every frame, in vanilla's order.
  
  **RetainedItemEngine:** the glint UV comes from the render type at draw time. The world-space normal and fog are rebuilt in the shader, which can differ by float rounding only. I did not audit it deeply.
  
  **LevelSwapCoalescer (on by default): no packet or visible effect found.**
  - Deferral only spans `processQueuedPackets`; the flush runs before `tick` and at extract HEAD.
  - The new Sodium renderer meshes everything from scratch, so block updates routed to the old renderer are harmless.
  - LOW risks:
    - Transient blocks or level events queued against the old extractor inside the swap batch.
    - `inPacketBatch` stays set if packet processing throws.
  
  **SodiumWorldSwapMixin (LOW):**
  - A real `reload()` (an option change or resource reload) that lands after `initRenderer` but before the first `setupTerrain` is cancelled, as long as render distance matches.
  - Settings tied to the renderer (mesh format, sort mode) could then go stale.
  - Fix: compare a hash of the renderer-relevant options/resources instead of the "fresh" flag.
  
  **Visibility particle hides:** default ON ("Hide Block Break/Smoke/Explosion"). This is a RENDER QoL module with plainly named toggles, not a perf feature, so it is out of contract scope. Noted only.
  
  ---
  
  ## Ranked list
  1. **CRITICAL** C2-1: culling uses the base FOV, not the real FOV, so rooms, block entities and particles near screen edges vanish (default on).
  2. **HIGH** C1-1: deadline waits put player block changes up to one frame interval late (about 7% of events miss a refresh by 6.9 ms) under the user's ONE_FRAME setting. Fix: late-latch.
  3. **HIGH** C4-1: skull light up to 10 ticks late. Fix: event-driven per-section light invalidation.
  4. **HIGH** V1: DoorHighlight key missing door content, so doors are 1 tick late or stale up to 30 draws.
  5. **HIGH (perf)**: overlay translucent fills always go to the CPU path under classic transparency.
  6. **MEDIUM** C6-1: particle spawn culling based on the current view drops particles you turn toward.
  7. **MEDIUM** C2-2: guessed-geometry culling. End architecture: offline per-room visibility (PVS) plus a ray-cast tripwire.
  8. **MEDIUM** Terrain B1: pipeline exception escapes the fallback (crash every frame).
  9. **MEDIUM** C1-4: pre-mesh results dirty Sodium's graph, causing a pass (and often a frustum walk) every frame during the burst.
  10. **MEDIUM** NoDepthSubmit pool leak; Terrain P1 double command copy.
  11. **LOW-MEDIUM** C1-2: pre-mesh delays visible non-player rebuilds (idle-priority lane).
  12. **LOW**:
      - C1-3: await counts started-then-cancelled jobs (fix the semaphore at the root).
      - VRAM pool held on the title screen.
      - ItemModelMemo ignores the component version.
      - SodiumWorldSwapMixin skips a real reload.
      - `require=0` on cull hooks.
      - Terrain B2-B6.
      - Overlay V2/V3, identity-hash keys.
      - Particle near-radius constant not surfaced.
      - LevelSwapCoalescer edge cases.
  
  **Verified as claimed:** the Sodium hang on cancelled jobs; kept arena buffers being as safe as Sodium's own reuse; same-frame mask on door, teleport and leap; the barrier step counting as open; MDI giving the same output in the same frame; Etherwarp and BlockOverlay having zero added latency.
