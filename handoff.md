# Handoff: EngineerClient audit, bugs and performance work

- **Date:** 2026-12-09
- **Branch:** `claude/pensive-archimedes-613z61`
- **Base commit:** `5371a2b` (Fix double ew sound bug after sound improvements)
- **State:** audit only. No source files were changed.

## What this is
This is a static audit of the whole mod (~169k lines of Kotlin/Java in `src/`): the Aeterna render engine, the Retained HUD Cache, Sodium/Polydium/culling integration, vanilla mixins, gameplay features, and the lossless logger, ADR and upload code. Six reviewers each covered one subsystem. The highest-impact claims were then re-checked against the code by hand; those are marked ✔.

Items marked **PLAUSIBLE** depend on vanilla 26.3 or Sodium internals that aren't in the repo. Confirm those in game, or with `javap`/decompiled sources, before fixing them.

## Before you start
- **Read `AGENTS.md` and `CLAUDE.md`.** Every HUD must go through `Module.HUD(...)` and have a zero-allocation `stateHash` that returns `0L` when idle. `HudRetainedCacheMixin` priority must stay above 1000, which is pinned by `test/aeterna/gpu/RetainedArchitectureTest.java`.
- **Build:** you need Gradle 9.4 or later (CI uses 9.8.0) and JDK 25. The container this audit ran in only had Gradle 8.14, so nothing was compiled or tested. `gradle build` never runs tests; CI runs `gradle test` separately.
- **Commits:** use the development branch above. Don't open a PR unless asked.

## Suggested order of work

Each step lists what "done" means.

1. **HUD rebuild budget**
   - **Where:** `src/aeterna/gui/RetainedHudCache.java:329-408` ✔
   - **Do:** stagger rebuilds only while several layers have `!hasContent`. Otherwise rebuild every dirty layer, or go oldest-first. Captures that submitted nothing must not spend the budget (`flushCapturedLayer` at `:655`).
   - **Done when:** chat and scoreboard update every tick while splits are counting at 60 FPS, and no layer stays blank for more than one frame after a warp.
2. **One threading contract for packet events**
   - **Where:** `adm/mixin/mixins/ConnectionMixin.java:18`, `ClientPacketListenerMixin.java:24`, `adm/utils/ServerUtils.kt:88`
   - **Do:** add a client-thread `TickEvent.ServerClient`, posted once per server tick from a single `mc.execute`. Move the state-changing `TickEvent.Server` listeners onto it: TerracottaTimer, WitherDragons/DragonCheck, TickTimers, I4Complete, DungeonSplits and others.
   - **Also:** fix `terminals/TerminalUtils.kt:83-88` ✔ (it writes the inventory on netty) and `adm/events/EventDispatcher.kt:66-73` (it does a world lookup on netty).
3. **Integrated-server leakage**
   - **Where:** `LivingEntityMixin`, `EntityMixin`, `SynchedEntityDataMixin`, `AbstractContainerMenuMixin`
   - **Do:** guard each on `level().isClientSide()` before allocating the event. Filter `ConnectionMixin` on `PacketFlow`.
   - **Also:** replace `mixin/core/BlockUpdateServerThreadMixin.java` with an `isClientSide()` check in `LevelChunkMixin.onBlockChange`. That mixin likely never applies, because `postAndCatch` is an interface default method (`adm/events/core/Event.kt:7`) ✔; confirm with `javap -p`.
4. **Lossless encoder robustness**
   - **Where:** `AsyncEncoder.kt`
   - **Do:**
     - Make `parked` `@Volatile` ✔ (it is a plain var at `:53`).
     - Put `VarHandle.fullFence()` between `head.setRelease` and reading `parked`.
     - Make the worker use `parkNanos`.
     - Bound the full-ring spin at `:150-162`, then drop the event and mark the log lossy.
     - Log encoder exceptions; `Bus` is a stub, so they're swallowed now.
5. **Lossless privacy**
   - **Where:** `lossless/line/TextLog.kt:305-330`, `You.kt:120-122,203-209`
   - **Do:** filter private and guild chat as ADR does (`UploadPacker.privateChat`/`partyChat`). Drop or claim outgoing chat, command, sign and book packets. Update the description of the "Send Lossless Logs" setting (`adr/ADR.kt:75`).
