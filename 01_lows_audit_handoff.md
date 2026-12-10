# Skyblock & Dungeons Render-Stack Audit & Telemetry Handoff (Data-Gathering Phase)

First read `C:\Users\jonah\Documents\engineerClient\GEMINI.md`, `C:\Users\jonah\Documents\engineerClient\AGENTS.md`, and `C:\Users\jonah\.gemini\config\skills\mod-deep-audit\SKILL.md`.

## Overall Goal & Phase Boundary
- **Goal:** Gather all data, bytecode/source evidence, and telemetry needed to design a fully optimized render stack and performance architecture for Minecraft `26.3` (Vulkan / RenderPearl) with EngineerClient installed—specifically tuned for **Hypixel Skyblock and Dungeons** (including new architecture proposals where warranted).
- **Phase Boundary (Data Gathering & Diagnostics Only):**
  - **DO NOT implement render-stack optimizations or rewrites yet.** This phase is strictly for auditing, data gathering, architectural mapping, and (as specified below) planning/building unified GPU + CPU diagnostic telemetry.
  - Keep any temporary analysis scripts in your session `scratch/` directory.
  - **Keep Polydium `occlusionCulling` OFF** during any testing (`config/polydium.json` has `"occlusionCulling": false` intentionally due to prior regressions; do not recommend turning it on).
  - **No band-aid fixes or guesswork:** Prove every finding against actual source, bytecode (`javap`), FrameWatch v2 dumps, Spark profiles, or logs. If a subsystem is already clean or near its hardware floor, state that honestly.

---

## 1. GPU-Capped Analysis: Removing Sodium/Polydium vs. Direct GPU Optimization

The user is **significantly GPU-capped** (Render-thread Spark profile `wRsdvphBgd` shows `PresentThread` / Vulkan at `69.95%`). Audit both paths below so we have complete data before designing the end architecture:

### A. Sodium & Polydium Removal / Ownership Audit
Inspect `sodium-fabric-0.9.4-beta.2+mc26.3.jar`, `polydium-1.4.27+26.3.jar`, and `config/sodium-options.json` / `config/polydium.json` (via `javap` / manifest / mixin configs) alongside Aeterna's integration points:
1. **What Sodium actually provides in MC `26.3` (Vulkan / RenderPearl):**
   - Map every active Sodium feature in this pack (chunk meshing/culling, `SodiumWorldRenderer.isBoxVisible`, entity/block-entity culling, `SodiumExtra` / frame counter, etc.) and separate what is genuinely helping vs. redundant or adding CPU/GPU overhead.
   - Check Aeterna's current hooks: `ModCompat.SodiumCompat` (`SodiumWorldRenderer.isBoxVisible` called from `SpatialVisibilityCache`) and `SodiumExtraFrameCounterMixin`.
2. **What Polydium actually provides in MC `26.3`:**
   - Map every active Polydium optimization (`PreparedTextCache`, `MixinEntityRendererCache`, `TextureList` / `RenderTypePrepareMixin`, GUI/font/entity optimizations, etc.).
   - Check what Aeterna already implements and currently yields to Polydium at classload/runtime:
     - `AeternaMixinPlugin` disables `GuiTextRenderStateMixin` when `org.polyfrost.polydium.client.perf.PreparedTextCache` is present, and disables `EntityRenderDispatcherWrapMixin` when `org.polyfrost.polydium.mixin.client.perf.MixinEntityRendererCache` is present.
     - `ModCompat.HAS_POLYDIUM_TEXT_CACHE` disables `GuiTextCache` (`Aeterna.java` logs yielding GUI prepared-text cache to Polydium).
     - `RenderTypePrepareMixin` identity-checks Polydium's cached `TextureList`.
     - `PreparedTextBoundsMixin` caches `bounds()` on `PreparedTextBuilder` outputs from either Polydium or Aeterna.
