# Tier 1 Render, Allocation, Hitch & Bug-Fix Handoff (Hydrogen Medium)

First read `C:\Users\jonah\Documents\engineerClient\GEMINI.md` and `C:\Users\jonah\Documents\engineerClient\AGENTS.md`.
All root causes below were already proven via source inspection, Minecraft `26.3` / Sodium / Polydium bytecode, Spark (`wRsdvphBgd`), and FrameWatch v2 logs. **Do not re-audit from scratch** — implement the complete set cleanly, add regression tests where noted, and verify with Gradle.

> **Important Constraints:**
> - **Do NOT touch** `/aeterna prof` (`src/aeterna/prof/*`, `Prof*Mixin.java`) — that is owned by the Neon session.
> - **Keep Polydium `occlusionCulling` OFF** (`config/polydium.json`).
> - **Never break `AGENTS.md` HUD invariants:** all EngineerClient HUDs use `Module.HUD(...)` with zero-alloc `stateHash` returning `0L` when idle, and `HudRetainedCacheMixin` priority stays `> 1000` (`1100`).
> - **Build & Test Command (no `gradlew` in repo root):**
>   ```powershell
>   C:\Users\jonah\.gradle\wrapper\dists\gradle-9.4.1-bin\arn2x92ynaizyzdaamcbpbhtj\gradle-9.4.1\bin\gradle.bat "-Dkotlin.daemon.jvmargs=-Xmx4g" "-Dorg.gradle.jvmargs=-Xmx4g" test --tests "RetainedArchitectureTest" --tests "HudHashTest" --console=plain
>   ```
>   Final check once all edits are done: add `build` to the same command (Loom `build` does not run `test` automatically).

---

## 1. P0 — Fix Broken Frustum Culling & Duplicate Visibility Checks

1. **`src/aeterna/mixin/FrustumAccessor.java` & `src/aeterna/culling/SpatialVisibilityCache.java`:**
   - **Bug:** MC `26.3` `Frustum.cubeInFrustum(double×6)` returns JOML `FrustumIntersection.intersectAab` (`-2` inside, `-1` intersect, `0..5` outside left/right/bottom/top/near/far). All 6 call sites in `SpatialVisibilityCache.java` (`:252, :428, :464, :694, :767, :908`) check `== 0` (or `!= 0` at `:767`), treating planes `1..5` (~83% of off-screen space, including everything behind the camera) as visible!
   - **Fix:**
     - Replace `aeterna$cubeInFrustum` with a mixin method `boolean aeterna$testAab(double minX, double minY, double minZ, double maxX, double maxY, double maxZ)` on `Frustum` that calls `this.intersection.testAab((float)(minX - this.camX), (float)(minY - this.camY), (float)(minZ - this.camZ), (float)(maxX - this.camX), (float)(maxY - this.camY), (float)(maxZ - this.camZ))` (zero `AABB` alloc, half the FP work, impossible to misread return codes).
     - Update all 6 sites in `SpatialVisibilityCache.java` (`!frustumAccess.aeterna$testAab(...)` for culled; at `:767` check `frustumAccess.aeterna$testAab(...)` before caching `cachedShouldRender = false`).
     - In `beginExtract()` (`:241-248`): move `cell.ensureBounds()` **before** `EntityCulling.cullsCell(cell.sectionKey, cell.hasNamedOrGlowing)` so `hasNamedOrGlowing` is never permanently stale.
     - In `checkDynamicEarlyCull()` (`:421-478`): don't run the frustum test a second time at `:464` if `:428` already tested the resident's fresh bounds.
     - In `handleRigidVisibility()` (`:924-930`): pass the already-computed `sodiumVisible` into `isOccludedByWall` instead of calling `ModCompat.isBoxVisibleInSodium` a second time at `:642`.
     - In `isOccludedByWall()` (`:626-635`) & `ClientLevelMixin.java:240-253`: cap `hasBodyLineOfSight` raycasts per frame even after `worldGeometryEpoch` bumps so chunk loads / `setSectionRangeDirty` don't cause a same-frame raycast stampede.

---

## 2. P0 — Kill `VertexReplay` 86.6% Miss Storm & `ItemGpuBatchManager` Dead Skull Path

1. **`src/aeterna/RenderStateCache.java:280, 316-328`:**
   - **Bug:** `remember()` sets `stateHolder.aeterna$setStaticPose(staticPose)` *before* computing `movingPaced`, so every moving paced mob gets `staticPose == true` -> enters `SubmitReplay` + `VertexReplay` (3-frame warmup) -> misses 86.6% of the time (`804k` misses/10s), allocates unpooled `Entry`/`Key`/`float[18]`/`byte[]`, AND blocks `ItemGpuBatchManager.tryBeginModel()` (`:302`) from caching worn items/skulls.
   - **Fix:** Only set `aeterna$setStaticPose(staticPose && !movingPaced)`.