6. **Sodium mixin safety**
   - **Do:** move `Sodium*Mixin` out of the required `aeterna.mixins.json` (it has `defaultRequire: 1`), or add `require = 0`. Add a Sodium version check to `AeternaMixinPlugin` and a version range to `fabric.mod.json`.
7. **Culling correctness**
   - `ChunkCullingOcclusionMixin.java:34-37`: don't prune sections that are unbuilt or dirty, because rooms pop in when a door opens.
   - Use the FOV actually rendered, not `options.fov()`: `ChunkCulling.kt:79`, `DungeonCullEngine.kt:97`, `PortalRule.kt:102`.
   - Make "Keep Starred Mobs" read the linked nametag stand.
   - Make disabling the module force a graph refresh.
8. **Quick wins**
   - `DeadPlayers.kt:21-27` ✔: use `EventDispatcher.chatText()`.
   - `release.yml`: make the `release` job `needs: test` ✔.
   - `VanillaChunkCullingMixin.java:56-61`: use `removeIf`.
   - Wrap each `ConfigMigration` step in its own try, and back the file up first.
9. **Performance opportunities.** See section 7 of the findings and the Opportunities lists in each section.

---

# Detailed findings
## 0. Top 12 to fix first

| # | Area | Issue | Where |
|---|---|---|---|
| 1 ✔ | HUD cache | A budget of one rebuild per frame, in a fixed order, starves the later layers. Chat, scoreboard and titles freeze while splits count at about 60 FPS or below. | `aeterna/gui/RetainedHudCache.java:329-408` |
| 2 ✔ | Threads | A netty-thread handler writes the player inventory (`inventoryMenu.setItem`). | `terminals/TerminalUtils.kt:83-88` |
| 3 | Threads | `PacketEvent.Receive` and `TickEvent.Server` run on netty for normal packets but on the main thread for bundle sub-packets. About 27 listeners change plain fields from both threads (TerracottaTimer, WitherDragons/DragonCheck, TickTimers, I4Complete). | `adm/mixin/mixins/ConnectionMixin.java:18`, `ClientPacketListenerMixin.java:24`, `adm/utils/ServerUtils.kt:88` |
| 4 | Integrated server | Common-side mixins (`LivingEntityMixin`, `EntityMixin`, `SynchedEntityDataMixin`, `ConnectionMixin`, …) also fire for the P3 Sim / ADS integrated server. `Visibility.kt:356` even `remove()`s server armor stands. | `adm/mixin/mixins/LivingEntityMixin.java:16` |
| 5 ✔ | Lossless | The SPSC park/unpark handshake can lose a wakeup: `parked` is a plain `var`, with no volatile write and no StoreLoad fence. Shutdown then waits 10 s and the run is lost. | `lossless/.../AsyncEncoder.kt:53,171-173,287-290` |
| 6 | Lossless | The game thread spins forever on a full ring if the worker dies. | `AsyncEncoder.kt:150-162` |
| 7 | Privacy | The lossless upload includes DMs, guild and party chat, plus your own outgoing chat and commands (as RawPacket). ADR filters private chat, lossless doesn't. The setting is opt-in ✔ but its description says nothing about chat. | `lossless/line/TextLog.kt:305-330`, `You.kt:120-122` |
| 8 | Sodium | Sodium-internal mixins sit in the *required* `aeterna.mixins.json` with `defaultRequire: 1` and no version gate. A Sodium update that changes a signature crashes the game at class load. | `resources/aeterna.mixins.json`, `aeterna/mixin/Sodium*.java` |
| 9 | Culling | Occlusion pruning cancels `visitNode`, so hidden rooms never get meshed. Rooms pop in when a door opens. | `mixin/sodium/ChunkCullingOcclusionMixin.java:34-37` |
| 10 | Culling | The sightline FOV uses `options.fov()` and ignores dynamic FOV (speed), so the room edges cull at high speed. | `culling/ChunkCulling.kt:79`, `DungeonCullEngine.kt:97`, `PortalRule.kt:102` |
| 11 ✔ | Chat | DeadPlayers matches raw text that still has `§` codes, so the instant death and revive signal never fires. Use `EventDispatcher.chatText()`. | `DeadPlayers.kt:21-27` |
| 12 | HUD cache | PosePov queues GUI elements before the HUD, and they get baked into a cached layer, leaving a frozen POV image over the live views. | `RetainedHudCache.java:238,651-692`, `pov/PosePov.kt:111,509` |

