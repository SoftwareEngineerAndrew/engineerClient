# Overnight work log (2026-12-10)

The owner was asleep and asked that no questions be asked until the end. Every choice below took the plan's recommended option (the end architecture). Each one that was the owner's decision in the plan is marked **DECIDED** so it can be confirmed or reverted at the end.

- **Backup.** Taken before any change: `.claude/backups/overnight-1210-0513/`. It holds `tracked.patch` (all uncommitted tracked changes against HEAD), `untracked.tar` and `untracked.list`.
- **Baseline.** 1001 tests, 1 failure: `StateOwnershipTest.tableMatchesJar`, the known CRLF/LF drift, which predates tonight.

## Done

1. **Fast Packet Compression removed. DECIDED** (latency audit bug 10).
   - It changed the compressed bytes sent to Hypixel, which breaks the "FPS features never touch packets" contract, and it gave no latency benefit.
   - Removed: `CompressionEncoderMixin` and its mixin entry, the setting, `Aeterna.fastPacketCompression`, the AbFactors entry, and the NetTuning counters.
   - The Net line now says "compression vanilla".
2. **Entity-cull shadow oracle fixed** (replay audit caveat).
   - `shadowVerifyHidden` used the predicate's own `sectionReady`, so it could never report a mismatch.
   - It now uses vanilla's `LevelRenderer.isSectionCompiledAndVisible` through `vanillaSectionVisible`.
   - Pinned by a bytecode test in `EntityVisibilityTest`.
3. **R4: the Click GUI no longer re-keys every HUD layer every frame.**
   - Every setting type now bumps `HudVersions.settings` on a real change: Color and Selector through `SettingState(onChange)`, plus String, Keybind, List (set/read/markChanged) and Map (new version/markChanged).
   - The layer key mixes the settings version, and a settings change counts as structural.
   - `frameSerial` is deleted.
   - Tests: `SettingVersionTest`.
4. **R7 A: the skull light hook no longer walks the light change sets.**
   - The light-swap HEAD hook used `LongSet.forEach` on `changedSections` and `sectionsAffectedByLightUpdates`. fastutil walks the whole backing table, and `clear()` never shrinks it, so after the dungeon-load light burst (~410k sections) that walk cost ~1.4 us every frame with nothing to find.
   - It now probes each kept skull's section with `contains`: O(kept sections), zero alloc, and nothing at all when no skull is kept or both sets are empty.
   - `BlockEntityFilter` keeps `SECTION_KEYS`, a dense list of `BY_SECTION`'s keys, maintained by track/untrack/unload. The unused `NOTE_LIGHT_SECTION` consumer is gone.
   - New JSON counters under `light`: swapsEmpty, swapsProbed, probes, probeUs, maxTrackedSections.
   - Tests (`SkullLightEventTest`, 10/10): random sets against the old walk (same noted sections, 200 rounds); empty swaps probe nothing; the key list mirrors the index through untrack and unload; a bytecode pin that the hook calls no `forEach`/`iterator`.
5. **O8: per-submit model-miss map removed.**
   - `ModelFeatureRendererMixin` did a `Reference2LongOpenHashMap.addTo` on every vanilla model submit (~1.1 us/frame) to count misses by class. `RetainedModelEngine.BY_MODEL` already counts the same thing.
   - `/aeterna report` now prints its top-10 from `BY_MODEL` (instanced / vanilla path per model).
   - Pinned by the new `FpsContractPinsTest`, which also pins that no mixin into `CompressionEncoder` and no Fast Packet Compression setting can come back.
6. **Checkpoint 1.**
   - Full suite: 1010 tests, 1 failure (the same pre-existing `StateOwnershipTest` CRLF drift).
   - Installed `engineerclient-2026.12.10+39c47ae.overnight.cp1-nodev.jar` as `mods/EngineerClient-26.3.jar` in the TEST instance; the version string shows in prof dumps under provenance.
   - The previously installed jar is saved as `.claude/backups/overnight-1210-0513/EngineerClient-26.3.jar.before-overnight`. To roll back, copy it over `mods/EngineerClient-26.3.jar`.
7. **PD4: held/worn items no longer keep a stale look after a texture toggle.**
   - `ItemRoots.generation` is bumped by `ItemRoots.clear()`, which `Aeterna.clearAllCaches` runs on every pack, Pack Disabler or Custom Textures change. Each appearance reuse record stores it, and a record from an older generation is dropped (`ItemAppearanceCache.currentRecord`).
   - Before, a held item whose stack didn't change kept its old look until the stack changed. Custom Textures never reloads, so that stale look was visible.
   - Prof `replayGate` gains `appearanceStaleGeneration` and `itemRootsGeneration`. Test: `ItemRootsTest.appearanceReuseRecordDiesWithTheRootGeneration`.
8. **Pack Disabler rework (PD1, PD2 step 1, PD3, PD6, PD7, PD8, PD10, PD11, PD12, PD5 part iii).**
   - **PD3 + PD1, the resource view:** `PackDisablerView`, applied by the new `PackDisablerViewMixin` where `ReloadableResourceManager.createReload` builds its `MultiPackResourceManager`. While PD is on, the Hypixel server pack is wrapped in a view that hides the vanilla paths of data-driven rules: the text shader (`text.*`, plus the old `rendertype_text*` names) and the tooltip sprites with their `.mcmeta`. This covers every resource-manager API, not just `listResources`.
     - Tooltips are now actually vanilla. Hypixel overrides vanilla's *default* tooltip sprites, so nulling the style id alone never reverted them.
     - `TextShaderMixin` is deleted.
     - It is hooked here and not on `FilePackResources`, because Polydium, ModernFix and quick-pack all mix into that class.
   - **Item shader: DECIDED to keep Hypixel's by default.** New setting *Pack Disabler > Vanilla Item Shader* (default off) hides it too. Off means unmapped Hypixel-model items keep their emissive glow. Vanilla textures differ only if they use alpha 252 or 127.
   - **Every reload logs** `[PackDisabler][RELOAD] pack= active= overrides=[all 22 vanilla overrides] reverted=[...] kept=[...]`.
   - **PD2 step 1: a toggle reloads only when the loaded Hypixel pack has an override whose hidden state would change** (`needsReload`).
     - No reload at launch, so the double startup reload is gone: config load runs before the first reload.
     - No reload in a profile switch away from Hypixel, and none for a pack with nothing to hide.
     - Logged as `[PackDisabler][TOGGLE] active= itemShader= reload= pack=`.
     - **Not done: the render-time switch** (both text pipelines compiled each reload, so a toggle never reloads). It needs Vulkan pipeline twins verified in game. This is an end-of-session question.
   - **PD6, the table data:** `tools/packdisabler/table.py` maps the 1.8 names to their flattened ones: banners by dye damage, `dead_bush`, `white_terracotta`, `firework_rocket`/`star`, `oak_boat`, `spawner`, `infested_stone`, `note_block`, `music_disc_cat`, `cod`.
     - The new `--fix` mode re-applied the mapping to the bundled table. 26 rows changed. Backup: `.claude/backups/overnight-1210-0513/items.tsv.gz.before`.
     - The 3 NPC spawn eggs stay unmapped because their entity is unknown.
     - At every item model bake, `onItemModels` marks table models this version lacks; those items keep Hypixel's model (`[PackDisabler][UNMAPPED]`).
     - Skins on non-head rows (14, e.g. BAMBOO) are dropped. They downloaded a skin and held caching back for nothing (PD5 part iii).
   - **PD7, unknown ids:** an id newer than the table, on paper (Hypixel's base for converted items), keeps Hypixel's model instead of drawing as paper. On any other base it is still the vanilla item. Each missed id is logged once: `[PackDisabler][MISS] id= why= base=`.
   - **PD8:**
     - The table loads synchronously at module init. A background load could land after items were already cached with Hypixel's look.
     - A missing or unreadable table logs `[PackDisabler][TABLE][ERROR]` and PD swaps no item.
     - `[PackDisabler][TABLE] rows= starred= heads= standaloneMod= ms=` is logged.
     - The prof summary gains a `packDisabler` section: outcome counts (SWAP / QUIVER / NO_ID / UNMAPPED / UNKNOWN_ON_PAPER / BASE), miss ids, head profiles, and the view's reloads, hidden reads/listings, toggles and reloads.
   - **PD10:** both item hooks substitute only their own component type (`ITEM_MODEL` / `PROFILE`).
   - **PD11:** the module description says it does nothing while the standalone mod is installed, and that is logged once.
   - **PD12:** Custom Textures' identity-keyed per-tag memo (4096 cap; it pinned tags and never hit behind ItemRoots) is gone. The plain id memo has no cap (SkyBlock's id set is closed).
   - **Tests:** `PackDisablerViewTest` (9). Fake Hypixel and vanilla packs go through the real `MultiPackResourceManager` and all 4 APIs; the sprite and its metadata come from vanilla; everything else stays; the item rule is opt-in; the reload predicate; only the Hypixel server pack is wrapped; every table model exists in 26.3 except the 3 eggs; outcomes.
   - **Not done:** PD5 parts i/ii (capture the head profile at `extractArgument`, then drop `custom_data` from the GUI key; the cache key change is medium risk), PD9 (allocation polish), PD13 (one item-models-applied event; PD now shares the single `ModelManager.apply` hook with Custom Textures).