3. **Ownership Gap Analysis:**
   - For each valuable capability in Sodium and Polydium, document:
     - Does vanilla `26.3` RenderPearl or Aeterna already cover it?
     - If not, what exact subsystem would Aeterna/EngineerClient need to own to **remove Sodium and Polydium cleanly** (and what GPU/CPU savings or architectural simplifications removing them would unlock)?

### B. Direct GPU-Side Optimization Audit
Because the frame budget is GPU-bound, gather concrete data on where GPU time and command-submission overhead are going in Skyblock & Dungeons:
1. **Draw Calls, State Changes & Submissions:**
   - Count and categorize draw calls, pipeline/shader binds, texture/sampler binds, and descriptor/UBO updates across world terrain, entities, skulls/block entities, holograms/armor stands, particles, EngineerClient ESP/lines/boxes/beams (`RenderUtils`), and GUI/HUD layers.
2. **GPU Memory, VMA & Ring-Buffer Pressure:**
   - Audit `RigidGpuBatchManager` (1 `GpuBuffer` per mesh via `GpuRetainedPool.createVertexBuffer` vs. slabbing like `HologramGpuBatchManager`), `ItemGpuBatchManager`, `GpuRegionBatchManager`, `HologramGpuBatchManager`, `GpuRetainedPool`, `RetainedHudCache`, `DynamicGpuDataUboMixin`, and `MappableRingBufferHudMixin` (`RING_BUFFER_SLOTS = 10` applied globally).
   - Investigate `Vma.nvmaCreateBuffer` (`52` slow samples in `1206-012832`), `vkBeginCommandBuffer` (`101`), `vkAcquireNextImageKHR` (`39`), `vkWaitSemaphores` (`279`), and `PresentThread.drain` (`545`).
3. **GPU Workloads Specific to Skyblock & Dungeons:**
   - Overdraw and alpha-blended layers (holograms/name tags, particles, translucent geometry, HUD/overlay blits).
   - Vertex/index throughput on high-entity-density scenes (Dungeon clear/boss, Hub/Crimson Isle, skull/armor-stand spam) and whether `VertexReplay` / `SubmitReplay` / `GpuRegionBatchManager` / `RigidGpuBatchManager` / `ItemGpuBatchManager` can batch or instance further on the GPU.

---

## 2. Unified GPU + CPU Telemetry Command Specification

> **Note:** This section defines the diagnostic tooling we need to build *before* any render-stack rewrite so an AI agent has complete, ground-truth GPU + CPU data from live Skyblock/Dungeon runs. Do not implement render-stack optimizations alongside it.

Design and specify (and, once approved/scoped, implement) a unified profiling command—extending or complementing `/aeterna framewatch` (`FrameWatch.java`), `/aeterna report` (`Diagnostics.java`), and Spark—such as `/aeterna prof` (e.g., `start [seconds]`, `stop`, `dump`):

1. **Frame-Time Distribution & Tail Latency:**
   - Total frame count, duration, avg / p50 / p95 / p99 / p99.9 / max frame times, and slow-frame (`>= 2 ms`, `>= 5 ms`, `>= 16 ms`) counts and percentages.
   - Correlated per-slow-frame context (`screen`, `players`, Skyblock `area` / Dungeon `Clear` / `Boss` / `P3Sim`, camera/entity counts).
2. **CPU Phase Breakdown (Per-Frame & Windowed):**
   - `extract`, `world`, `hud` (including `hudRebuilt` layer mask: `HOTBAR`, `MODS`, `ENG_STATIC`, `ENG_DYN`, `STATIC`), `tick`, `present` / `PresentThread` wait, and EngineerClient module tick/render costs (`DungeonMap`, `RunRecorder`, `RenderUtils`, `AdmClickGui`, etc.).
3. **GPU Pass, Draw & Resource Telemetry:**
   - **Per-pass GPU & CPU-submit timings:** World terrain, entities, block entities/skulls, particles, translucent/overlays, HUD layers, and open GUI/screens (using RenderPearl/Vulkan GPU timestamp queries if available, plus CPU render-pass command-recording timings).
   - **Draw & state counters per pass:** Total draw calls, instanced draw calls, vertex count, index/triangle count, pipeline/shader switches, texture/descriptor binds, and UBO/ring-buffer uploads (bytes + count).
   - **GPU allocation & sync events:** `GpuBuffer` / VMA buffer creates/destroys, staging uploads, and swapchain/semaphore waits.
