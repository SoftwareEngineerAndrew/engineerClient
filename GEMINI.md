# EngineerClient — Engineering, Observability & Efficiency Guide

Complements the global `GEMINI.md` rules. The owner evaluates in-game and does not read code—every feature must be self-verifying, observable, and built without wasting context tokens.

---

## 0. Server Invisibility

- **Server invisibility (mandatory, overrides everything below):** no performance, FPS, latency, culling or visual-cleanup feature may give Hypixel ANY way to tell it is enabled, under any combination of settings. That means no added, dropped, reordered, merged, delayed or advanced serverbound packet, AND no change (even for one frame) to state vanilla sends automatically: anything a vanilla packet is later built from (crosshair/hit target, rotation, position, held slot, client information options, swing timing, packet-handling and loading-screen timing, tick count). The server must receive byte-for-byte and tick-for-tick what vanilla would send for the same input. The only exception is a red-named toggle (`.red()`, default off, under its parent feature). Full contract: `AGENTS.md` → "Server Invisibility".

---

## 1. Observability-First Debugging & Telemetry

- **Instrument every non-trivial feature:** When adding or refactoring a subsystem, include lightweight, toggleable diagnostics—counters (hit/miss rates, redraw causes, allocation/rebuild counts), timing hooks for frame spikes, and structured state-transition logs (server swaps, unload cleanups, phase changes).
- **Runtime tripwires over silent failure:** Add explicit invariant checks (thread-ownership assertions, post-unload leak checks, unexpected null/state guards) that log structured context loudly the moment an invariant breaks instead of failing silently in-game.
- **Keep logs machine-triageable:** Emit compact, tagged log lines (`[SUBSYSTEM][EVENT] key=val`) or structured JSONL—never unstructured multi-line spam. Never read raw `latest.log`/`debug.log` end-to-end; always filter/summarize via script or grep first.

---

## 2. Bug-Catching & Profiling Loop (No Human Code Review)

- **Profile before optimizing:** Require concrete evidence (`.sparkprofile` via `mod-deep-audit/scripts/analyze_sparkprofile.py`, frame-watch dumps, or measured call-path redundancy) before changing hot paths.
- **Pin every non-trivial fix with a test:** Add a headless JUnit test (or bytecode/mixin invariant test) for every fixed bug and critical architecture rule so future sessions cannot regress it.
- **Self-audit touched paths:** Before finishing any task, verify every modified path for:
  1. **Zero-alloc `stateHash`:** Never allocate `String`, `List`, `Pair`, or boxed primitives inside `stateHash`; hash primitives with `EngineerHudCache.mix`/`mixLong` and return `0L` immediately when idle/hidden.
  2. **Retained HUD vs. live overlay split:** Keep static geometry/text inside `LAYER_ENGINEER_HUDS`; only push per-frame moving elements (like Dungeon Map player markers) to the lightweight live overlay pass.
  3. **Thread boundaries:** Netty packet thread vs. client tick thread vs. render thread—never mutate shared module/HUD state across threads without explicit synchronization or handoff.
  4. **World-unload & server-swap cleanup:** Reset dungeon/area/phase state, timers, and cached HUD hashes on world unload, dimension change, and Hypixel server swaps (`/warp`, `/hub`, dungeon transitions).
  5. **Mixin compatibility:** Prefer non-destructive hooks (`@WrapOperation`, `@ModifyExpressionValue`, targeted `@Inject`) over `@Overwrite` or broad cancellations, and never lower `HudRetainedCacheMixin` priority to `<= 1000`.

---

## 3. Token Efficiency Without Quality Loss

- **Index first, read slices:** Use the Architecture Map below (and any nested subdirectory `GEMINI.md` files) to jump straight to target files. Grep for exact symbols/line numbers first and read only the needed line range—avoid full-file dumps and repo-wide scans.
- **Scope lock with explicit escape hatch:** Keep file reads and edits strictly on the direct call path of the current task. If you spot a hidden bug or optimization in an unrelated subsystem, flag it in 1–2 plain-English bullets at the end—do not read extra files to chase it unless asked.
- **Audit override:** When the user requests a deep audit or triggers `mod-deep-audit`, drop the scope lock and inspect as broadly as needed.
- **Tiered verification:**
  - While iterating: `.\gradlew compileKotlin compileJava --console=plain` and `.\gradlew test --tests "RetainedArchitectureTest" --console=plain`
  - Final check (once after edits are complete): `.\gradlew build --console=plain`
- **Plain-English, compact replies:** Follow the global player-owner communication rule (describe in-game impact, not class/method dumps) and keep summaries tight so multi-turn context stays lean.

---

## 4. Workspace Contracts, Stack & Live Instance Context

- **External Contracts (Load Conditionally):**
  - Before modifying any HUD, rendering, or mixin code, read `AGENTS.md`. Never violate: (1) all EngineerClient HUDs register via `Module.HUD(...)` into `EngineerHudCache` with a zero-alloc `stateHash` returning `0L` when idle, and (2) `HudRetainedCacheMixin` priority stays `> 1000` (currently `1100`).
- **Build & Runtime Stack:**
  - Minecraft `26.3` (Vulkan backend / RenderPearl · LWJGL `3.4.3` · SDL `3.4.14`)
  - Fabric Loader `0.20.1` · Fabric API `0.169.0+26.3` · MixinExtras `0.5.5`
  - Kotlin `2.5.0` (`fabric-language-kotlin 1.14.4`, Coroutines `1.11.0`, Serialization `1.13.0`) · Java `27` (ZGC, 8 GiB heap)
  - Bundled deps: Commodore `1.0.1`, Hypixel Mod API `1.0.2+build.1`, XZ `1.10`, embedded Aeterna engine