2. **`src/aeterna/gpu/ItemGpuBatchManager.java:315-318`:**
   - **Bug:** `tryBeginModel()` rejects any `state` other than `Unit.INSTANCE` or `Float`, making `Key.setModel()`'s `if (state instanceof SkullModelBase.State)` (`:646`) unreachable dead code.
   - **Fix:** Allow `state instanceof SkullModelBase.State` in `tryBeginModel()` so worn skulls on moving mobs/players batch on GPU.
3. **`src/aeterna/Diagnostics.java:53-57` / `ModelFeatureRendererMixin.java:23`:**
   - **Bug:** `MODEL_MISSES.merge(model.getClass(), 1L, Long::sum)` boxes a `Long` on every model draw miss.
   - **Fix:** Use `Reference2LongOpenHashMap<Class<?>>` (`addTo(model.getClass(), 1L)`), zero boxing.

---

## 3. P0/P1 — Eliminate Top GC Allocators (~200–350 MB/s Churn)

1. **`src/culling/CullState.kt:51-63` (`TileRule.kt:21-26`):**
   - Replace `TileRule.tilesAt(bx)` / `TileRule.tilesAt(bz)` (allocates 2 `IntRange`s per call, ~50–100 MB/s!) with the existing zero-alloc `TileRule.span(block)` packed-int helper.
2. **`src/pov/PosePov.kt:128, 298-302`:**
   - In `wants()`, check `LeapMenu.isLeapScreen(mc.gui.screen())` **before** checking `ShowIn.allows(places)`, and replace the `buildList` getter on `places` with a zero-alloc check so closing the Leap Menu allocates 0 bytes/frame.
3. **`src/dev/recorder/PacketFate.kt:146-154`:**
   - Do not leave `onReceive<Packet<*>>` subscribed when `!Rec.active` (it defeats `EventBus` `EmptyInvoker` for 100% of Minecraft packets on Netty and bundled Render-thread packets!). Dynamically subscribe/unsubscribe when recording starts/stops.
4. **`src/adm/clickgui/settings/impl/BooleanSetting.kt` & `Setting.kt`:**
   - Add a non-volatile primitive `@JvmField var raw: Boolean = default` kept in sync on writes, and return `raw` directly from `getValue()` when `UiHost.composing == 0` (eliminates `@Volatile` acquire barrier + `java.lang.Boolean` boxing on 150k–1M reads/sec).
5. **`src/culling/EntityVisibilityBridge.kt:107-146` & `src/adm/mixin/mixins/EntityRendererMixin.java:22-41`:**
   - Avoid running `Highlight`/`ScoreboardNametags`/`PuzzleSolvers`/`LividSolver` `shouldHide` checks twice per visible entity per frame when `EntityVisibilityBridge` already evaluated it.

---

## 4. P1 — Eliminate All 8–26 ms Gameplay & Warp Hitches

1. **23.73 ms DungeonClear `Inflater.inflate` freeze (`src/EngineerClient.kt:197-201` & `src/mimic/MimicFinder.kt:176-283`):**
   - Add `MimicFinder.enabled` to the `PackWarm` background preload gate in `EngineerClient.kt:197-201` so `SecretPack.bundled` never gunzips synchronously on the tick thread.
   - Budget `MimicFinder.look()` to at most `8` DDA raycasts per tick (round-robin across unseen chests) instead of firing 75–150 400-step raycasts on room entry (kills the 8.62 ms hitch).
2. **20.7–25.8 ms Hypixel `/warp` command re-registration stalls (`src/dungeon/PosMsgCommand.kt:24-27`, `src/adm/AdmMod.kt:64-68`, `src/adm/commands/SoopyCommand.kt:12-26`):**
   - `ClientCommandRegistrationCallback` fires on **every Hypixel server swap**. Cache the built Brigadier child nodes / `SoopyCommand` `HashSet` (instead of `listOf().contains()`) once at startup instead of rebuilding 8× `PosMsgCommand` trees and re-running Commodore reflection on every warp.
3. **`ClientLevelMixin.java` `doAnimateTick` (`src/aeterna/mixin/ClientLevelMixin.java:41-357`):**
   - Shrink chunk preload loop from `[-3, 3]` (49 chunks) to `[-2, 2]` (25 chunks — `nextInt(32) - nextInt(32) ∈ [-31, 31]` never leaves `±2`).
   - Use the non-atomic `SingleThreadedRandomSource` already passed into `doAnimateTick` (or redirect `this.random` inside `doAnimateTick`) to eliminate **8,004 `AtomicLong` CAS ops/tick**.
   - Skip `aeterna$fastAnimateFluidState` when Polydium is loaded (Polydium `MixinAnimateTickFluid` already does this with zero `pos.asLong()`).
   - Clear `AETERNA$BIOME_AMBIENT_CACHE` and `aeterna$lastSafeBiome` in `Aeterna.clearAllCaches()`.
