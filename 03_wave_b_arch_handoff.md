# Wave B Architectural Handoff — Deep Vulkan, Warp & Hub Optimization

> **Target session:** Fresh context on **Hydrogen (High)**.
> **Baseline (verified in-game via `/aeterna prof`):** `aeterna-prof-1207-171908.summary.json`
> - Dungeon Clear: **2,342 FPS** (`0.427 ms` avg), `p99 = 1.70 ms`, `p99.9 = 2.95 ms` (~339 FPS), GPU = `0.197 ms`
> - Crowded Hub (70+ players): **1,471 FPS** (`0.680 ms` avg), GPU = `0.221 ms`
> - Overall: **2.3x CPU-bound** (`0.466 ms` CPU vs `0.197 ms` GPU); **15,508 VMA buffer creates (`5.71 GB`)** in 150s

---

## 1. Persistent Vulkan Buffer Slab/Ring Pool + Cross-Warp Buffer Reuse (P0 — 0.1% Lows & Warp Hitches)

### Concrete Evidence
- **15,508 `vmaCreateBuffer` calls (`5.71 GB`, `160.5 ms` direct CPU stalls)** + **50,320 staging uploads** in 150s (`~103` VMA creates/sec).
- **6 of the top 8 worst frames (`19.8–29.6 ms`)** share the exact same fingerprint on every lobby/dungeon swap:
  - `draws = 0`, `vmaCreates = 10`, `allocKB = ~27,000 KB` (~27 MB), `unaccountedMs = 18–25 ms`, `submitMs = 7.5–7.7 ms`.
- Mid-gameplay `vkQueueSubmit` spikes (`7.5–16.1 ms`) correlate with dynamic VMA allocation/retirement contention.

### Architectural Goal
1. Audit `src/aeterna/gpu/GpuRetainedPool.java` and all 4 batch managers (`GpuRegionBatchManager`, `RigidGpuBatchManager`, `ItemGpuBatchManager`, `HologramGpuBatchManager`) plus `ProfVulkanDeviceMixin` / `vmaCreateBuffer` call sites to identify:
   - What exact **10 VMA buffers (~27 MB)** are created synchronously on every `setLevel` / world swap.
   - Where the ~103/sec steady-state VMA creates originate.
2. Replace per-mesh/per-batch individual `vmaCreateBuffer` + `close()` churn with a **persistent slab/ring sub-allocator** (or bucketed free-list pool by power-of-two size class) that **stays warm across world swaps** instead of freeing and reallocating on `clearAll()`.
3. Preserve zero-leak cleanup on game shutdown / explicit disable.

---

## 2. Eliminate First-Dungeon-Entry `42.6 ms` `ENG_STATIC` HUD Spike + `16.9 ms` First-Tick Spike (P0 — Max Spike)

### Concrete Evidence
- **`frame 71730` (`47.47 ms`):** `hudMs = 42.576 ms`, `vmaCreates = 0`, `allocKB = 1,601 KB`, `hudRebuilt = "ENG_STATIC"`, `ctx = "none|1|DungeonClear"`.
  - Happens once on first dungeon entry. Likely `DungeonMap` (or another static dungeon HUD) synchronously decoding/uploading textures or compiling layout on its first render.
- **`frame 70298` (`30.72 ms`):** `tickMs = 16.943 ms`, `extractMs = 3.057 ms`, `allocKB = 8,424 KB`, `ctx = "LevelLoadingScreen|1|DungeonClear"`.
  - Synchronous dungeon-entry init on the client tick thread (room scanner / map data / listener setup).

### Architectural Goal
1. Trace every widget rendered inside `RetainedHudCache.ENGINEER_STATIC_LAYER` when entering `DungeonClear` (`DungeonMap`, etc.) and pre-warm or move one-time texture/data initialization off the first render frame (`PackWarm` or background thread).
2. Trace `DungeonListener` / `DungeonScan` / `WorldEvent.Load` tick handlers on dungeon entry and offload or spread heavy synchronous initialization so first-tick `tickMs` stays `< 2 ms`.

---

## 3. Crowded Hub Drop-Off (`0.680 ms` in Hub vs `0.427 ms` in Dungeons) & `rigidGpu` Hit Rate (P1 — Avg FPS)

### Concrete Evidence
- `none|Hub` (45–77 players): `0.680 ms` avg (`1,471 FPS`), `ge2ms` rate `0.88%` vs. `none|DungeonClear`: `0.427 ms` avg (`2,342 FPS`).
- `caches.rigidGpu`: `312` uploads, **`6` hits**, `672,534` draws — investigate why `meshHits` is near zero relative to uploads.
- `worldSubmit` is now **`0.174 ms` (37% of avg frame)** and `extractWorld` is **`0.085 ms` (18%)**.

### Architectural Goal
1. Inspect `RigidGpuBatchManager` and `RenderStateCache` (`907K` rebuilds / 32.5% miss rate) to see why static/idle Hub NPCs & players miss the cache and fall back to full vanilla/Sodium `EntityRenderer.renderCuboid` extraction.
2. Reduce redundant uniform/texture binds in Aeterna's retained world draws (`TERRAIN_SOLID` + `ENTITIES_AND_FEATURES` combined are doing `150+` uniform binds/frame).

---

## 4. Verification & Rules
- **Build & test command (Windows PowerShell, no `gradlew` in repo root):**
  ```powershell
  & "C:\Users\jonah\.gradle\wrapper\dists\gradle-9.4.1-bin\arn2x92ynaizyzdaamcbpbhtj\gradle-9.4.1\bin\gradle.bat" "-Dkotlin.daemon.jvmargs=-Xmx4g" "-Dorg.gradle.jvmargs=-Xmx4g" test --tests "PingMenusTimingTest" --tests "AeternaProfilerTest" --tests "RetainedArchitectureTest" --tests "HudHashTest" --tests "Tier1FixesRegressionTest" build --console=plain
  ```
- **Copy jar for in-game testing:**
  `build\libs\engineerclient-dev-nodev.jar` -> `C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\mods\engineerclient-dev-nodev.jar`
- **Hard invariants:**
  - `AGENTS.md`: Zero-alloc `stateHash` returning `0L` when idle; `HudRetainedCacheMixin` priority `> 1000` (`1100`).
  - Keep Polydium `occlusionCulling: false`.
  - Zero ban risk: do not touch outbound packets, menu click timing, movement, or rotation.
  - Add headless JUnit regression tests for any new pool/cache/stagger invariants.