4. **Subsystem & Cache Effectiveness:**
   - Hit/miss/eviction/upload rates for all Aeterna caches (`RetainedHudCache`, `GuiItemCache`, `GuiTextCache`, `RenderStateCache`, `SpatialVisibilityCache`, `RigidGpuBatchManager`, `ItemGpuBatchManager`, `GpuRegionBatchManager`, `HologramGpuBatchManager`, `VertexReplay`, `SubmitReplay`), plus Sodium/Polydium counters where exposed.
   - Breakdown of active scene load: visible/culled chunks, visible/culled entities, block entities/skulls, armor stands/holograms, and active particles.
5. **Memory, GC & Allocation Pressure:**
   - Heap used/committed deltas, allocation rate (MB/s), GC pause count & total GC ms per window, and top allocation-heavy phases/frames.
6. **AI-Friendly Output Format:**
   - Write a compact, structured summary + machine-triageable JSONL/CSV trace (e.g., `aeterna-prof-<timestamp>.json` / `.jsonl`) in the game directory so an AI agent can analyze it via a short Python script without reading raw multi-megabyte logs end-to-end.
   - Include zero-alloc / low-overhead recording invariants so the profiler itself does not distort 0.1% lows when active.

---

## 3. Existing 0.1% Low, Tail-Latency & Aeterna Integrity Audit Targets

### Environment & Telemetry Already Available
- **Codebase:** `C:\Users\jonah\Documents\engineerClient` (branch `main`, includes `bd86381d`, `962862f6`, `20bab115`, and subsequent `RetainedHudCache` / `EngineerHudCache` / `LcmStyle` HUD fixes).
- **Live Testing Instance:** `C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft`
  - Newest FrameWatch v2 log: `aeterna-frames-1206-012832.txt` (includes `F,` per-slow-frame `extract`/`world`/`hud`/`tick`/`present`/`hudRebuilt`/`gc` breakdowns, `P,` `PresentThread` stacks, `S,` render-thread stacks, `W,` frame times, and `D,` 10s cache/heap deltas), plus `aeterna-frames-1206-005907.txt` and `aeterna-frames-1206-005621.txt`.
  - Logs & configs: `logs\latest.log`, `aeterna-report.txt`, `config\polydium.json`, `config\sodium-options.json`, `config\immediatelyfast.json`.
- **Newest Spark Profile:** `C:\Users\jonah\Downloads\wRsdvphBgd.sparkprofile` (and `hM53GdQwXa.sparkprofile` for comparison), analyzed with:
  `python C:\Users\jonah\.gemini\config\skills\mod-deep-audit\scripts\analyze_sparkprofile.py <path> "Render thread" 25`
  *(Note: positional arguments only—`<path> [thread_substr] [top_n]`.)*
- **Installed perf mods to check for overlap/interactions (inspect via `javap` only when relevant):** `polydium-1.4.27+26.3.jar`, `sodium-fabric-0.9.4-beta.2+mc26.3.jar`, `ImmediatelyFast-Fabric-1.17.1+26.3.jar`, `particle_core-0.3.3+fix1+26.2.jar`, `moreculling-fabric-26.3-1.9.2.jar`, `obe+26.3-1.2.17.jar`, `lithium-fabric-0.26.4+mc26.3.jar`, `modernfix-5.27.21-build.1.jar`, `ferritecore-9.0.0-fabric.jar`, `BadOptimizations-3.0.1-26.1-4.jar`, `OneConfig` + `polycompose`.