4. **`RunRecorder` (`src/adr/RunRecorder.kt:155-167, 354-370, 434, 621-737, 853-878`):**
   - Move `confirm()` directory/file/`GZIPOutputStream` creation off the tick thread onto its background writer executor.
   - Skip `recordEntityEquipment()` on `ArmorStand`s unless they actually have equipment changes; avoid `party.joinToString("|")` every tick; in `onFrame()`, check `yaw == lastFrameYaw && pitch == lastFramePitch` *before* formatting strings.
5. **`RefreshRatePacer.java:13, 25-27`:**
   - Poll `window.findBestMonitor()` on a 2-second wall-clock timer (`System.nanoTime()`) instead of every 120 frames (which polls native SDL 16.7×/sec at 2,000 FPS).

---

## 5. P1 — Retained HUD Cache Rebuild Storm (72–137/s -> ~5–15/s) & `AdmClickGui`

1. **`src/aeterna/gui/RetainedHudCache.java:189-247, 525, 575, 578`:**
   - Clamp fade timers in fingerprints: `overlayMessageTime <= 20 ? overlayMessageTime : 21`, `toolHighlightTimer <= 10 ? toolHighlightTimer : 11`, and clamp `titleTime` during its constant-alpha stay window.
   - Throttle `computeHotbarBarsFingerprint` and `computeStaticPacketsFingerprint` to run **once per client tick** (not 2,000 FPS!) — eliminates `Reference2ObjectArrayMap.get` (`0.78%` self).
   - Destroy the 5 offscreen `TextureTarget`s when `shouldBypass` turns true (toggle off / leave world) so ~147–332 MB VRAM isn't leaked.
   - Scope `MappableRingBufferHudMixin` to **GUI ring buffers only** (sized to `12` slots for 5 layers + main × 2 in-flight) instead of globally 3.33× inflating every world/staging ring buffer.
2. **`src/hud/EngineerHudCache.kt:230-236`, `src/adm/features/ModuleManager.kt:124`, `src/splits/SplitsLook.kt:328-386`:**
   - Move the 5 Dungeon Map live player markers back to the lightweight live overlay pass (per `AGENTS.md`) instead of flushing a full-screen offscreen `TextureTarget` 60×/sec.
   - Throttle `SplitsLook` layout rebuilds to 10–20 Hz (or only when displayed hundredths/text actually change).
3. **`src/gui/GuiPanels.kt:126`, `src/gui/AdmClickGui.kt:98`, `src/gui/GuiKit.kt:40, 88, 104, 111`, `src/gui/SettingViews.kt:199-251`:**
   - Only wrap `ModuleView.draw` in `ui.clipped(...)` when actually animating/clipping (`shownP < 1f || expandP > 0f`), NOT on collapsed static rows!
   - Separate panel layers with `nextStratum()` so `GuiRenderState` stops running `indexedIntersection` across 400–600 overlapping elements.
   - Call `mc.textInputManager().startTextInput(it)` only on focus change (not every frame!).
   - Fix eager `Color.hoverTint(t)` allocation when `t <= 0f`, and cache `Enum<*>.optionLabel` strings + widths.

---

## 6. P1/P2 — Lifecycle Leaks, Dead Mixins & Thread-Safety Cleanup

1. **Disable `StringSplitterWidthMixin`** in `AeternaMixinPlugin` when Polydium `PreparedTextCache` is loaded (0% hit rate with Polydium).
2. **Fix whole-`ClientLevel` retention leaks** in `GpuRegionBatchManager.clearAll()`, `RigidGpuBatchManager.clearAll()`, `HologramGpuBatchManager.clearAll()`, `ItemGpuBatchManager.clearAll()`: null `activeLevel` and clear/null entries in `POOL_DRAW_ITEMS`, `POOL_SOLID_DRAWS`, `POOL_ITEMS`, `SLICE_POOL`; clear `ObfuscatedGlyphs.POOLS` in `Aeterna.clearAllCaches()`.
3. **Fix `RenderUtils.kt`:** Route the 4 private `BoxBatch`es (`Highlight`, `HighlightLook`, `ItemHighlight`, `DevArrows`) into the shared `frameBoxes` batch.
4. **Fix Netty-thread race in `src/adm/utils/skyblock/dungeon/DungeonListener.kt:103-135`:** Marshal `dungeonTeammates` / `puzzles` / `dungeonStats` mutations onto `mc.execute { ... }` (client thread) instead of mutating `ArrayList` directly on the Netty IO thread.
5. **Pin with JUnit tests:** Add a regression test in `test/` verifying `Frustum` visibility semantics (all 6 outside planes `0..5` return `false`, `-2/-1` return `true`), `TileRule.span` equivalence to `TileRule.tilesAt`, and `RetainedHudCache` timer clamping (`overlayMessageTime > 20` produces identical hash).