- **Live Modpack Co-Existence (Do Not Duplicate or Break):**
  - **OBE (`1.2.17`):** Aeterna intentionally yields skull block retention to OBE.
  - **Polydium (`1.4.27+`):** Aeterna intentionally yields GUI `PreparedTextCache` to Polydium.
  - **BadOptimizations (`3.0.1`):** EngineerClient registers `com.engineerclient.render.FullbrightLightmapHook`.
  - **OneConfig (`1.11.0`) + PolyCompose (`3.1.3`):** Actively mixes into `Gui`, `Hud`, `GuiRenderState`, `LivingEntityRenderer`, `ClientPacketListener`, and `Connection`—keep mixins non-destructive and respect priority ordering.
  - **Other active perf mods:** Sodium `0.9.4-beta.2`, ImmediatelyFast `1.17.1`, MoreCulling `1.9.2`, Lithium `0.26.4`, ModernFix `5.27.21`, FerriteCore `9.0.0`, Particle Core `0.3.3`, Spark `1.10.187`. (Disabled: EntityCulling, AsyncParticles, C2ME.)
- **Known Active Subsystems (Fill exact package paths on first CLI session):**
  - HUD & Retained Cache (`EngineerHudCache`, `RetainedHudCache`, `ModuleManager`)
  - Dungeon/Skyblock modules: Terminal GUIs, Terminal Section, Devices, EE Highlight, Dungeon Map (`dtmap` / `dungeonpack` / `mappred`), Block Instaclear, Explosive Shot, Item Protection, Arrows, Search Bar, Dungeon Queue, Command Aliases
  - Engine/Culling: Render Engine (Aeterna), Chunk Culling, Entity Culling, Particle Culling
  - Mixins & AW: `adm.mixins.json`, `aeterna.mixins.json`, `adm.accesswidener`

---

## 5. External Ground-Truth Datasets (Read-Only, Script-Only)

Located at `C:\Users\jonah\Documents\SkyblockData`:
- **`dungeon-recorder-data-2026-10-16\` (~500 lossless runs):** Full every-packet-logged dungeon captures from a single player at ~35 ms ping. Use as wire-level ground truth for exact Hypixel packet ordering, tick/timing verification, server-swap/unload transitions, and `stateHash` / cache-invalidation behavior.
- **`runs\` & `runs.json` (~58 MB index, ~160,000 runs):** Multi-player dungeon run dataset from many players at lower fidelity (not every packet logged; mixed compression/header formats across dates). Use for broad edge-case mining, multi-player/ping variance, and statistical validation.
- **Strict Access Rules:**
  - **Read-only:** Never modify, move, or delete anything under `SkyblockData`.
  - **Script-only (never raw-read):** Never open `runs.json` or raw capture files directly, and never run directory listings on `runs\`. Always inspect via a short local Python script on 1–3 sample runs (or pre-filtered summary output) to keep context usage minimal.


---

## 6. How to Read `/aeterna prof` Dumps (Fast Triage Workflow)

In-game profiling dumps are saved to the active instance's `.minecraft` folder (for the test instance: `C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\`) as pairs:
- `aeterna-prof-MMDD-HHMMSS.summary.json` (overall stats, GPU/CPU passes, caches, contexts, top 25 worst frames)
- `aeterna-prof-MMDD-HHMMSS.windows.jsonl` (1-second time-series windows)

**Never raw-read the full JSON/JSONL.** Always inspect the latest dump with a 1-line Python filter:
```powershell
$latest = Get-ChildItem "C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\aeterna-prof-*.summary.json" | Sort-Object LastWriteTime -Descending | Select-Object -First 1
python -c "import json, sys; d=json.load(open(sys.argv[1])); print('FRAMES:', d['frameTimesMs']); print('CPU:', d['cpuPhasesAvgMs']); print('SYNC:', d['gpuMemoryAndSync']); print('GC:', d['gcAndAlloc']); print('HUD_REBUILDERS:', d.get('topHudRebuilders', [])); print('PASSES:', {k: (round(v['gpuAvgUs'],1), round(v['cpuSubmitAvgUs'],1), round(v['drawsAvg'],1)) for k,v in d['gpuPasses'].items() if v.get('gpuAvgUs',0)>0.5 or v.get('drawsAvg',0)>0}); print('BY_CTX:', sorted(d['byContext'].items(), key=lambda x: -x[1]['frames'])[:6]); print('WORST 8:'); [print(' ', w) for w in d['worstFrames'][:8]]" $latest.FullName
```

**Fast Triage Checklist:**
1. **CPU vs. GPU bound:** Compare `frameTimesMs.avg` against the sum of `gpuPasses[*].gpuAvgUs / 1000`. If CPU >> GPU, focus on `cpuPhasesAvgMs` (`worldSubmit`, `presentSubmit`, `extractWorld`, `presentWait`).
2. **Worst-frame spike classification (`worstFrames`):**
   - `gc > 0` -> ZGC pause / allocation pressure (`gcAndAlloc.renderThreadAllocMBps`).
   - `draws == 0` + `vmaCreates >= 5` + high `allocKB` + high `unaccountedMs` -> World-swap / Vulkan buffer teardown & recreation.
   - High `hudMs` + `hudRebuilt != "none"` -> Synchronous HUD layer rebuild (check `topHudRebuilders`).
   - High `tickMs` -> Client tick handler hitch (check `ctx` for area/screen).
   - High `submitMs` with `vmaCreates == 0` -> Vulkan driver / Polydium `PresentThread` submit stall.
3. **Baseline vs. Spark:** Run `/aeterna prof start 120` **alone** for true FPS/0.1% lows; run `/sparkc profiler --timeout 100` **separately** only when you need method-level CPU stacks.