### Priority Targets to Investigate
1. **JVM GC & Render/Tick Thread Allocation Pressure:**
   - `1206-012832` showed `GC_frames=2` (`470 ms` total GC time) and heap swings from `1.85 GB` (`1852/8192`) to `6.80 GB` (`6804/8192`) across 10s `D,` windows. Find the biggest per-frame/per-tick allocators across `aeterna` (`VertexReplay`, `SubmitReplay`, `RenderTypePrepareMixin` still allocates `new Matrix4f(modelView)`, `SpatialVisibilityCache`, `NameTagVisibility`, `TextLayoutCache`) and `engineerclient` (`EventBus`, `RunRecorder`, `SecretPing`, `PosePov`, `RenderUtils` `drawBoxes`/`drawLine`/`drawCylinder`/`drawBeaconBeam`, `BooleanSetting.getValue`, HUDs, `AdmClickGui`).
2. **Worst-Case Tick & World-Update Spikes:**
   - Audit `ClientLevel.doAnimateTick` (`150` slow samples in `1206-012832`), `RunRecorder` (`recordEntities` / `recordSkulls`), `DungeonScan` / `MapPrediction`, `ChunkCulling`, `SDL_PollEvent` (`79` samples), and `ClassLoader.defineClass` (`26` samples) for single-tick spikes (>2 ms) and bursty work that causes 0.1% low hitches.
3. **Entity Visibility & Geometry Replay Overhead:**
   - Audit `SpatialVisibilityCache` (`5.86%` Render thread in `wRsdvphBgd`, `Frustum.cubeInFrustum` `1.63%` self), `VertexReplay` (`3.69%`, `vertexMisses` up to `804,778` in a 10s `D,` window), `GpuRegionBatchManager` (`cellUploads` up to `137` per 10s window), and `RigidGpuBatchManager` (`rigidUploads=234, rigidHits=151` in a clear window).
4. **Open-GUI / Text / `AdmClickGui` Spikes & FrameWatch Blind Spots:**
   - Check why `AdmClickGui` caused elevated slow frames (`5,684` in `1206-005621`) and whether remaining `Tekst`-style techniques (single-quad shadow/bold glyphs, `stringQuads` 1 MB `QuadPage`s, `VertexBufferWriter` packed vertex push) or `AdmClickGui` caching meaningfully help 0.1% lows.
   - Check why `8,151 / 11,753` `S,` entries in `1206-012832` still logged empty stacks (likely `2.0–2.3 ms` frames completing between Windows `LockSupport.parkNanos(250_000L)` wakeups) if relevant to profiling accuracy.
5. **Aeterna Stack Bug & Silent-Fallback Audit:**
   - Audit the entire `src\aeterna` stack (and its mixins/accessors) for **correctness bugs, stale-cache/rendering glitches, and performance features that silently aren't working or silently fall back**.
   - Specifically verify whether each Aeterna optimization (`RetainedHudCache`, `GuiItemCache`, `GuiTextCache`, `RenderStateCache`, `EntityResident`, `SpatialVisibilityCache`, `RigidGpuBatchManager`, `ItemGpuBatchManager`, `GpuRegionBatchManager`, `HologramGpuBatchManager`, `VertexReplay`, `SubmitReplay`, `RenderTypePrepareMixin`, `FullbrightLightmapHook`, `ClientLevelMixin`, `DynamicGpuDataUboMixin`, `PreparedTextBoundsMixin`, `StringSplitterWidthMixin`, etc.) is **actually wired in, hitting its fast path as intended, invalidating cleanly on world/server/dimension/settings transitions, and free of silent no-ops, mod-compat conflicts, or visual/state bugs**.
   - Cross-check `aeterna-report.txt`, `logs\latest.log`, and `D,` cache-hit/miss counters in FrameWatch logs to prove whether any optimization is dead, bypassed, or thrashing.

---

