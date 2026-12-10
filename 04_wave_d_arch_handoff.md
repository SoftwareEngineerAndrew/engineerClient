# Wave D Architectural Handoff — `185509` Deep Audit & Everything Still Open

> **First step for next clean session:** Run the `.summary.json` inspection command at the bottom of this file on the **most recent** `/aeterna prof` dump (starting from `aeterna-prof-1207-185509.summary.json`—or a newer capture if the user took one) and verify all numbers before editing. Follow `AGENTS.md` + `GEMINI.md` strictly.

---

## Latest Post-Deploy Audit (`aeterna-prof-1207-185509.summary.json` vs `182821`)

Captured after deploying the `2 Hz` HUD tier split, `Performance`/`Culling` snapshotting, `DoorHighlight` tick-cached locks, and `BrWaypoints2` async JSON preload (`180s`, RTX 4070 Laptop):

| Metric | `182821` (Pre-Deploy) | `185509` (Post-Deploy) | Finding |
|---|---:|---:|---|
| **Avg frame / FPS** | `0.459 ms` (`~2,179 FPS`) | `0.462 ms` (`~2,165 FPS`) | Flat (Hub/Island weighted) |
| **p50 / p95 / p99 / p99.9** | `0.36 / 0.93 / 1.60 / 2.69 ms` | `0.36 / 1.02 / 1.68 / 2.84 ms` | Slight tail bump |
| **Max spike (`ge16ms`)** | `15.488 ms` (`0`) | **`17.787 ms` (`3`)** | New `17.8 ms` stall + swap VMA |
| **VMA creates / ms** | `900` / `16.44 ms` | **`2,128` / `24.64 ms`** | Item/Rigid churn in busy Hub/Island |
| **`DoorHighlight` render** | `591.13 ms` | **`376.05 ms` (`-36.4%`)** | Still #2 render mod (`drawStyledBox`) |
| **`BrWaypoints2` tick max / total** | `10.13 ms` / `169.7 ms` | **`3.69 ms` / `120.7 ms`** | `-63.6%` tick max, `-24.2%` render |
| **HUD capture GPU (`HUD_RETAINED_CAPTURE`)** | `1.14 us` | **`1.00 us`** | Slightly lower |
| **HUD blit GPU (`GUI_HUD_BLIT`)** | `48.57 us` (`4.14` draws) | **`48.62 us` (`3.90` draws)** | Unchanged — see #2 below |
| **HUD rebuilds (`retainedHud`)** | `12,101` | **`11,751`** (`engFast = 6,847`, `engSlow = 4`!) | **Exposed two critical bugs — see #1** |
| **Render alloc / GC** | `250.3 MB/s` (`3,659 ms`) | **`249.8 MB/s` (`3,694 ms`, `54` GCs)** | Peak `459.4 MB/s` (`ContainerScreen\|Hub`) |

### CPU vs. GPU Breakdown (`185509`)
- **CPU-bound (`0.462 ms` avg):** `worldSubmit = 0.1892 ms (41.0%)`, `presentSubmit = 0.1030 ms (22.3%)`, `extractWorld = 0.0834 ms (18.1%)`, `presentWait = 0.0772 ms (16.7%)`, `presentBlit = 0.0115 ms`, `tick = 0.0115 ms`, `hudCapture = 0.0097 ms`, `pollEvents = 0.0060 ms`.
- **GPU (`175.48 us` = `0.175 ms` = `38.0%` of frame):** `TERRAIN_SOLID = 109.23 us`, `GUI_HUD_BLIT = 48.62 us`, `ENTITIES_AND_FEATURES = 13.05 us`, `GUI_SCREENS = 4.57 us`, `HUD_RETAINED_CAPTURE = 1.00 us`.
- **By area:** `none|DungeonClear = 0.430 ms (2,326 FPS)`, `none|PrivateIsland = 0.367 ms (2,725 FPS)`, `none|DungeonHub = 0.518 ms`, `none|Hub = 0.633 ms (1,580 FPS)`, `ContainerScreen|Hub = 0.812 ms`, `ChatScreen|Hub = 1.022 ms`.

---

## Everything Still Open (Prioritized, Verified Non-Noise)