9. **Latency #3: server-tick HUD timers redraw in the frame their tick is handled.**
   - `ServerUtils.clientServerTick` is set by the client-side tick marker, which is now always queued (it was queued only while a `ServerClient` listener existed). It is a client packet, never on the wire.
   - New keys: `EngineerHudCache.serverTickWhile` / `serverTickToken`, plus `anyTickWhile` for the bow-draw-plus-countdown HUDs.
   - Before, these HUDs keyed on the client tick, so the shown value was up to 50 ms stale, by a fixed phase per session.
   - Moved to the new key: TickTimers (all 15), Relics spawn, Livid, both Blood Camp HUDs, Ragnarock, Stun, Rabbits, Quiz, Dragon timers. Last Breath ×2, Arrow Stack and Storm Last Breath use `anyTickWhile`.
   - **DECIDED:**
     - Livid invuln, Ragnarock's tick, the Invincibility timers and Storm Last Breath's tick now run on `TickEvent.ServerClient` (client thread, packet order) instead of the netty thread.
     - **Blood Camp's `serverMs` and Relics' counters stay on netty**, because their timing offsets (Blood Camp `tick`/`offset`) were tuned against netty arrival. Moving them would shift those calibrations.
   - AGENTS.md documents the rule. Tests: `HudWaveCOverlayTest.serverTickKeyMovesWithTheClientThreadServerTick` and `serverTickHudsDoNotKeyOnTheClientTick`.
10. **Latency #7: event overlays.** Overlay activity is also re-evaluated in any frame that handled a packet (`HudVersions.packets`), so room alerts, relic leap, EE highlight and recore show in the packet's frame, not up to a gui tick later. Counter `overlayPacketRechecks`. Test `aHandledPacketReEvaluatesOverlayActivityMidTick`.
11. **Latency #12: camera overlays.** The pumpkin/powder-snow plan is re-made in a frame that handled packets (armor and frozen ticks come by packet). Counter `cameraPacketReplans`.
12. **Latency #17: hologram `shouldRender`.** A cached "true" is re-asked after any handled packet, so a tag another mod hides on a health/death/name packet goes in that frame. Prof `replayGate.hologramShouldRenderCalls` / `hologramPacketRechecks` show the cost.
    - **DECIDED: packet frames, not every frame.** Only a hook driven by wall-clock time could still lag up to a tick.
13. **Latency #15: skull cells, measured first.**
    - Budgets are now Tunables (Render Engine > Tuning > Skull Cell Builds / Frame, Skull Cell Upload KB / Frame) and shown on the Entity States HUD Tun line.
    - New prof counters `blockEntityFilter.cellBudget.staleCellDraws/deferredBuilds/maxDirtyVisible` show whether a removed or retextured skull ever lingers.
    - The "hide immediately via per-resident ranges" rework waits for that data.
14. **Latency #9 (split timers at 60 Hz): NOT changed.** Tunables says "owner rule: splits redraw at 60 fps while counting". This is an end-of-session question: key on the displayed centiseconds (never stale, up to 100 redraws/s) or keep 60/s.
15. **Replay audit B3: held/worn item look and in-place stack edits.**
    - The appearance cache's "same stack" shortcut now uses the model memo's identity check: same object, same count, same component version.
    - A stack another mod edits in place no longer keeps its old look.
    - Test: `ItemRootsTest.appearanceIdentityHitNeedsTheSameComponentVersion`.
16. **Replay audit B2: one light epoch at the publish point.**
    - `LightEpochMixin` is deleted. It bumped at 6 light-engine entry points, before the new light was readable.
    - The epoch is now bumped in `LightSectionSwapMixin` at `swapSectionMap` RETURN, only when that swap published something. That is exactly when new light becomes readable for entities, holograms and skulls.
    - Test: `SkullLightEventTest.lightEpochIsBumpedOnlyWhereLightIsPublished`.
17. **StateOwnershipTest: the one long-standing red test is green.**
    - Cause: pure CRLF drift. The content is byte-identical once line endings are normalized.
    - **DECIDED:** added `.gitattributes` with `src/resources/aeterna/state-ownership.txt text eol=lf`. The generated table now stays LF on Windows checkouts, so the byte comparison holds. The test is not loosened.
18. **Checkpoint 2 installed.**
    - Jar `2026.12.10+39c47ae.overnight.cp2`, copied to TEST mods at 05:53.
    - Full suite: 1023 tests, the only failure was StateOwnership, fixed afterwards in 17.
19. **Replay audit B4.**
    - **Name-tag width cache (fixed):** cached per component object, while vanilla measures every frame. Now an observer: `TextLayoutCache.storeWidth` marks the measured tree (siblings and translation args), and `MutableComponentMixin` hooks the two in-place mutators (`setStyle`, which every `withStyle`/`withColor` reaches, and `append(Component)`). They use zero-allocation `@ModifyVariable` pass-throughs and bump a width epoch only for observed components. Prof counters: `caches.textLayout.widthMutations` and `widthEpochMisses`. Tests: `TextWidthMutationTest` (behaviour plus a bytecode pin on both mutators).
    - **"CAPE key" half: verified NOT stale, no change.** In 26.3 the base `LivingEntityRenderer.isEntityUpsideDown` reads only the custom name, which is what the cache stores; it is cleared on the custom-name synced data. The cape check is in `AvatarRenderer`'s override, evaluated live before it reaches the base.
    - Mixin accepts the static `@Inject` handler on that now-instance method: `CallbackInjector` calls `checkTargetModifiers(target, false)`.