## Required Output Format for the Audit
1. **GPU-Capped & Sodium/Polydium Ownership Report:** Concrete breakdown of what Sodium & Polydium do in `26.3`, what Aeterna already covers/yields, what it would take to remove them cleanly, and the top direct GPU-side bottlenecks.
2. **0.1% Low & Tail-Latency Diagnosis:** Plain-English summary (tied to concrete in-game frame times, stutters, and hitches) backed by exact numbers from FrameWatch, Spark, and source/bytecode.
3. **Aeterna Stack Bugs & Silent Perf Failures:** Concrete bugs, visual/state glitches, or Aeterna performance features found to be silently bypassed, miswired, or thrashing (with proof of what actually happens in-game).
4. **Unified Telemetry Command Spec / Implementation Plan:** Concrete design (target files, hooks, GPU/CPU counters, output schema, overhead bounds, and tests) for the unified GPU + CPU diagnostic command.
5. **Proposed Render-Stack & Performance Architecture (Design Only — Do Not Implement Yet):** Ranked architectural changes and optimizations ordered by expected GPU & 0.1%-low impact, ready for review once telemetry data is collected.

---

## Context & Verified Baseline from Prior Session

*(Do not waste time re-discovering these already-verified facts and completed fixes.)*

### Already Implemented & Pushed on `main` (`bd86381d`)
1. **Retained HUD Cache & Layer Split:**
   - `RetainedHudCache.java`: removed `System.nanoTime()` on `ChatScreen` (now hashes `1`), replaced `hudTick / 5` on all potion effects with per-effect state (`endsWithin(200)` only for `<10s` flicker), added `GuiRenderStateFlag` + `GuiRenderStateFlagMixin` to skip `TextureTarget` allocation/clear/`GuiRenderer.render()`/blit on empty layers (like `LAYER_THIRD_PARTY_MOD_HUDS` with 0 active HUD mods), and split `LAYER_ENGINEER_HUDS` into `ENGINEER_STATIC_LAYER` (`20 Hz` check) vs `LAYER_ENGINEER_HUDS` (`ENG_DYN`, `60 Hz` check) while keeping `LAYER_COUNT == 4`.
   - `EngineerHudCache.kt`: adaptive per-HUD volatility bucketing (`VOLATILE_WINDOW_TICKS = 40`), `20 Hz` static hash throttling + O(1) early return when tick/frame/screen/count match, and moved `renderLiveMapPlayers` into the `60 Hz` `ENG_DYN` pass (instead of live every frame at 730+ FPS).
   - `HudLayer.kt` & `ModuleManager.kt`: kept 4-argument `HudLayer.render(...)` JVM signature intact (so `HudOnScreenMixin` applies cleanly) and routed static/dynamic filtering via `HudLayer.renderFiltered(...)`.
   - `Performance.kt`, `DungeonMap.kt`, `MapSizes.kt`: `Clock HUD` hashes 60s buckets when `seconds == false`; `DungeonMap` returns `tickToken()` on CME instead of `System.nanoTime()`; added zero-boxing `MapSizes.paddingInt()`.
2. **GPU Batching & Texture Prepare:**
   - `RigidGpuBatchManager.java`: added `256`-entry `UNREFERENCED_LRU` so rigid meshes survive transient culls/despawns instead of immediate retire, and replaced `ByteBuffer.wrap` in `toEntityLocal` with `VarHandle`.
   - `ItemGpuBatchManager.java`: lowered `MIN_DYNAMIC_GPU_VERTICES` from `256` to `96` (pinned in `RetainedArchitectureTest`) and replaced `ByteBuffer.wrap` in `toItemLocal` with `VarHandle`.
   - `RenderTypePrepareMixin.java`: identity-checks Polydium's cached `TextureList` to skip per-frame `.toArray()` rebuilds.
   - `DynamicGpuDataUboMixin.java`: pre-sizes `"Dynamic Transforms UBO"` initial capacity from `2` to `256`, eliminating all 7 consecutive resize stalls on join.