CI: `release.yml`'s `release` job has no `needs: test`, so a jar is published even when tests fail ✔.

---

## 1. Retained HUD Cache and HUDs

All of the ~98 `HUD(...)` call sites have a `stateHash`, and no HUD is registered raw. The problems are in the cache itself.

**Critical**
- **Rebuild budget starvation ✔** (`RetainedHudCache.java:329-408`)
  - `rebuildBudget = 1` applies on every frame, in the order hotbar → third-party → eng-static → eng-slow → eng-fast → static-packets.
  - Third-party is dirty every tick, and an empty capture still spends the budget (`flushCapturedLayer` returns true at `:655`).
  - `SplitsLook` uses `countWhile`, so eng-fast is dirty at 60 Hz.
  - Result: at ≤60 FPS during a run, static-packets (chat, scoreboard, titles) almost never rebuilds. At ≤20 FPS nothing past third-party rebuilds. After `invalidateAll` (every warp) the later layers stay blank for several frames.
  - Fix: only stagger while several layers have `!hasContent`. Otherwise rebuild every dirty layer, or go oldest-first. Don't charge empty captures to the budget.
- **Foreign GUI elements baked into the cache** (`:238`, `:651-692`)
  - PosePov adds fills and blits to `guiRenderState` before the HUD runs, and the capture flushes them into a layer texture.
  - Fix: bypass the cache, or stash and restore the pending elements, when `aeterna$hasSubmittedElements()` is already true at `beginMainHudFrame`.

**High**
- **POV state missing from fingerprints.** `PosePov.covering`/`hidesHud` is in none of the hotbar, static or engineer fingerprints, so cached chat, hotbar and map draw over POV views, or stay empty afterwards (`PosePov.kt:287,291`, `CoreHuds.kt:23`, `EngineerHudCache.kt:264`).
- **`invalidate()` blanks layers instead of keeping stale content.** Layers flash on every warp, GUI-scale change, F1 and HudEditor exit. Drag-resizing reallocates seven full-res targets per frame. Fix: add a separate `dirty` flag, keep blitting the old texture, and reallocate lazily.
- **Third-party elements around vanilla elements freeze (PLAUSIBLE).** Fabric elements attached before/after HOTBAR, CHAT, SCOREBOARD and similar render inside the hotbar or static capture, so they only refresh when the vanilla state changes, not at 20 FPS (`HudRetainedCacheMixin.java:52-96`).
- **CME retry in the map draw is undone straight away.** It is overwritten by `flushCapturedLayer` setting `hasContent=true` (`MapSizes.kt:79`, `LcmStyle.kt:120`).

**Medium**
- **Blit UVs.** `x/guiW` with `guiW = ceil(fb/scale)` resamples by about 0.15% at 1366×768 or 1600×900 at scale 3, so glyph columns are duplicated or dropped (`:497-519`). Use `x*scale/fbW`.
- **Hotbar scroll lag.** The hotbar fingerprint is computed once per tick, so a scroll-wheel slot change shows up to 50 ms late (`:294-300`).
- **Chat fingerprint.**
  - The fade window is hard-coded to 179-205 ticks.
  - Only 20 lines are scanned, which isn't enough at a small chat scale.
  - Chat opacity, scale, width and spacing settings are not hashed (`:884-902`).