### P0-1: Critical Bugs Exposed in `EngineerHudCache` (`engFast = 6,847`, `engSlow = 4`)
New `hudLayerRebuilds` instrumentation in `185509` proved:
`hotbar: 2597 | thirdParty: 0 | engStatic: 104 | engSlow: 4 | engFast: 6847 | staticPackets: 2199` (while `topHudRebuilders` only recorded `Clear Countdown: 483, Performance HUD: 360, Culling HUD: 198, Dungeon Map: 92, Secret Counter: 17`):
1. **`40 Hz` `dHash` flip-flop in [EngineerHudCache.kt](file:///C:/Users/jonah/Documents/engineerClient/src/hud/EngineerHudCache.kt) lines `227–252`:**
   - When `tickChanged == true` (`20 Hz`), disabled (`!enabled`) and phase-hidden (`gate == HudPhaseRules.HIDDEN`) widgets in `TIER_STATIC`/`TIER_SLOW` do **not** mix `i xor 0x1111` into `dHash`.
   - `16 ms` later when `!tickChanged`, the early skip (`if (!tickChanged && !editing && prevTier != TIER_FAST)`) runs **before** enabled/gate checks and **does** mix `i xor 0x1111` into `dHash`.
   - `dHash` alternates `A <-> B` twice every tick (`~40 Hz` = **`6,847` rebuilds** in 180s), forcing `LAYERS[LAYER_ENGINEER_HUDS]` to rebuild continuously even when zero widgets changed! Fix: either skip disabled/hidden consistently in both branches or ALWAYS mix `i xor 0x1111` into `dHash` whenever `tier != TIER_FAST` regardless of `enabled`/`gate`.
2. **`TIER_SLOW` permanent latch into `TIER_FAST` (`engSlow = 4` vs `engFast = 6,847`):**
   - `val tickChanged = hudTick != lastFpTick || screen !== lastFpScreen || ...`: opening/closing a screen (`ChatScreen`, `ContainerScreen`) sets `tickChanged = true` with **`delta = hudTick - prevTick = 0 < 8`**, setting `fastDelta = true`!
   - Once `hudTier[i]` hits `TIER_FAST`, `fastDelta || hudTier[i] == TIER_FAST -> TIER_FAST` keeps a `2 Hz` widget (`10` ticks `< 40` tick decay window) **permanently trapped in `TIER_FAST`**, because every `10`-tick update resets `hudLastDecayTick = hudTick`!
   - Fix: compute tier cadence strictly when `hudTick != prevTick` (ignoring `0`-tick screen-change deltas), and allow `TIER_FAST` to demote back to `TIER_SLOW` after `N` (e.g. `2–3`) consecutive slow (`>= 8`-tick) intervals.
3. **Vanilla/Static Packet HUD churn (`hotbar = 2,597`, `staticPackets = 2,199`):**
   - Check why `HOTBAR_BARS` rebuilt `2,597` times (including `frame 15920`: **`extractMs = 8.886 ms`, `hudRebuilt = HOTBAR`**!) and `STATIC_PACKETS` rebuilt `2,199` times (~`12–14/s` each). Inspect `computeHotbarBarsFingerprint` & `computeStaticPacketsFingerprint` in [RetainedHudCache.java](file:///C:/Users/jonah/Documents/engineerClient/src/aeterna/gui/RetainedHudCache.java) for unnecessary invalidations (e.g., Skyblock actionbar/mana/scoreboard text updates firing `20 Hz`, hotbar attack indicator / item identity churn). Also examine why `GUI_HUD_BLIT` stayed `48.62 us` (`3.90` draws avg — composite + crosshair + live map player markers): inspect `shouldPreferDirectTightBlits` / `COMPOSITE_LAYER` vs tight live-map batching and why `GUI_HUD_BLIT` takes `27.7%` of total GPU time.

### P0-2: Remaining Sodium World-Swap Buffer Churn (`4–8` VMA Creates, `11.9–17.4 ms` Spikes)
- `7` of top `10` worst frames in `185509` (`11.89–17.44 ms`, e.g. `frame 147162`, `3387`, `29234`, `41897`, `339563`, `218084`, `352100`) still show `vmaCreates = 8`, `allocKB = ~26.9 MB`, `unaccountedMs = 11.8–16.9 ms`, preceded by `vmaCreates = 4` (`~13.5 MB`) frames (`3386`, `29233`, `41896`, `147161`, `218083`, `339562`, `352099`).
- `topVmaLabels`: `Section time info: 24 (2.21 MB)` and `Sodium terrain uniforms x256 #0/#1/#2: 24 each`, `Arena buffer: 19 (1.15 GB)`.
- **Goal:** Trace what still triggers **`2` Sodium `initRenderer()` teardown/init cycles per world swap** outside [SodiumWorldSwapMixin.java](file:///C:/Users/jonah/Documents/engineerClient/src/aeterna/mixin/SodiumWorldSwapMixin.java)'s `setLevel` window, coalesce both resets, and pool `Section time info` + `Sodium terrain uniforms` buffers across swaps alongside [SodiumStagingPool.java](file:///C:/Users/jonah/Documents/engineerClient/src/aeterna/gpu/SodiumStagingPool.java).

### P0-3: Unpooled `AeternaItem` (`1,139` Creates), `Aeterna RigidMesh` (`573`), & `gpuPool` `29%` Miss Rate
- **`185509` regression under heavier Hub/Island/Dungeon load:** `AeternaItem: 1,139 (11.37 MB)`, `Aeterna RigidMesh: 573 (2.97 MB)`, `Aeterna Cell: 253 (2.55 MB)`; `itemGpu.uploads = 5,023`, `rigidGpu.uploads = 837`, `gpuPool` (`hits = 4,839`, `misses = 1,965`, **`liveBuffers = 894 (9.20 MB)`** vs `115` in `182821`!), with single-second Hub bursts of **`408–427` VMA creates** (`t=4, t=162..166`).
- **Goal:** Replace exact `4 KiB`-bucketed buffer allocations in [GpuRetainedPool.java](file:///C:/Users/jonah/Documents/engineerClient/src/aeterna/gpu/GpuRetainedPool.java) for small meshes ([ItemGpuBatchManager.java](file:///C:/Users/jonah/Documents/engineerClient/src/aeterna/gpu/ItemGpuBatchManager.java), `RigidGpuBatchManager`, `GpuRegionBatchManager`) with a **resident vertex/index slab suballocator** using fence-safe block reuse so item/rigid/cell uploads allocate slices instead of creating thousands of individual Vulkan buffers.

### P1-4: Heavy Client Module Hot Paths (`DoorHighlight`, `ADR`, `Zpew`, `SecretClicked`, `PuzzleSolvers`, Overlays) & `8–11 ms` Tick/Extract Spikes
- **`topModules` in `185509`:**
  - `ADR`: `tickTotalMs = 507.99` (`tickMaxMs = 3.136 ms`), `renderTotalMs = 118.09` (`renderMaxMs = 3.085 ms`) — reuse buffers & skip unchanged diffs in [RunRecorder.kt](file:///C:/Users/jonah/Documents/engineerClient/src/adr/RunRecorder.kt).
  - `DoorHighlight`: `376.05 ms` render (`1.489 ms` max) — even with lock state cached, it submits `15–25` `drawStyledBox` calls per frame at `2,200 FPS`. Cache box outlines / skip redundant vertex generation per unchanged door state!
  - **`Zpew` (`renderMaxMs = 6.756 ms`, `54.7 ms` tick / `51.7 ms` render) & `SecretClicked` (`renderMaxMs = 4.335 ms`, `107.4 ms` render) & `BloodCamp` (`127.0 ms` render, `1.143 ms` max) & `Mimic` (`2.987 ms` tick max):** newly exposed multi-ms render-extract spikes (`RenderExtractEvent`!), plus `PuzzleSolvers` (`214.7 ms`), `BlockOverlay` (`204.7 ms`), `BrWaypoints2` (`120.7 ms` tick — gate `worldDoors()` in [BrWaypoints2.kt](file:///C:/Users/jonah/Documents/engineerClient/src/waypoints/BrWaypoints2.kt#L456-L484) to dirty room/door updates; `183.9 ms` render), `Etherwarp` (`124.8 ms`), `DungeonWaypoints` (`114.9 ms`), `SalvageOverlay` (`112.4 ms`), `Highlight` (`99.0 ms`).
- **Residual non-`Module` tick/extract/submit spikes in `worstFrames`:**
  - `tickMs = 7.87–10.44 ms` (`frame 11761`: `10.44 ms` in `none|71|Hub`; `frame 5118`: `8.57 ms`; `frame 46432`: `8.22 ms`; `frame 44441`: `7.87 ms`).
  - `frame 144400`: `17.787 ms` (`ChatScreen|8|DungeonClear`, `unaccountedMs = 16.448 ms`, `vmaCreates = 0`, `gc = 0`).
  - `vkWaitSemaphores` / `vkQueueSubmit` spikes (`frame 5393`: `submitMs = 8.205 ms`; `frame 354934`: `waitMs = 7.245 ms, submitMs = 7.277 ms`).
  - **Also inspect `src/aeterna` & `src/adm` for why `nameTag.misses` jumped to `1,323,616` in `185509`** (when `182821` had `40,355` — inspect `NameTagReplay.java` TTL/key eviction or scrolling/bobbing nametags in Hub/Island!).

### P1-5: Hub Allocation Pressure (`350–459 MB/s` -> `1,580 FPS` vs `2,326 FPS` in Dungeon Clear)
- `ContainerScreen|44|Hub` (`450.6–459.4 MB/s`, `313–326k` draws/s) and `none|71|Hub` (`415.6–442.0 MB/s`) drive `54` ZGC cycles (`3,694 ms` total GC time in `180s`).
- Profile Hub (`none|Hub` and `ContainerScreen|Hub`) with `/sparkc profiler --timeout 60` (run **separately** from `/aeterna prof`) to isolate exact allocation stacks behind `stateCache.rebuilt = 579,760`, `submitReplay.misses = 67,594`, `vertexReplay.misses = 50,508`, `nameTag.misses = 1,323,616`, and open-container GUI rendering.

---

## Build, Test, Profile & Deploy Commands (Windows PowerShell)

- **Inspect newest `/aeterna prof` `.summary.json`:**
  ```powershell
  $latest = Get-ChildItem "C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\aeterna-prof-*.summary.json" | Sort-Object LastWriteTime -Descending | Select-Object -First 1
  python -c "import json, sys; d=json.load(open(sys.argv[1])); print('FILE:', sys.argv[1]); print('FRAMES:', d['frameTimesMs']); print('CPU:', d['cpuPhasesAvgMs']); print('SYNC:', d['gpuMemoryAndSync']); print('GC:', d['gcAndAlloc']); print('HUD:', d['caches']['retainedHud']); print('HUD_REBUILDERS:', d.get('topHudRebuilders', [])); print('TOP_MODS:', d.get('topModules', [])); print('VMA:', d.get('topVmaLabels', [])); print('PASSES:', {k: (round(v['gpuAvgUs'],2), round(v['drawsAvg'],2)) for k,v in d['gpuPasses'].items() if v.get('gpuAvgUs',0)>0.1 or v.get('drawsAvg',0)>0}); print('BY_CTX:', {k: (v['frames'], v['avgMs'], v['gpuAvgMs']) for k,v in d['byContext'].items()}); print('WORST 10:'); [print(' ', w) for w in d['worstFrames'][:10]]" $latest.FullName
  ```
- **Test + Build (`gradle-9.9.3`, no `gradlew` in repo root):**
  ```powershell
  & "C:\Users\jonah\.gradle\wrapper\dists\gradle-9.9.3-bin\190gi9k6l4f1fob4sut7oct5\gradle.bat" "-Dkotlin.daemon.jvmargs=-Xmx4g" "-Dorg.gradle.jvmargs=-Xmx4g" test --tests "RetainedArchitectureTest" --tests "HudHashTest" --tests "DoorLockTest" --tests "AeternaProfilerTest" --tests "WaveCRegressionTest" build --console=plain
  ```
- **Deploy built jar:**
  ```powershell
  Copy-Item "C:\Users\jonah\Documents\engineerClient\build\libs\engineerclient-dev-nodev.jar" "C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\mods\engineerclient-dev-nodev.jar" -Force
  ```
- **Hard Invariants:**
  - Every EngineerClient HUD registers via `Module.HUD(...)` with zero-alloc `stateHash` returning `0L` when idle; `HudRetainedCacheMixin` priority strictly `> 1000` (`1100`).
  - Keep Polydium `occlusionCulling: false`; never alter outbound packets, menu click timing, movement, or rotation.