3. **Text, Culling, `doAnimateTick`, FrameCounter & ADR:**
   - `PreparedTextBoundsMixin.java`: caches `bounds()` on `Font$PreparedTextBuilder` (matching `Tekst`'s `TextData.bounds()`).
   - `StringSplitterWidthMixin.java` & `GuiTextCache.java`: caches `stringWidth(FormattedCharSequence)` directly on `GuiTextCache.SafeCharSequence`.
   - `SpatialVisibilityCache.java`: checks `canDeferRoutineRaycast` before `ModCompat.isBoxVisibleInSodium` in `isOccludedByWall`, and moved `canFrustumSkip` / `Leashable.isLeashed()` inside `if (cubeInFrustum == 0)` in `checkDynamicEarlyCull`.
   - `ClientLevelMixin.java`: widened `aeterna$animChunks` preload from `-2..+2` to `-3..+3` (covers vanilla's radius-32 `doAnimateTick` pass).
   - `SodiumExtraFrameCounterMixin.java`: caches `extraSettings` singleton and polls `showFps`/`showFPSExtended` every 128 frames instead of `Method.invoke` every frame.
   - `HudCapture.kt`: skips copying/sorting `listedOnlinePlayers` in `tab()` when `PlayerInfo`, `tabListDisplayName`, `team`, prefix/suffix, and `tabListOrder` are unchanged.
4. **FrameWatch v2 (`FrameWatch.java`, `GameRendererMixin.java`, `MinecraftLatencyMixin.java`):**
   - `newFrame()` now runs at `Minecraft.renderFrame` `HEAD`.
   - Slow frames emit `F,` (`extract`, `world`, `hud`, `tick`, `present`, `hudRebuilt`, `gc`, `screen|players|area`), `P,` (`PresentThread` stack when Render thread parks in `PresentThread`), and `D,` (10s cache + `heapMB` deltas).

### Measured Baseline Progression (Dec 3 → Dec 6 Latest)
| Metric | Dec 3 (`1203-030311` / `d8X7h0ZMx1`) | Dec 6 Latest (`1206-012832` / `wRsdvphBgd`) |
|---|---|---|
| **Frame time avg / p50** | `1.39 ms` / `1.31 ms` | `1.37 ms` / `1.32 ms` (~730 FPS) |
| **p95 / p99 / max** | `2.38 ms` / `3.45 ms` / `33.55 ms` | `2.26 ms` / `3.05 ms` / `31.23 ms` |
| **Slow frames (`≥ 2 ms`)** | `11.75%` (`005621`) / `11.29%` (`005907`) | `10.37%` (`11,214 / 108,138`) |
| **HUD phase avg (slow frames)** | `RetainedHudCache` `22.3%` of samples | `0.038 ms` (`98.9%` reuse; `91.2%` `hudRebuilt=none`) |
| **Spark `EngineerHudCache`** | `1.85%` (`hM53GdQwXa`) | `0.21%` (`wRsdvphBgd`) |
| **Spark `renderLiveMapPlayers`** | `0.11%` (`hM53GdQwXa`) | `0.05%` (`wRsdvphBgd`) |
| **Spark `VertexReplay`** | `5.88%` (`hM53GdQwXa`) | `3.69%` (`wRsdvphBgd`) |
| **Spark `PresentThread` / Vulkan** | `61.57%` (`hM53GdQwXa`) | `69.95%` (`wRsdvphBgd`) |

### Build & Environment Notes
- No `gradlew` wrapper script sits in the repo root; Gradle `9.4.1` is cached at:
  `C:\Users\jonah\.gradle\wrapper\dists\gradle-9.4.1-bin\arn2x92ynaizyzdaamcbpbhtj\gradle-9.4.1\bin\gradle.bat`
- Always pass `"-Dkotlin.daemon.jvmargs=-Xmx4g" "-Dorg.gradle.jvmargs=-Xmx4g"` when running `gradle` to avoid Kotlin daemon OOM (`GC overhead limit exceeded`).
- In Fabric Loom here, `gradle build` does **not** run unit tests automatically—always run `gradle test --tests "RetainedArchitectureTest" --tests "HudHashTest" build ...` explicitly when verifying code changes.
- Note on `Zpew`: `962862f6` (`Zpew.kt`, `ZpewQueue.kt`, `ZpewMovingTest.kt`) was also committed to `main` alongside `bd86381d`.