- **Attack indicator.** `HudCrosshairMixin` cancels `extractCrosshair` and loses the attack indicator. It also uses the non-inverting pipeline (`:209-232`).
- **Tier-change flicker.** A widget is missing for a frame when it changes tier, because the two layers rebuild on different frames (`EngineerHudCache.kt:305-328`).
- **VRAM.** There are seven full-res RGBA8 + **D32** targets: about 464 MB at 4K and about 206 MB at 1440p. Drop the depth attachment (PLAUSIBLE that GUI needs none) and size targets to the tight bounds (`:677`).
- **Composite rebuilds.** The composite is rebuilt on every fast-layer change, at 60 Hz with splits. Blit the fast layer directly instead (`:412-414`).
- **`GuiTextCache` misses.**
  - Transient `FormattedCharSequence`s are keyed by identity, so they always miss but still allocate and evict.
  - There is no font-generation check, so Force Unicode leaves stale glyphs (`GuiTextCache.java:109-142`).
- **`GuiItemCache` key (PLAUSIBLE impact).** The `custom_data` scan matches `"custom_data"` but not `"minecraft:custom_data"` (`GuiItemCache.java:144`).

**Low**
- `DungeonSplits.lag()` takes a lock and boxes `Long` on each hash call (`DungeonSplits.kt:686`).
- Overlays are never actually cached: they draw live every frame and are hashed three times. This contradicts AGENTS.md rule 3 (`EngineerHudCache.kt:113-128`).
- `Performance.kt:356-388` HUD hash is non-zero when every metric is off (it breaks the 0L-when-idle rule).
- `ChunkCulling.kt:50-53` HUD hashes the tick bucket instead of the numbers shown.
- Boss-bar colour and style are not in the static hash.
- Effect blink is sampled at `hudTick/5`.
- `InvincibilityTimer.kt:61` hashes `identityHashCode(wornMask())`, which changes whenever Hypixel resends the armour.
- Dead code: `editing`, and `screen === HudManager` (`EngineerHudCache.kt:193-194`).

**Opportunities**
- Skip the third-party capture when no foreign Fabric elements are registered.
- Clear only the old and new tight-bounds rectangles instead of the whole target.
- Give FAST widgets their own sub-targets, so one 60 Hz timer doesn't redraw every FAST widget.
- Make the budget FPS-aware.

---

## 2. Aeterna render engine

**High**
- **Rigid-mesh normals.** `RigidGpuBatchManager` turns both positions *and normals* back to yaw 0, but only rotates the model-view at draw time. Skulls and armor-stand items at any other yaw get lit as if they faced yaw 0 (`RigidGpuBatchManager.java:358-371,267-274`).
- **Matrix references in dynamic uniforms (PLAUSIBLE).** Mutable per-cell or pooled matrices are passed by reference, although `RenderTypePrepareMixin.java:84` itself warns that `DynamicGpuDataStorageMapped` keeps the reference. Risk: stale "same as last" slices. Affected: `GpuRegionBatchManager.java:302-303,334,416` and `DynamicTransformBatcher.java:44`.
- **Glow outlines (PLAUSIBLE).** `VertexReplay.beginModel` and `ItemGpuBatchManager.tryBeginModel` skip `prepareModel` without checking `outlineColor` (`tryBeginItem` does check it), so glowing ESP mobs and their held models can lose their outline.

**Medium**
- **Slab allocators.** `GpuVertexSlabPool` and `HologramGpuBatchManager` are bump allocators. One long-lived mesh pins a whole 256 KiB slab, so VRAM grows over a session. `allocateSlab` also replaces a full slab without retiring it.
- **`GpuRetainedPool.closeAll()` doesn't close slabs.** It re-queues them, and the device-close path never calls `clearAllCaches()`, so there are VMA leaks at shutdown (`GpuRetainedPool.java:191-222`, `ProfVulkanDeviceMixin:46`).
- **Nested `beginRecord`.** It pushes unconditionally, but the early-return path skips `endRecord`. That corrupts the record stack and allocates a `Recorder` per entity from then on (`SubmitReplay.java:381-414`, `EntityRenderDispatcherSubmitMixin.java:36-42`).
- **Frozen idle animation.** `ageInTicks` isn't refreshed for `staticPose`, so idle arm-bob freezes for up to 1200 ticks and then snaps (`RenderStateCache.java:240-245`).
- **`SynchedEntityDataMixin` over-invalidates.** It invalidates geometry on every accessor, health included, which demotes RETAINED_GPU, waits 10 ticks and re-uploads the whole cell. Whitelist the accessors that affect rendering (`:66-95`).
- **Translucent cells unsorted.** Translucent retained cells are drawn unsorted, after vanilla translucent geometry (`GpuRegionBatchManager.java:380-460`).
- **Missing level-frame guard.** The water-mask and outline phases have no `aeterna$isLevelFrame()` guard, so they can draw into the hand or picture-in-picture frames (`PreparedFrameGpuMixin.java:62-77`).
- **Font changes.** `TextLayoutCache` and NameTag/hologram meshes aren't cleared on font changes made without a resource reload, such as Force Unicode.
- **Rejected captures.** `ItemGpuBatchManager.endCapture` allocates two byte arrays and inverts matrices before rejecting the mesh for having fewer than 96 vertices. Check first, and keep a negative cache (`:399-407`).