20. **Replay audit A1 (the one proven-stale case): live name tags now follow EngineerClient's own name rewrites.**
    - Affected: Boxed Mob Tags = Health Only, Compact Damage.
    - Before: a tag claimed by Mob Highlight (or a setting flip) kept its old live name until the tag's next metadata or team packet.
    - The live name key now also carries `HudVersions.settings` (every EC setting or module toggle; hologram names already keyed on it) and a per-entity EC input version.
    - Claim, unclaim and area reset all go through the single `RenderStateCache.onEcTagInputsChanged(entity)`. It bumps the live key, marks the hologram name *and bounds* dirty (claim used to skip the bounds) and clears the EC hide verdict.
    - Prof: `liveState.nameTag.ecInputRefreshes` / `ecInputChanges`.
    - Tests: `NameInputsTest` (review gate on every `getNameTag` hook with declared inputs; feature code never touches the engine's name/hide caches directly) and `EntityEngineTest`.
21. **R1 phase 2 (delete the replay gate) NOT done tonight. Verified reason, not a guess:**
    - The gate is the only producer of `staticPose`, which `VertexReplay` reads.
    - The 12-09 23:18 prof shows `vertexReplay` 133,919 hits / 34,855 misses and `submitReplay` 50,466 / 16,669, about 0.7 and 0.3 replays per frame.
    - Deleting the gate before plan phase 1 (input-gated extract) supplies `staticPose` would switch vertex replay off as a side effect, a possible regression. The plan's own order (phase 0 dry run → 1 → 2) exists for this.
    - Phase 2 stays the decided end state, done right after phase 1.
22. **R1 smaller fix: worn/held item copies are allocation-free when unchanged.**
    - Vanilla copies all 4 armor stacks plus both held stacks into the render state on every extract. The prof measured about 4.7 MB/s.
    - On a re-extracted live state, last frame's copy is now handed back only when a fresh copy would be identical: same source object, count, component version and pop time, and the copy itself untouched.
    - Only vanilla's `copy()` call is redirected (`HumanoidEquipmentCopyMixin`, `ArmedHandCopyMixin`). Fabric API's wrap on `shouldRender` in the same method still runs.
    - `require = 0`: a conflicting mod leaves vanilla copying.
    - Prof: `liveState.equipCopies.hitsTotal/missesTotal`. Test: `EquipmentCopiesTest`.
23. **R1 smaller fix: armor stand light is cached.**
    - Before, armor stand light was always re-probed (about 2 µs and 2.1 MB/s).
    - A non-marker stand probes its eye block exactly like other mobs (verified: `LivingEntity` inherits `Entity.getLightProbePosition` = eye position).
    - A marker stand probes the brightest block of its standing box at `position()`. Its key is that position object: `Entity.setPosRaw` replaces it on every real move (verified in bytecode), and light changes come through the publish-point epoch.
    - The pose shadow still checks `lightCoords`.
24. **R1 smaller fix: the culling prefilter's renderer profile lives on the renderer** (`EntityRendererCullProfileMixin`).
    - Before: a `ClassValue` lookup per entity per frame, measured at about 4 µs/frame in the `getFromBackup` slow path.
    - Prof: `culling.cullProfileLookupsTotal` (should stay at the number of renderer instances).
25. **Checkpoint 3 installed.**
    - Jar `2026.12.10+39c47ae.overnight.cp3`.
    - Full suite: **1034 tests, 0 failures** (first fully green run).
    - Mixins verified in the jar: the new ones are present, `LightEpochMixin` is gone.
26. **R3 phase 2 (plan §3): debug HUD text moved out of `stateHash`.**
    - New `src/hud/SnapshotLines.kt`. It is ticked on the HUD pass's gui-tick change (`EngineerHudCache.computeFingerprint`, before any widget hash) and builds only for HUDs drawn in the last tick, at their cadence.
    - The key is the text version: it moves only when the text actually changed. Before, every one of these keys moved once per second (or hashed every line every frame), forcing a layer re-capture even with identical numbers.
    - 13 HUDs converted:
      - 1 Hz: GUI Engine, HUD Engine, Driver Sync, Mob Smoothness, Item Name Tags, Entity Engine, Overlay Engine, Terrain Draw.
      - 2 Hz: Entity States, Culling, Chunk Build, Hook, Tick.
    - Their per-HUD bucket caches are deleted.
    - New guessed cadences, both shown on the HUD Engine HUD "Tun" line and in prof `tunables`: `Tunables.hudDebugSnapshotTicks` 20 and `hudStatsSnapshotTicks` 10. Config: Aeterna > tuning "Debug HUD Text Interval" / "Stats HUD Text Interval".
    - Prof `hudWave` counters: `snapshotBuilds`, `snapshotChanges`, `snapshotBuildNs`. HUD Engine line 4: "debug text N/s chg N/s Nus/s".
    - Performance HUD: the per-frame string `when` dispatch is replaced by three key functions.
    - Not done (needs R3 phase 1's `bucketNs`/`untilNs` helpers): clock keyed by deadline, CPS by click signal.
    - AGENTS.md rule added. Test: `SnapshotLinesTest`.
27. **M2 dead metrics fixed** (the report's "fixed in the logging work" heading was wrong for M2: all three were still dead).
    - `cpuPhasesAvgMs.guiRender` is now measured around `GuiRenderer.render` (GameRendererMixin). That time was previously in `unaccountedMs`.
    - `gpuPasses.SWAPCHAIN_BLIT`: `onBlitBegin/End` now get GPU timestamps around `FrontendGpuSurface.blitFromTexture`. It runs only while a prof is active and on the API encoder outside any render pass (the same encoder-level write `GpuClock` uses).
      - **In-game check:** SWAPCHAIN_BLIT should read a few tens of µs. Garbage or 0 means the ring's per-submit rotation (M4) splits the pair.
    - `ProfCounters.gpuPassNs` was never written or read: deleted.
    - Both injects are `require = 0`. A mod that redirects the same call shows up as 0, not a crash.
    - Dump `definitions` explains both fields.
    - Test `ProfHooksWiredTest`: every public profiler entry point must have a caller.
28. **O3: the engine copies of Aeterna's and Entity Culling's settings are pushed on change, not every tick.**
    - Before: about 100 copies per tick (12-19 µs), with a change landing up to a tick late.
    - Now `installEngineSync()` (called by EngineerClient init where the first sync already was) registers `SubscribeWhile.watch { syncToEngine() }`. That covers any setting, module toggle, A/B block and `/aeterna` command (which goes through `syncFromEngine` → toggle).
    - **Root gap fixed:** a HUD show/hide toggle sent no signal. HookEngine even documented it ("a HUD toggle sends none"), and Driver Sync / Entity States / Mob Smoothness HUD toggles feed engine flags. `HudElement.enabled` now calls `SubscribeWhile.changed()` on a real change (the same contract every Setting type has). The only programmatic writers are one-time init defaults.
    - The forced-on engine flags are still forced at each sync. Their only other writer is the properties load at engine class init, before the first sync.
    - Tripwire: `syncToEngine` off the client thread logs `[AETERNA][SYNC][THREAD]` and hands itself over via `mc.execute`.
    - The Entity States HUD "Tun" line shows `engine syncs N`; it should move only when you change something.
    - Test: `EngineSyncSignalTest`.
29. **O9 (Player Size) NOT changed. It is off by default, and it is bigger than the report said:**
    - While it is on, the extract hook puts the `GameProfile` into Fabric's render-state data map.
      - That map is a mod-added mutable field, so `StateKey` keys it only while null.
      - So every player avatar is **unkeyable for the replay gate** (never replayed) while Player Size is on. That is a hidden cost on top of the 3.8 µs.
    - The scale hook also mutates `state.nameTagAttachment` at submit time.
      - With Aeterna's reused states and a hidden name, the value compounds every frame. It is unused, but it changes the state every frame, which again defeats the replay gate.
    - End architecture:
      1. Resolve the size once per player: a memo on the player, versioned by setting changes and map refreshes.
      2. Store it as primitive fields on `AvatarRenderState`. StateKey keys mod-added primitives by value, so a size change re-submits correctly.
      3. Apply the name tag offset at the name tag submit without mutating the state.
      4. Do nothing when every size is 1.
    - End-of-session question.
30. **Gradle 10 deprecations fixed (tech debt #12). DECIDED.**
    - `by sourceSets.creating`, `by configurations.creating`, `by tasks.registering`, `by tasks.registering(Jar::class)` became `create(...)`/`register<...>(...)`.
    - Same names and types.
    - The one warning left comes from inside Fabric Loom 1.16.3 (`artifactUrls`), not our script.
31. **Checkpoint 4 installed.**
    - Jar `2026.12.10+39c47ae.overnight.cp4`.
    - Full suite: **1039 tests, 0 failures**.
    - Jar verified: the new mixins are present, `LightEpochMixin` is gone, no Devgineer classes in the nodev jar, and the `noDevJar` task (now `register<Jar>`) still produces it.
32. **R2 allocation fixes (name tags and every other retained GPU engine).**
    - **`StableSort`** replaces `ArrayList.sort` on all 9 per-frame draw-list sorts: text ×2, items ×3, holograms ×2, item batches ×2, skull regions ×1.
      - TimSort allocated a merge buffer on every sort of 32+ elements (hub name tags, 2.46-12 MB/s in the report). StableSort is allocation-free.
      - Same order, element for element: 1204 randomized cases including ties, presorted, reversed and nearly-sorted, are identical to `List.sort`. 20 warm sorts of 400 items allocate under 1 KB.
    - **`FrameMatrixPool`**: every dynamic transform copy (`RenderTypePrepareMixin.aeterna$writeDynamicTransforms`, used by all 6 engines, plus the text and item default paths) is a pooled matrix, freed at `DynamicGpuData.reset`.
      - Verified in bytecode: `Minecraft.runTick` calls it after `GameRenderer.render`, and `DynamicGpuDataStorageMapped.endFrame` nulls the `lastData` dedupe reference that forced the copies.
      - No guessed cap. Pooling starts at the first observed reset. If a frame passes without one, it switches itself off with `[AETERNA][MATRIX_POOL]` and allocates as before.
    - **Text engine type-transform table uncapped.** It held 16 types; past that, every slice re-wrote its type's transform: one extra uniform write and bind plus one Matrix4f each.
    - Prof: `gpuSorts` (`sortsTotal`, `presortedTotal`, `elementsTotal`, `scratchGrows`) and `frameMatrixPool` (`active`, `disabled`, `pooledCopiesTotal`, `freshCopiesTotal`, `resetsTotal`, `peakPerFrame`).
      - **In-game check:** `active: true`, `disabled: false`, and `freshCopiesTotal` stays tiny (only frames before the first reset).
    - Tests: `StableSortTest`, `FrameMatrixPoolTest`. The test pins that no per-frame `List.sort` or fresh transform copy comes back.
    - **Not done (R2 end architecture, plan phase 5):** direct name-tag submission keyed by Component identity, and one indirect multi-draw per group.
33. **Checkpoint 5 installed.**
    - Jar `2026.12.10+39c47ae.overnight.cp5`.
    - Full suite: **1043 tests, 0 failures**.
    - Jar verified (new mixins and classes present, no Devgineer classes).
34. **Fix to my own O3 tripwire, then checkpoint 6 installed** (`2026.12.10+39c47ae.overnight.cp6`, 1043 tests, 0 failures).
    - Verified in bytecode: `Minecraft.gameThread` is assigned at constructor offset 562, after `gameDirectory` (158), which is where Fabric runs client entrypoints. So `mc.isSameThread` is false during EngineerClient init.
    - The cp4/cp5 tripwire would have logged a false `[AETERNA][SYNC][THREAD]` and deferred the first sync on every startup.
    - It now compares against the thread that made the first sync (init, the thread that becomes the game thread).
    - **In-game check:** no `[AETERNA][SYNC][THREAD]` line at startup.
35. **Self-audit fix, then checkpoint 7 installed** (`2026.12.10+39c47ae.overnight.cp7`, **1044 tests, 0 failures**). **This is the jar in TEST mods.**
    - The Culling HUD is the only converted HUD whose "shown" condition is live data (a view mask or tiles exist), not its toggles.
    - Its draw now re-checks that condition. A tier re-capture triggered by a neighbouring widget would otherwise draw the last snapshot after the data went away; the old code returned nothing there.
    - Pinned in `SnapshotLinesTest`.
36. **ProfJfr's guessed sampling constants are now Tunables, shown on screen and in config** (plan quick win).
    - Moved: CPU sample period 1 ms, allocation samples 3000/s, lock ≥1 ms, park ≥2 ms, compile ≥20 ms, VM op ≥1 ms, plus the two output-shape guesses (top 40 entries per ranked list, 3 app frames per call site).
    - Config: Render Engine > Tuning > "Prof JFR CPU Sample / Alloc Samples / Lock Min / Park Min / Compile Min / VM Op Min / Top Entries / Stack Depth".
    - Overlay: the Profiler HUD has a third line, "Tun jfr cpu … depth …". Prof `tunables` JSON carries all 8.
    - **Bug fixed along the way:** the `.jfr-summary.json` "config" re-read the live Tunables when the summary was written (on the io pool, after the session). A setting changed mid-session made it report values the recording never used. `ProfJfr.Config` now snapshots every knob at `start()`. The recording, the parse (top / stack depth) and the reported config all use that snapshot.
    - The Profiler HUD stateHash no longer mixes tunables: a setting change already bumps `HudVersions.settings`, which every layer key carries.
    - Test: `ProfJfrTest` changes two knobs mid-session and checks the summary keeps the start values. It also checks every new config field.
37. **Driver audit items 4 and 5.**
    - 4: the Driver Sync HUD example (layout preview) showed the old line-2 format. It now matches the real line: path, present van/wrk/inl, handoff.
    - 5: the Entity Engine, Item & Name Tag and Tick HUDs read their 1 s windows through bare indices (`rate[26]`, `rate[4]` …), which can drift from the counter they mean.
      - All three now use the existing `EngineCounters`: one table per HUD with each column's name and source side by side. HUD lines read through named handles (`win.col("frames")`) resolved at class init.
      - An undeclared name fails loudly instead of reading 0 forever.
      - TickEngine's duplicate 17-slot array (the same totals its `counters` table already read) is deleted.
      - Prof dump keys are unchanged (same names, same order).
    - Test: `EngineCountersHandlesTest` checks handle semantics. It also checks that every `col("…")` name is declared in its file, and that no `rate[<number>]` or per-build `counters.index(` comes back.
38. **PD5 part i: head skins are judged by what vanilla's head renderer actually drew** (Pack Disabler bug class, same as 7da41945 for roots).
    - Before: both item caches (GUI items, held/worn items) re-derived the head profile by calling `PackDisabler.profile()` themselves. Another mod's head hook (the standalone packdisabler mod swaps heads too) was invisible to them, so a default-skin head could be cached for good. It also made the Aeterna engine call into an EngineerClient module.
    - Now `HeadProfiles` captures the profile `PlayerHeadSpecialRenderer.extractArgument` hands the skin cache, after every hook on its `ItemStack.get`. The hook is `PlayerHeadProfileCaptureMixin` at the `getOrDefault` call (javap-verified: the method's only cache call). Whether it had loaded is checked *before* the cache answers; completion is monotonic, so "loaded" means the real skin was drawn.
    - GUI item cache: the resolution runs inside a capture window. A resolution that drew a still-loading skin is drawn once and never kept; the stack instance then goes to vanilla until that lookup is done. The next lookup keeps the real skin.
    - Held/worn items: the window spans `tryReuse` (miss) → vanilla resolve → `record`.
    - Hotbar keys (`HudKeys`): only head roots probe their own head renderer's `extractArgument`, so every hook applies. Other items never probe.
    - The mixin is required, like `ItemRootCaptureMixin`. Pack Disabler's own required `PlayerHeadMixin` already hooks the same method in the TEST stack, which shows nothing there overwrites it.
    - Prof: `caches.guiItem.heads` {captures, notLoaded, reopened, probes, uncaptured, headRoots}, `headDeferredTotal`, `headWaitsTotal`. Both are explained in `definitions`.
    - Tests: `HeadProfilesTest` (window semantics, thread confinement, a reopened window; neither cache derives a profile or calls Pack Disabler; nothing in Aeterna calls `PackDisabler.profile`; the mixin target and registration).
    - **PD5 part ii (drop custom_data from the shared GUI key): NOT done, measured first.** It is only safe if no hook below the root reads custom_data, which can't be known for other mods. The prof now has `caches.guiItem.sharedEvictionsTotal` and `sharedSize`. Near-0 evictions means the uuid-per-item key costs nothing and ii can be dropped for good.
39. **PD9 (allocation polish).**
    - Id reads use `CompoundTag.getStringOr` (javap: a map get plus `instanceof`, no `Optional`) instead of `getString(..).orElse(null)`.
    - `profile()` hits the profile map before `computeIfAbsent`, so there is no function object per call.
    - The pack identification and shader-directory parts were already gone with PD3 (the view identifies the pack once per reload).
    - The `STARRED_` substring stays, now counted (`packDisabler.starredFallbacks`). It only runs on a root resolution, and removing it needs a doubled table (~1 MB) or a CharSequence-keyed map, which nothing measured justifies yet.
40. **PD13: one "item models applied" event.**
    - `ItemModelsApplied` is fired by the single `ModelManager.apply` hook (`ModelManagerItemInputsMixin`). It runs after the engine drops every table keyed by a baked model's identity: GUI states, roots (`generation` moves), appearance kinds, head renderers, and the memo verdicts, which used to wait for the next `clearAllCaches`.
    - Pack Disabler and Custom Textures register listeners. A late listener is handed the last bake at once, so registration order against the first resource load can't matter. A failing listener is logged and never breaks the reload.
    - EngineerClient's `ModelManagerMixin` (the second hook on the same method) is deleted. Log line per bake: `[AETERNA][ITEM_MODELS_APPLIED] n= models= listeners= failures=`.
    - Test: `ItemModelsAppliedTest` (late replay, a throwing listener, exactly one `apply` hook, clears before listeners, both registrations).
41. **Checkpoint 8 installed** (`2026.12.10+39c47ae.overnight.cp8`, **1053 tests, 0 failures**). **This is the jar in TEST mods.**
    - Jar verified: the head capture mixin and the two new classes are present and registered; the old `ModelManagerMixin` is gone from the jar and from `engineerclient.mixins.json`; no Devgineer classes.
    - **In-game checks:** one `[AETERNA][ITEM_MODELS_APPLIED] … listeners=2 failures=0` line per resource load. In a prof dump, `caches.guiItem.heads.captures` > 0 after opening a menu with heads, and `notLoaded` small.
42. **Chunk Culling settings apply at once** (inventory "Suspicious" #2).
    - Before: its 5 switches (Exact View, Room PVS, Event-Driven Doorways, Doorway Shadow Check, Ray Tripwire) and every tuning number reached the engine only every 20 ticks, up to 1 s late. Flips of the 5 switches were never logged.
    - Now `ChunkCulling.installEngineSync()` copies them on every `SubscribeWhile.changed()`, the same push-on-change path as Render Engine and Entity Culling. It is installed after the config load in EngineerClient init. Its tick handler is gone, and the Culling HUD's shown flag moved into the same sync.
    - `[CULL][TUNABLES]` now logs all 5 switches and the version, and logs once at startup with the loaded state. Only number changes bump the re-solve version: the solve key already holds the switches that change a solve.
    - **DECIDED (A/B classes):** Exact View and Room PVS move from SLOW to FAST. Both are in the solve key, so a flip re-solves on the next frame, and the PVS table is built once per session, not per flip. Event-Driven Doorways stays SLOW, for the real reason: its off arm re-reads on 1 s and 10 s timers, which a 500 ms block can't average.
    - Pinned in `EngineSyncSignalTest`.
43. **A perf module's master off is its old path** (inventory "Suspicious" #3).
    - **DECIDED:** Item & Name Tag Engine's Hologram Light On Change, Recheck Denied Holograms and Item Quad Cache LRU are now `on && x`; they were `!on || x`, i.e. on with the master off.
      - Git history shows why they were kept on: in bb8a3e79 the old hologram light path was visibly wrong (light cached until a periodic recheck).
      - That path no longer exists, and every remaining "off" path is vanilla-correct. The module's own description says "Off = old behaviour (for A/B testing)".
    - **DECIDED:** Entity Culling's Hide Rules Per Tick and Skip Off-Screen are gated by its master too. The A/B harness randomizes a module's settings only while the module is on, and neither is `MODULE_INDEPENDENT`. Skip Off-Screen was already gated where it is used.
    - Pinned: no `= !on ||` / `= !enabled ||` in any Performance module sync.
44. **Entity Engine off no longer changes how the profiler measures** (inventory).
    - Before: the master off set the allocation probe to every entity refresh (a JNI call each, while profiling). That biased any master on/off comparison with the profiler's own cost.
    - Now the probe interval is the tuning setting in both arms. Pinned.
45. **Vignette Tick Cache is in the prof config** (`hudWave.config.vignetteTickCache`); its counters were already there.
    - Pinned: every HUD Engine switch must appear in `HudWaveStats.toJson`'s config, checked by scanning the class (a missing one fails the build's tests).
46. **DECIDED: the dead "Menu Cursor" selector is removed** (Render Engine > Latency).
    - Nothing read it: vanilla is the only mode left, and its own description said so.
    - The config migration no longer writes it from the old "Virtual Menu Cursor" key. Saved configs just drop the key, because the loader ignores unknown keys and the next save rewrites from the live settings.
    - The release timer (GUI Engine HUD "Cursor release") stays.
47. **GUI panels: the 7 newer engine modules showed up in the Skyblock panel.** These are Entity Engine, Item & Name Tag Engine, Chunk Build Engine, Terrain Draw, World Overlays, Hook Engine and Tick Engine.
    - They were added after the Performance panel list. `Placement.of` had no rule for the Performance category, so they fell through to Skyblock.
    - They are now listed in Performance (the old order kept, engines appended), and the category routes any future Performance module there.
    - Pinned by `GuiPanelsPlacementTest`, which scans every Performance-category module header.
    - Lag Warning stays in Performance on purpose (it is RENDER-category, so it is not an A/B factor).
48. **Verified, no change: Terrain Draw's buffer close on the client thread is safe** (inventory "Suspicious" #8).
    - javap: `VulkanGpuBuffer$Direct.close()` calls `VulkanCommandEncoder.queueForDestroy` (a `DestructionQueue`), so a buffer still used by an in-flight frame outlives it.
    - The ring's views are closed before the ring (`close()` throws on a mapped buffer). The region table is never mapped: it uploads through `writeToBuffer`.
    - **Flag for the owner (not changed):** flipping One Call Per Layer re-arms the MDI tripwire. A flip re-enables MDI even after a detected failure turned it off, which is a reset tied to a toggle. It is listed for the morning questions.
    - Inventory #1 (the harness not syncing) is already gone: the harness calls `SubscribeWhile.changed()`, and every engine sync is now a watcher that runs regardless of its master.
49. **Checkpoint 9 installed** (`2026.12.10+39c47ae.overnight.cp9`, **1056 tests, 0 failures**). **This is the jar in TEST mods.**
    - **In-game checks:**
      - The 7 engine modules are in the Performance panel.
      - One `[CULL][TUNABLES] changed v=…` line at startup, and one per Chunk Culling setting change, with no 1 s delay.
      - "Menu Cursor" is gone from Render Engine > Latency.
50. **Packet latency legs in the prof** (latency audit L3 first leg plus L4; observation only, nothing sent, held or reordered).
    - javap (26.3): `Minecraft.runTick` drains the packet queue once per frame, right before its tick loop.
    - `netLatency.queueWait`: how long each server tick's packets waited on the client queue. It is stamped at netty arrival of the tick's ping and read when the existing `ServerTickMarker` queued right behind it is handled. Reported as log2 µs buckets with p50/p90/p99 upper edges and the max.
    - `netLatency.tickPhase`: client tick start minus netty arrival of the newest server tick, once per server tick. It is the extra wait for anything Minecraft applies only in a client tick (entity lerp steps, particle adds), in 1 ms bins over one tick plus a late bin. The tick length comes from `SharedConstants.MILLIS_PER_TICK`.
    - Reset at each prof start and explained in `definitions`. The Profiler HUD has a 4th line, "Lat queue … | tick phase …".
    - This is the data that sizes latency #1 (render-time interpolation) and #4 (particles drawn before their first tick). Test: `NetLatencyTest`.
51. **Latency bug 5 measured, not changed** (the flag-8 promotion of nearby server block updates).
    - javap: Sodium 0.9.4 treats a rebuild as important only when the section **centre** is within `NEARBY_REBUILD_DISTANCE` (16, squared) of the **camera**.
    - Ours promotes blocks within a guessed 24 of the **player** (or Zpew's camera). Some promotions therefore do nothing, and some sections Sodium would rebuild at once are never promoted.
    - Vanilla 26.3 (javap `LevelRenderer.compileSections`) has no distance limit with "player affected" chunk updates, so our radius is load-bearing there and "promote everything" would be wrong.
    - New `ServerBlockPromotion` counts updates seen, promoted (player/zpew), promoted-but-Sodium-ignores and Sodium-would-honour-but-unpromoted. Sodium's distance is read from Sodium, never copied. The counts are in prof `chunkBuild` and windows, plus a new Chunk Build Engine HUD line that shows the guessed 24 next to Sodium's 16.
    - The decision (derive the rule from the renderer vs the audit's end state, a non-blocking reserved rebuild lane) is in the morning questions. Test: `ServerBlockPromotionTest`.
    - **Latency #4 (particles drawn before their first tick) not started.** Doing it losslessly needs each early particle to skip its first tick (or every particle dies a tick early) and a join with Polydium's tick overlap. That is too much to change unattended. `netLatency.tickPhase` now measures the gain.
52. **Checkpoint 10 installed** (`2026.12.10+39c47ae.overnight.cp10`, **1060 tests, 0 failures**).
    - **In-game checks:**
      - Profiler HUD 4th line ("Lat queue … | tick phase …") while `/aeterna prof` runs.
      - Chunk Build Engine HUD line "Server block updates …".
      - One `[ChunkBuild][PROMOTION] sodiumNearSq=256.0 ourRadius=24` log line at the first server block change.
53. **Profiler fix: GPU timings were wrong whenever a frame had more than one submit** (profiler audit "GPU ring under-reports").
    - Before, the timestamp ring rotated on every encoder submit, not every frame:
      - An extra submit per frame split a frame across two slots, and each half was counted as a whole frame, so `gpuAvg` and every pass average were about halved.
      - Under Polydium the submit hook (and with it the harvest) ran on its PresentThread, racing the render thread's pass recording.
    - Now the ring rotates once per frame in `onFrameStart` on the render thread, harvesting the slot written 4 frames earlier. The submit hook only counts submits.
    - A frame with a missing or out-of-order timestamp is no longer averaged as a whole frame (`partialFrames`).
    - Passes past the per-frame slots are counted (`pairsDropped`, `truncatedFrames`), never silently lost.
    - The 32-slot cap is now the tunable *Prof GPU Pass Slots* (Render Engine > Tuning; it applies at the next prof start), shown on the Profiler HUD's "Tun" line and in the tunables JSON.
    - New prof section `gpuRing` {rotation, slotsPerFrame, harvestedFrames, partialFrames, droppedFrames, pairsDropped, truncatedFrames, submitsPerFrame}, explained in `definitions`.
    - `/aeterna prof status` shows partial and dropped counts.
    - **Comparing with older dumps:** if `submitsPerFrame` is above 1, older `gpuAvg` / `gpuPasses` were too low by about that factor.
    - Test: `GpuRingTest`.
54. **Checkpoint 11 installed** (`2026.12.10+39c47ae.overnight.cp11`, **1062 tests, 0 failures**). **This is the final jar in TEST mods.**
    - Rollback jar: `.claude/backups/overnight-1210-0513/EngineerClient-26.3.jar.before-overnight`.
    - All work is local and uncommitted on `main`. The source backup is in the same folder.

## Morning session (owner awake; answers from the end-of-session questions)

55. **Profiler start/stop is now a change signal** (owner chose "Signal prof start/stop").
    - `AeternaProfiler` calls `SubscribeWhile.changed()` when a session starts and when it finishes.
    - Hook Engine and Tick Engine no longer re-read the HUD toggle or the profiler state each tick; both are set in their `sync()`.
    - Their 1 s HUD rate windows are on the tick bus only while the HUD is shown (`RateWindow.listen({ overlayOn })`), and the gate drift check only while it is on (`Drift.listen`).
    - Stale comments are gone ("the HUD toggle and profiler state send none").
    - Test: `EngineSyncSignalTest.profilerStartStopIsAChangeSignal`.
56. **Terrain Draw tripwire clears only when its cause can be gone** (owner chose "Reset only when cause is gone").
    - Before, flipping One Call Per Layer (by hand or by an A/B run) re-armed multi-draw right after a detected failure.
    - Now it clears on a renderer rebuild (`onRendererDeleted`: world swap, F3+A, video settings), on a resource reload (`onPipelineCacheChanged`), or when a re-probe finds different device capabilities. A toggle still re-probes, but the same capabilities keep it off.
    - Each clear logs `[TerrainDraw][Tripwire] kind=cleared cause=...`. Prof `terrainDraw` gains `tripwireTrips`, `tripwireClears` and `tripwireLastClear`.
    - A/B: the block a tripwire fires in is tainted (`AbHarness.taint`), written with `"taint":"terrainTripwire"`, counted as `blocksTainted` (also on the A/B Run HUD) and never fitted. `[AB][TAINT]` is logged.
    - Tests: `TerrainTripwireTest` (3), `AbAnalysisTest` (a tainted block with a wild value must not move the fit).
57. **Open GUI Instantly > Hold Keys Until Server Opens** (new, default off; owner: "default should be early release however add a toggle").
    - Off (default): unchanged. The blank screen releases held keys at the click.
    - On: `InstantGuiHoldKeysMixin` (`@WrapOperation` on `Gui.setScreen`'s single `KeyMapping.releaseAll()` call, javap-verified) skips that release only for the blank terminal screen. While the blank screen is up it passes key and mouse-button presses and releases through to the keys' held state (vanilla sends input to an open screen, so a key let go there would otherwise stay held). Hypixel's own window then releases them at the moment vanilla would.
    - The setting is read once when the screen opens. Its description is written for non-technical players.
    - Test: `InstantGuiHoldKeysTest` (bytecode: exactly one `releaseAll` in `setScreen`; the forwarding in both directions; default off).
58. **Dead config keys removed** (owner chose "Delete the dead config keys").
    - `gpuRetained` was forced true at every settings sync (with the module off too), so `gpu_retained` in `aeterna.properties` was read and ignored. The flag and its unreachable off path are gone from 21 files; behaviour is identical.
    - `immediate_server_block_updates` is no longer read. `immediateServerBlockUpdates` is now a real setting: **Render Engine > Input & Feel > Instant Block Updates** (default on, today's behaviour). Its description is written for players on older CPUs, and it is an A/B fast factor.
    - **DECIDED: off = Sodium's own timing** (no promotion; the block shows when the background rebuild lands, with no frame stall). That is the cheapest path, which is what the owner asked "off" to be for low-thread CPUs.
    - The reserved non-blocking lane (owner: "toggle, default on") will replace what *on* does; this toggle stays its switch.
    - **Flag for the owner:** 8 more flags are forced on the same way (`nameTagLayouts`, `vertexReplay`, `nameTagReplay`, `submitReplay`, `hologramFastPath`, `retainSkullBlocks`, `guiTextCache`, `cacheWindowTitle`), and their properties keys are equally ignored.
    - Test: `DeadConfigKeysTest`.
59. **Graph-dirty: the hook that drops the bit raises it again itself** (owner chose "Clear it where it's used").
    - The pre-mesh result hook (C1-4) drops a section's graph-dirty bit when its column is culled. That was only correct because `ChunkCullingFrameMixin` forces a graph pass on every mask change, for its own reasons.
    - Now `ChunkBuildManagerMixin` records the mask epoch at the first drop and, at `prepareRenderTrees` HEAD (javap: before Sodium's graph decision, the method's first read of `needsGraphUpdate`), sets `needsGraphUpdate` itself once the mask has grown since then. Growth is a superset, so it is never late.
    - New counter `premeshGraphDirtyRaised` on the Chunk Build HUD pre-mesh line and in the prof.
    - Test: `GraphDirtyOwnerTest`.
60. **Profiler section registry** (owner chose "Build the registry").
    - New `ProfSections`: each engine registers its `/aeterna prof` section in one line (summary, optional start snapshot, optional per-second window object).
    - This replaced 20 hand-written `AeternaProfiler` fields and their three repeated dispatch blocks (start hooks, `windows.jsonl` fragments, summary objects).
    - A failing supplier writes `{"error": ...}` in its place, and a failing start hook is logged without stopping the others.
    - Key names are unchanged (`tickWave`, `hookWave`, `worldOverlays`/`wo`, `packDisabler`, `terrainDraw`, `chunkBuild`, `nameTagsItems`, `entityInstancing`); only their order in the file moved. The `tools/prof` scripts read keys generically.
    - Test: `ProfSectionsTest` (dispatch, error capture, re-register; no engine fields left; all 8 owners register).

## Away run (2026-12-10)

Goal: `.claude/GOAL_AWAY.md`. No questions; every choice is a row in `.claude/DECISIONS.md`.

### Current state (rewritten at every checkpoint)

- **Installed:** cp14 (`2026.12.10+39c47ae.away.cp14`), 1095 tests, 0 failures. Holds items 55–66 (adds Player Size, item 65, and the skull cells hiding at once, item 66).
- **Git:** everything is committed on the local branch `away-1210` (not pushed; main untouched). The owner asked for this mid-run (D20). Every later checkpoint is committed there too.
- **Rollback jars:**
  - cp13: `.claude/backups/away-1210-cp14/EngineerClient-26.3.jar.cp13`
  - cp12: `.claude/backups/away-1210-cp13/EngineerClient-26.3.jar.cp12`
  - cp11: `.claude/backups/away-1210-0928/EngineerClient-26.3.jar.cp11`
  - before last night: `.claude/backups/overnight-1210-0513/EngineerClient-26.3.jar.before-overnight`
- **Source:** the branch itself; `.claude/backups/away-1210-cp14/HEAD.txt` names the commit cp14 was built from.
- **Staging agents running:**
  - `mixfix`: §2b mixin partials and §2d chathide.
  - `renderfix`: §2a verify mismatches and §2c classicSort.
  - Both stage under `.claude/agents/` (not committed); I merge, test and commit their work.
- **Stopped:** the owner's usage limit ran out after item 68. Left:
  - the agents' staged §2a–d work in `.claude/agents/mixfix` and `.claude/agents/renderfix` (read each REPORT.md, merge, test, commit);
  - §4 items 3–10;
  - the rest of §5;
  - §6 IDEAS_100, §7 self-audit, §8;
  - the end-of-run summary (§2e goes there).
  - Item 68 is committed but not in a jar yet: the next checkpoint is cp15.

61. **Checkpoint 12 installed** (`2026.12.10+39c47ae.away.cp12`, **1073 tests, 0 failures**): items 55–60 are now in the TEST jar (nodev variant, SHA-256 verified after copy).

62. **Creeper Beams blocker rebuilt: "couldn't shoot my bow in Creeper Beams" (§1 P0).**
    - **The bug:**
      - The old blocker guessed your selection from one assumption: every arrow of a volley counted, plus a 10-tick gate.
      - The data contradicts both. Late arrows re-selected 9 ticks after the first hit, and one player's lantern sounds never came closer than 7 ticks.
      - When the guess was wrong, right shots were blocked.
    - **The selection is now a set of every selection the server may hold (`BeamsTracker`).**
      - A lantern sound proven yours collapses the set to the one selection that sound leaves.
      - A hit whose effect you couldn't see widens the set.
      - Hits still untold (arrows in the air, punches waiting for their sound) are added in every order when a hit is judged (`BeamsRules.reach`, exact up to 10 hits).
      - A hit is blocked only if it is wrong from **every** selection in the set; a bow shot also has to be wrong along every line of the arrow spread.
      - Never blocked: re-hitting your selection, a partner not known wrong, or a standing solution beam (hitting one does nothing: 0 of 176 sounds).
    - **The solution list is new (`creeper-beams-pairs.json`).**
      - It holds every pair seen staying in 1,477 multi-player rooms and 113 lossless dungeons: 22 solutions (Odin's table had 11), 101 wrong.
      - Scripts are in `tools/beams/`.
      - A pair that stays but isn't listed is learned for the session (`[LIST_GAP]`).
      - A listed-wrong pair that stays, or a solution that turns back, switches blocking off for that room (`[LIST_CONFLICT]`).
    - **The room is followed wherever you stand.**
      - Tracking starts when the map finds the room, before you walk in.
      - Lanterns are re-read when one of their chunks reloads.
    - **Arrows:**
      - Side arrows are tagged to their main arrow within 11 ticks and 0.55 blocks (from data).
      - Stuck arrows are found with vanilla's own 0.06-block test.
      - Arrows already stuck when they come into view never count as new hits.
    - **Hits you never hear:**
      - Silent within 15 blocks: it didn't count.
      - Farther away: it selected the lantern or did nothing, unless a beam formed there.
      - A sound that may be a teammate's widens the set.
    - **Beams Debug Hud** shows: the selection set and why it widened; block, allow and skip counters; sounds by owner; your hits by outcome; beams, reverts, learned pairs and conflicts; side-arrow tags; every tuning value and every data-derived number.
    - **New setting:** Puzzles > Beams Tuning > **Beams Teammate Reach** (32 blocks, guessed).
    - **Log tags:** `[PUZZLE][BEAMS][DATA|PLACE|ROOM|RESYNC|SOUND|HIT|HIT_DONE|HIT_SILENT|JUDGE|BEAM|REVERT|LIST_GAP|LIST_CONFLICT|DESYNC|UNLISTED|DONE]`.
    - **Tests:** `BeamsRulesTest`, 13 tests, including the set walk checked against a brute force over 400 random rooms, and the shipped list loading whole.
    - **Decisions:** D4–D16; flags F1–F3.

63. **Checkpoint 13 installed** (`2026.12.10+39c47ae.away.cp13`, **1086 tests, 0 failures**). Item 62, the Creeper Beams blocker, is in the TEST jar: nodev variant, SHA-256 verified after the copy.
    - Rollback: copy `.claude/backups/away-1210-cp13/EngineerClient-26.3.jar.cp12` over `mods/EngineerClient-26.3.jar`.
    - Flag: `.claude/worktrees/` holds 25 git worktrees left by earlier agent runs (`git worktree list`). They are big enough that a single `du` took more than 5 minutes. Nothing uses them and nothing was deleted; they are excluded from backups. To remove them: `git worktree remove --force <path>` for each (decision D18).

64. **§3: the test session analysed** (dumps `1210-085521` Hub, `-085842` dungeon, `-090154` A/B, against `1209-231850` and `1208-172616`/`-174745`; details in `.claude/IDEAS_PERF.md` §1).

    | | 1208 | 1209 | 1210 | Verdict |
    |---|---|---|---|---|
    | Dungeon avg frame | 0.41–0.44 ms | 0.51 ms | 0.53 ms | Same code cost: per entity, every entity bucket got 11–15 % cheaper. There were 51 % more entities on screen (26.6 against 17.6 refreshes per frame) |
    | Hub avg frame | 0.75 ms | 1.07 ms | 0.80 ms | Better |
    | Frames ≥ 2 ms | 0.59–0.99 % | 2.55 % | 0.46 % (dungeon), 1.75 % (Hub) | Better |
    | p99 / p99.9 (whole dump) | 1.64–1.99 / 2.84–3.83 ms | 2.43 / 3.70 ms | 1.56 / 2.85 ms (dungeon) | Better |
    | Frames ≥ 16 ms (dungeon dump) | 5–8 | 8 | 18 | **Worse**: these are Pack Disabler resource reloads (130 ms ×2, 70 ms ×2, then 27–32 ms frames). §4 item 3 (instant switch, no reload) removes them |
    | Chunk-build stalls (latch blocked / total wait) | — | 597 / 550 ms | 215 / 129 ms (dungeon) | Better; §4 item 8 removes the rest |
    | Render-thread allocation | 187–226 MB/s | 228 MB/s | 199 MB/s (dungeon), 247 MB/s (Hub) | Same; ZGC pauses 0 |
    | GPU per frame | — | — | 0.215 ms, 1 submit per frame | CPU-bound everywhere |

    - **Fields read:**
      - `gpuRing`: 1 submit per frame, 0 dropped or partial, so the GPU numbers can be trusted.
      - `netLatency.queueWait`: avg 0.38–0.61 ms, p99 ≤ 4 ms. The 107–110 ms maximum is a world swap.
      - `chunkBuild`: the player promoted 1,889 sections, and 226 were ones Sodium ignores. The guessed 24-block radius is still logged (`[ChunkBuild][PROMOTION] … guessed`); §4 item 8 removes it.
      - `caches.guiItem`: 0 shared evictions; `sharedSize` 59 (dungeon), 302 (Hub), 11 (A/B).
      - `packDisabler.starredFallbacks`: 0.
      - `guiWave.cursorRelease`: 1.41–1.58 ms per menu open, max 2.14 ms (§4 item 5).
      - `terrainDraw` tripwires: 0. Fallbacks: only `compiling` (16 in the dungeon, after reloads) and `off` (A/B).
      - `replayGate`: 0 shadow mismatches, 21–25 hologram hand-offs.
      - `blockEntityFilter.cellBudget.staleCellDraws`: **2** in every dump (§4 item 2 makes it 0).
    - **Log tags:**
      - `[AETERNA][SYNC][THREAD]`: 0.
      - `[AETERNA][ITEM_MODELS_APPLIED]`: 10, all `listeners=2 failures=0`.
      - `[TerrainDraw][Tripwire]`: 0.
      - `[AB]`: 86 factors, 71 skipped.
      - `[CULL][TUNABLES]` 243 lines, explained: 1 at start-up and 242 written while the A/B run flipped Room PVS, Exact View and Event-Driven Doorways (each line is a real change). Kept: it is a state-transition log.
    - **A/B defaults: no change** (D17). Only Room PVS (−74 µs) and Hide Unseen Rooms (−59 µs) move frame time measurably, and both are already on. Every "the default is slower" signal was checked to its cause:
      - **Cached Tab List** (+11.5 µs): the tab list was never open (`tabFrames` = 0), so the code never ran. Chance.
      - **Instanced Entity Models** (+14 µs rExecSolid, +282 draws): only with Multi-Draw Indirect off. At the shipped defaults it is −18 µs (not significant).
      - **Per-Frame HUD Keys** (+35 µs): it buys HUD latency. It stays on; R3R4 is the real fix.
      - **Zero-Alloc HUD Frame** and **Skip Off-Screen**: no code path links them to the metric that moved. Chance.
      - **HUD Caching**: +8.8 µs GPU blit against −110 µs CPU.
      - **One Call Per Layer**: net −4 µs CPU.
      - **Retained Enchant Glint: real, +23.6 µs GPU, +147 draws.** Glint uses an additive blend, so it is classed TRANSLUCENT and sorted back to front, one draw per item. Vanilla draws all glint in one batch. Fix the cause: group the order-independent additive draws (idea G1 in `.claude/IDEAS_100.md`) rather than switch it off.
    - **The A/B run can't separate effects under about 60 µs:** 86 factors in 150 s, frame-time SE 20–90 µs. A focused-run mode (chosen factors only) goes in the build queue (idea T-AB1).
    - **No boss data was in this session,** so nothing boss-specific was tuned.

65. **Player Size rebuilt (§4 item 1).** It also fixes a real bug: with Reuse Entity States and Pose-Only Refresh off, a scaled player's name tag climbed a little every frame. Replayed frames also drew it at the unscaled height.
    - **Old path:** every player, every frame:
      - wrote the game profile into the render state's data map;
      - looked the size up in `scale()`;
      - rewrote the state's `nameTagAttachment` from its own previous value, which compounds on a reused state.
    - **New path:**
      - Each player's size is resolved once and kept on the player. It is resolved again only when a setting changes (`HudVersions.settings`) or the cosmetics list arrives.
      - Extract copies three floats onto the render state, and `scale()` only reads them.
      - The name tag is raised where vanilla reads it (`@ModifyExpressionValue` on both reads in `EntityRenderer.submitNameDisplay`). The state is never written, so the raise can't compound.
      - The raised position is cached by value, so steady frames allocate nothing.
      - Both renderer hooks are now `@ModifyVariable` at HEAD instead of `@Inject`, so there is no `CallbackInfo` per player per frame.
      - `GAME_PROFILE_KEY` was dropped.
      - The 30-minute cosmetics refresh moved from every player draw to the tick.
    - **Replay stays correct:** the size floats are in the replay key (`StateKey`), so a size change is never replayed stale, and replayed entities go through the same name-tag read.
    - **Prof:** `playerSize` holds `resolves`, `sizedExtracts`, `tagHits`, `tagBuilds`, `fetches`, `cosmeticsVersion` and `customSizes`.
    - **Tests:** `PlayerSizeTest`, 4 tests.
      - Pins the hook targets in 26.3 bytecode.
      - Scans the whole 26.3 jar to prove `submitNameDisplay` is the only reader of `nameTagAttachment`, so no draw path misses the raise.
      - Runs 1,000 frames of the same tag to show it never compounds and is reused.
      - Checks the cache key.
    - **What to test:**
      - In F5, set Size Y to 2, then to −1 (upside down): the model scales exactly as before.
      - Vanilla never draws your own name tag. So for the tag, watch a player who has a custom size (Show Custom Sizes on): it should stay at a fixed height above the scaled model.
      - Toggle Render Engine > Reuse Entity States and Pose-Only Refresh: nothing should move.

66. **Skull cells hide changes at once (§4 item 2).**
    - **Before:** a kept skull that was removed or retextured left its GPU cell, but the cell's old geometry kept drawing it until the cell's budgeted rebuild (4 cells / 1 MiB per frame).
      - A removed skull lingered.
      - A retextured skull drew twice: the old look from the cell and the new look from vanilla.
      - The prof counted these as `staleCellDraws`: 2 in every dump this session.
    - **Now:**
      - Each cell counts the residents that left its uploaded build, updated at the single removal point (`removedSinceBuild`).
      - While that count is above zero, the cell draws span by span and skips the departed spans in the same frame. This reuses the per-resident ranges culling already had.
      - One membership test, `RegionCell.holds` (in the build and uploaded), now decides both "the cell draws this skull" and "vanilla skips this skull" (`BlockEntityFilter`, `SpatialVisibilityCache`, `Diagnostics`). So a skull hidden from its cell is always drawn by vanilla: never twice, never missing.
      - The 4-builds / 1 MiB budgets now only pace the background compaction; their setting descriptions say so.
    - **New setting:** Render Engine > Visuals > **Hide Changed Skulls At Once** (default on; it is an A/B factor). Off is the old way.
    - **Prof:** `blockEntityFilter.cellBudget` adds `hideRemoved` and `hiddenCellFrames` (cell-frames where a departed skull was hidden). `staleCellDraws` now only counts with the switch off, so it reads **0** with it on.
    - **Tests:** `SkullCellHideTest`, 5 tests:
      - a departed skull is hidden the same frame while its neighbour still draws;
      - a skull re-added before the rebuild stays with vanilla;
      - a skull added after the build is never counted as departed;
      - a rebuild clears the count;
      - off is the old way.

67. **Checkpoint 14 installed** (`2026.12.10+39c47ae.away.cp14`, **1095 tests, 0 failures**): items 65 (Player Size) and 66 (skull cells hide at once) are now in the TEST jar (nodev variant, SHA-256 verified after copy). The rollback is cp13.
    - **What to test:**
      - **Player Size:** look at a player with a custom size (or set your own Size X/Y/Z and check in F5). Their name tag should sit at the head and never drift upward over time. Toggling Reuse Entity States or Pose-Only Refresh must not change it.
      - **Skulls:** in a dungeon, break or watch a kept skull change (a secret, a lever head). It should vanish or change in the same frame, never show the old head for a moment, and never show two heads.
      - **Prof:** `blockEntityFilter.cellBudget.staleCellDraws` should read 0, and `hiddenCellFrames` counts how often the fix applied.

68. **Three §5 flags closed** (1095 tests, 0 failures; committed, not yet in a jar).
    - **GUI Item Cache Size:** the guessed cap of 512 on the shared GUI item cache is now a setting, Render Engine > Tuning > **GUI Item Cache Size**.
      - The HUD Engine overlay's "Tun" line shows it as `gui items size/cap pk peak`.
      - The prof adds `caches.guiItem.sharedPeak` and `sharedMax`, plus `Tunables.guiItemSharedMax`.
      - Lowering the cap now really shrinks the cache: before, an LRU like this one dropped only one entry per insert, so it never shrank below its old size.
      - The default stays 512. It has never filled: 0 evictions, and sizes of 302, 59 and 11 at dump time. Those sizes are only lower bounds, so `sharedPeak` from the next test is the number to derive the cap from.
    - **`AeternaProfiler.onDisconnect()` deleted:** nothing called it, and a profiling session runs across a disconnect by design.
    - **`ProfVulkanEncoderMixin` comment corrected (from javap):** `submit()` closes submit N, opens N+1 and waits on N−1, the previous submit, so one submit stays in flight. The old "N-2" counted from the newly opened submit.