**Low**
- `unloadChunk` scans every cell with `ArrayList.remove`, which is O(chunks×cells) on a warp.
- `HologramGpuBatchManager.retireMesh` uses `ALL_MESHES.remove`, which is O(n).
- Hologram mesh phase is fixed at upload and isn't redone when OIT is toggled.
- `DynamicTransformBatcher` allocates a `Transform` per draw.
- `Diagnostics` boxes `Long` and builds strings in hot paths.
- `Aeterna.toggle` syncs and saves the config twice.

**Opportunities**
- **Instanced draws** for residents that share a `RigidMesh`, with transforms in an SSBO. Hundreds of identical skull stands would become one draw.
- **Incremental cell updates:** keep per-resident spans with a free list, and use `multiDrawIndexed`/indirect, which the backend already exposes, for partial-cull runs.
- **One retirement fence per frame** instead of one per buffer, and a persistent-mapped upload ring instead of copying heap → direct → staging.
- **Light per draw:** take the lightmap out of Item/VertexReplay keys and pass it per draw, so held items on moving mobs don't create a new mesh at every light level.

---

## 3. Sodium / Polydium / culling

**High**
- **Sodium mixins are unguarded** (see Top 12 #8). Move them to the non-required `engineerclient.sodium.mixins.json`, or add `require = 0`. Check the Sodium version in `AeternaMixinPlugin`, and declare a supported range in `fabric.mod.json` (`recommends`/`breaks`).
- **Hidden rooms are never meshed** (`visitNode` cancel, #9). Prune only sections that are built and clean, and let dirty or unbuilt ones through to be meshed. The collector cancel still keeps them from being drawn. Better still, pre-mesh one closed door ahead.
- **Dynamic FOV is ignored** (#10). Use the FOV actually rendered (`GameRenderer.getFov` or Sodium's viewport) and keep the margin on top.

**Medium**
- **Disabling Chunk Culling doesn't redraw while you stand still.** `onDisable` nulls `mask`, so `update()` sees no change, and the vanilla `vanillaDirty` flag is never consumed (`ChunkCulling.kt:60-65`, `DungeonCullEngine.kt:163-167`).
- **`DungeonCullEngine.reset()` only runs via Chunk Culling's listeners.** With Chunk Culling off but Entity or Particle Culling on, `LinkCache.level` keeps the old `ClientLevel` alive. That's a memory leak.
- **"Keep Starred Mobs" checks the wrong entity.** It checks the mob's own name, but the ✯ is on the linked armor-stand nametag. The mob is culled and the nametag floats (`EntityCulling.kt:106`).
- **`ChunkCullingFrameMixin.cullsBox` ignores Entity Culling.** It skips Entity Culling's keep rules and its toggle, and it applies to every Sodium `isBoxVisible` caller (`:30-37`). Gate it on `EntityCulling.dungeonCullActive`.
- **Shared mixin class.** `ChunkCullingFrameMixin` shares one class between its `@Shadow` fields and injectors. If one shadow fails, the graph refresh is lost while pruning keeps running. Split the class, and make pruning require `CullState.frameHook`, which is set but never read.
- **Off-grid chunks are culled.** `TileRule.keeps` returns false outside the 6×6 grid, unlike `keepsBlock`, so terrain can flash out during the boss transition (PLAUSIBLE).
- **Stale world-swap window (PLAUSIBLE).** The `SodiumWorldSwapMixin` 250 ms window can swallow a legitimate `reload()`.

**Low**
- A volatile store on every visited section (`CullState.kt:31-33`): use `if (!sodiumHook) sodiumHook = true`.
- In `ChunkCullingOcclusionMixin`, read `CullState.mask` once, before the interface calls.
- `VanillaChunkCullingMixin.java:56-61` uses a reverse `ArrayList.remove(i)` loop, which is O(n²). Use `removeIf`.
- The "sections" HUD statistic is always about 0, and PerfMonitor reads vanilla `visibleSections()` under Sodium.
- The "nothing changed" shortcut ignores window resize and `LinkCache` time-to-live.
- Ambient-particle culling skips the keep-nearby radius (`aeterna/mixin/ClientLevelMixin.java:265`).
- Polydium is detected two ways: `Class.forName` in ModCompat (which loads and transforms the class early) and `getResource` in the plugin. Use `getResource` in both.

**Sodium / Polydium opportunities**
- Answer column emptiness from the `WORLD_SURFACE` heightmap instead of scanning `getBlockState` per section (`DungeonCullEngine.kt:219-228`).
- Pre-mesh one door ahead (see above).
- Give `engineerclient.sodium.mixins.json` a plugin that checks the Sodium version and logs which of the four hooks applied, so silent no-ops show up.
- Skip culling work in Iris's shadow pass (`IrisApi.isRenderingShadowPass()`); otherwise `prepareFrame` may run twice per frame.
- Cache `isBoxVisible` per cell or section in `SpatialVisibilityCache` (`:804-806`), or use Sodium's `isSectionVisible`.
- `StagedBufferWarmPool` and Polydium's 60-frame eviction both manage the same buffer pool. When Polydium is present, defer to it or tune the warm pool's time-to-live.
- Polydium's text cache and entity-renderer cache already switch off Aeterna's matching mixins, which is good. Extend the same "defer to Polydium" check to the GuiTextCache font-generation fix.

---

## 4. Mixins and vanilla hot paths

**Critical / High**
- **TerminalUtils netty write** (#2). Cancel on netty, then `mc.execute { setItem }`.
- **One event, two threads** (#3). Pick one contract: either always netty, with a single `TickEvent.ServerClient` posted from one `mc.execute` per tick, or walk `subPackets()` in `channelRead0`. That one change also fixes the races in sections 5.3 and 5.4.
- **Common-side mixins hit the integrated server** (#4). Guard on `level().isClientSide()` before allocating the event.
- **`BlockUpdateServerThreadMixin` likely never applies (PLAUSIBLE).** It targets `BlockUpdateEvent.postAndCatch()Z`, but that is an interface default method (`adm/events/core/Event.kt:7`), and `BlockUpdateEvent` doesn't override it ✔. Core's `defaultRequire: 0` hides the failed injection, so sim block updates are posted twice, once from the server thread. Fix: check `isClientSide()` in `LevelChunkMixin.onBlockChange`, and confirm with `javap`.
- **`EventDispatcher.kt:66-73`** calls `level.getEntity()` and `hoverName.string` on netty for `TakeItemEntity`.

**Medium**
- **ConnectionMixin and the integrated server's own connections.** In SP it also sees them, so serverbound traffic inflates `ServerUtils` tick counts. Filter on `PacketFlow`.
- **ScoreboardSidebarMixin** cancels `displayScoreboardSidebar` at HEAD, which breaks other sidebar mods.
- **`@Redirect`s that will clash with other mods:** `ItemFoilMixin`, `ArmorFoilMixin`, `TerminalNumberMixin` (`itemDecorations`), `BlurRadiusMixin`, `ScreenTweaksBlindnessSkyMixin`. Use `@WrapOperation`/`@ModifyExpressionValue`.
- **EarlyClick** sends `ServerboundUseItemOnPacket` without `ensureHasSentCarriedItem()`, so the server can use the wrong slot.
- **Brittle `require=0` targets:** `SecretItemChimeMixin` (anonymous `$3` class), `PersonalBestSimMixin` (`modMessage$default`), `TpMazeRenderMixin`. These are in-tree code, so hook them directly instead.
- **`PosePovRenderMixin`** cancels `GameRenderer.renderLevel` at HEAD, which skips Fabric world events and Iris begin/end-frame work (PLAUSIBLE).
- **ModTakeover** turns other mods' modules back off on every EC update. A non-boolean `enabled` value throws and retries on every launch.

**Low**
- `EarlyPickupMixin` allocates a `CallbackInfoReturnable` and boxes an `Integer` per entity per frame. Use `@ModifyReturnValue` with an `isEmpty` fast path.
- `ClientLevelMixin` allocates a CallbackInfo and a `ParticleEvent` per particle, and runs 5 listeners even when their features are off.
- `alwaysSendPing` sends about 20 ping packets a second, all the time.
- `YggdrasilSignatureIgnoreMixin` accepts unsigned properties JVM-wide. Scope it to the sim server.
- `AbstractContainerScreenMixin` and `ScreenMixin` post events every frame without checking `hasListeners`.

---

## 5. Gameplay features

1. **DeadPlayers matches raw text with `§` codes ✔** (#11).
2. **Respawn-only transfers skip `LevelEvent.Load` resets (PLAUSIBLE).** `LevelEvent.Load` only comes from `JOIN`, so a transfer that only sends a respawn packet doesn't reset anything. `LocationUtils` never clears `isInSkyblock` and ignores `Unknown`. Result: `currentArea=Dungeon` sticks, and splits, waypoints and timers aren't reset. Fix: also post on `ClientboundRespawnPacket`.
3. **Netty/client races:**
   - TerracottaTimer: a read-modify-write on `pots` from both threads.
   - WitherDragons `setAlive` vs DragonCheck: double "spawned" message.
   - TickTimers `bossAt`.
   - `I4Complete.done()` runs from both threads and can alert twice.
4. **ConfigMigration** runs as one big try. One throw part-way through skips every later rename and the final `modules` write, and the user's settings show as defaults. Wrap each step, and back up first (`ConfigMigration.kt:86-1891`).
5. **Tab list parsing.** It runs about 8 regexes per entry per packet (about 800 per refresh), and three parsers handle the same packet. A nested `mc.execute` updates teammates a frame late (`DungeonListener.kt:106-117,262-280`).
6. **Low:**
   - BetterPartyFinder auto-kick decides on `Dispatchers.Default`, and a duplicate join line starts a duplicate kick.
   - Croesus fetches prices once at class init, never refreshes them, and the price field isn't volatile.
   - TermStatus leaves completed terminals' names hidden.
   - `EcConfig` silently overwrites a corrupt file. Rename it to `.bad` first.
   - `CritHighlights` allocates 9 `Vec3` per entity on Ice Spray.
   - `AgroSphere` filters, maps and sorts per tick and per frame.
   - `RenderUtils` `visualOrder` cache is cleared wholesale at 512 entries. Use an LRU.
   - `DragonCheck` `dragonHealthMap` is never read.
   - `MaskWarning` uses `mc.player!!` inside a deferred task.
   - `RunsLogger` grows without limit and rewrites the whole file after each run.

**Opportunities**
- A shared per-tick entity bucket by type. ItemHighlight, EarlyPickup, BrWaypoints2, HighlightLook and KuudraUtils each walk the entity list.
- Expose `LoadedEntities`' boss-wither tracking for TickTimers, AgroSphere, StormCrushView and Relics.
- Strip each chat packet once via `EventDispatcher.chatText` everywhere. Today each message is flattened 3-4 times: ChatHider, Visibility×2, PosePov, MelodyChat.
- `PacketEvent.Receive` is allocated for every packet, because class-filtered listeners keep `hasListeners` true. Check a per-class flag before calling `new`.
- `ClassDetect` flattens every lore line of every container on netty. Gate it on the menu title.
- `ScoreboardDirtyMixin` invalidates on every team packet. Hypixel sends one per player nametag, so mark dirty only when the team holds a sidebar entry owner.

---

## 6. Lossless logger / ADR / IO

What checked out as correct:
- The ring really has one producer.
- Release/acquire publication of slots is correct.
- ItemStacks are snapshotted.
- TLS uses JDK defaults.
- Downloads are size-capped.
- Filenames are sanitized, and there is no zip-slip.
- Pruning only touches its own folder.

**High**
- **Lost wakeup ✔** (#5): make `parked` volatile, add `VarHandle.fullFence()` before the producer reads it, and use `parkNanos(1-5 ms)` in the worker.
- **Privacy of uploads** (#7): reuse `UploadPacker.privateChat`/`partyChat` filtering, and claim or drop outgoing chat, command, sign and book packets. `party_roster` uploads other players' names and UUIDs.

**Medium**
- **Wrong account on catch-up uploads.** They are signed as whoever is logged in now, so a run recorded on an alt is credited to the main. Store the recorder in the manifest.
- **Shutdown.** CLIENT_STOPPING can block for 10+10 s, and a pack/XZ that runs over is killed mid-write. On shutdown, rename the `.part` instead and pack/upload on next launch.
- **No salvage.** Crashed or failed runs are never recovered: `.part` files are deleted after 24 h, and an xz without a manifest is skipped forever.
- **Full ring** (#6): bound the wait, then drop the event and mark the log lossy.
- **Swallowed encoder exceptions.** `Bus` is a stub, so a half-applied packet silently corrupts the delta state.
- **Manifest header size (PLAUSIBLE).** `X-Lossless-Manifest` could exceed nginx's 8 KB per-header limit for users with many settings enabled. Every upload would then fail, with no backoff. Send the manifest in the body instead.
- **ADR consent.** ADR is force-enabled on first run, with a WSS presence link (name, UUID, party, floor) and auto-upload, and no consent prompt.
- **Not actually lossless.** Packets cancelled by `PacketEvent.Receive` are never logged, and cancelled sends are still logged.
- **Memory spike at run end.** `readAllBytes`, the `LogPack` columns and a fresh ~48 MiB LZMA2 encoder all land at once, alongside ADR's own pack.

**Low**
- Uploads have no retry.
- `/have` is only asked about 200 hashes, so the rest are re-sent and get 409s.
- Local logs have no size cap.
- The `SessClock` wall-clock anchor is skewed by ring lag.
- The WebSocket fragment buffer is unbounded (`OnlineLink.kt:135`).
- The log reader trusts array lengths from the file.
- The update sha256 comes from the same release as the jar, so it proves integrity but not authenticity, and `update.jar` is written non-atomically.

**Opportunities**
- Do a plain `workerStarted.get()` before the per-packet CAS.
- Copy only changed stacks in `ContainerSetContent` snapshots.
- Add a ring high-water mark and dropped counts to the manifest.

---

## 7. Vanilla areas worth taking further

These build on what the mod already hooks:
1. **Packet threading model.** One client-thread server-tick event and bundle-aware posting (see 4). This is the largest correctness *and* allocation win.
2. **Chat/Component flattening.** Strip once per packet and identity-cache it. Today ChatHider, Visibility, EventDispatcher, PosePov and MelodyChat each flatten the same message.
3. **Tab list and scoreboard.** Dispatch on a literal prefix before any regex, and share one flattened entry list between DungeonListener, PuzzleSolvers and LocationUtils. Make team-packet invalidation selective.
4. **Entity iteration.** Keep one per-tick type bucket, maintained from EntityEvent.Add/Remove.
5. **Particles.** Register particle listeners only while their features are on, and use the keep-near radius for ambient particles.
6. **Ping.** Throttle the forced network-chart ping.
7. **GPU memory.** Drop D32 from the HUD targets, use free-list slabs, instance identical rigid meshes, and use one fence per frame.

## 8. Process

- Make `release` `needs: test`.
- The `defaultRequire: 0` configs (core, devgineer) hide broken injections. Log applied/failed mixins at startup, or add a test that runs `MixinEnvironment.getCurrentEnvironment().audit()`.
