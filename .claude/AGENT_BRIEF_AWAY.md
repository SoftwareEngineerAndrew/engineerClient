# Shared brief for the away-run research agents (read all of it before starting)

You are a **read-only researcher**.
- Do not edit, create, move or delete any file in the repo. The one exception is your report file, named in your task.
- Run no builds and no Gradle. Run no git command that changes state; `status`, `log`, `diff`, `show` and `blame` are fine.
- The main agent edits the working tree on `main` while you work, so files can change under you. Re-read a file before quoting its line numbers in your final report.
- Put scratch scripts and extracted jars in your own temp folder, never in the repo.
- Python: run it with `py -I`.

## Repo

`C:\Users\jonah\Documents\engineerClient`: a Minecraft 26.3 Fabric client mod in Kotlin and Java.
- EngineerClient features are under `src/**`; the older feature set is under `src/adm/**`.
- The embedded "Aeterna" render engine is under `src/aeterna`.
- Mixins are in `src/mixin`, `src/aeterna/mixin` and `src/adm/mixin`; their configs are `src/resources/*.mixins.json`.
- Tests are under `test/`.

Read `AGENTS.md`, `GEMINI.md` and `CLAUDE.md` (repo root) first. Inspect the working tree of `main` as it is: about 100 modified and uncommitted files, and that **is** the current code.

## Runtime stack (the TEST mods folder wins over `GEMINI.md`)

- Minecraft 26.3 on the **Vulkan** backend.
- Active mods:
  - Sodium 0.9.4 and Sodium Extra 0.9.7;
  - **Polydium 1.4.37**, which owns a present worker thread called PresentThread;
  - Lithium 0.26.5, ModernFix 5.27.21, FerriteCore 9.0.0;
  - MoreCulling 1.9.2, Particle Core 0.3.3, BadOptimizations 3.0.1;
  - OBE 1.2.17, OneConfig 1.11.1 with PolyCompose 3.1.4, and Reese's Sodium Options.
- **Not active:** ImmediatelyFast, AsyncParticles, EntityCulling, C2ME and Iris.
- Mods folder: `C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\mods\`

## Sources

- **Vanilla 26.3**
  - Decompiled, may be partial: `C:\Users\jonah\AppData\Local\Temp\claude\C--Users-jonah-Documents-engineerClient\4d5453a3-bf52-473d-9376-d02791516c67\scratchpad\mcsrc\`
  - The authority is the bytecode, in Mojang names: `javap -c -p -cp C:\Users\jonah\.gradle\caches\fabric-loom\26.3\minecraft-client.jar <class>`. Verify every vanilla claim that matters against it.
- **Sodium 0.9.4**
  - Sources: `C:\Users\jonah\AppData\Local\Temp\claude\C--Users-jonah-Documents-engineerClient\4d5453a3-bf52-473d-9376-d02791516c67\scratchpad\sodsrc\` and `C:\Users\jonah\AppData\Local\Temp\claude\s\534947033468\scratchpad\sodium_x`
  - Jar: in the mods folder.
- **Polydium 1.4.37**
  - Jar: `polydium-1.4.37+26.3.jar` in the mods folder.
  - An older extract from 2026-12-08, possibly an older version: `...\4d5453a3-...\scratchpad\poly\`
  - If you need it, extract the current jar into your own temp folder and javap it.
- **Post-mixin classes from the last game launch,** if present: `...\Skyblock Performance 26.3 TEST\minecraft\.mixin.out\`. They show what every mod actually applied.
- Temp folders can vanish. If a path is missing, extract from the jar.

## Evidence

Never raw-read the big files. Filter them with short `py -I` scripts that print summaries only.

- **The owner's test session on 2026-12-10** covered Hub, F7 runs and Dungeon Hub. There was **no boss fight**. The files are in `...\Skyblock Performance 26.3 TEST\minecraft\`:
  - `aeterna-prof-1210-085521.*` (Hub);
  - `aeterna-prof-1210-085842.*` (dungeon);
  - `aeterna-prof-1210-090154.*` (the A/B run, which adds `.ab.json` and `.ab-blocks.jsonl`).
  - Each run has `.summary.json`, `.windows.jsonl` (1-second windows), `.jfr`, `.jfr-summary.json` (including native samples) and `.threads.json`.
- **Older dumps:** `aeterna-prof-1209-231850.*`, `aeterna-prof-1208-*` and `aeterna-prof-1207-*`.
  - GPU numbers changed meaning on 12-10 (`.claude/OVERNIGHT_LOG.md` item 53). If `gpuRing.submitsPerFrame` is above 1, the older `gpuAvg` / `gpuPasses` were too low by about that factor.
- **Logs:** `logs\latest.log` (this session) and `logs\*.log.gz` (earlier sessions).
- **Helper scripts:** `tools/prof/`. `README.md` explains `proflib.py`, `ab_report.py`, `jdrill.py`, `jbuckets.py`, `jdiff.py`, `head.py` and the rest. Use them.
- **Reading guide:** `GEMINI.md` §6.
- **Already queued for the main agent; don't report these again:**
  - the 4 `/aeterna verify` mismatches (armor_stand and player `lightCoords`; bat `flyAnimationState` and `restAnimationState`);
  - the 6 `[MIXIN][PARTIAL]` handlers in `ChunkBuildManagerMixin`, `ChunkBuildLatchMixin`, `SodiumRendererAccessMixin`, `ChunkJobQueueIdleMixin`, `ChunkCullingOcclusionMixin` and `PersonalBestSimMixin`;
  - `[Overlay][Fallback] reason=classicSort` for 7 world-overlay owners;
  - the `adm chathide` Brigadier ambiguity;
  - the Creeper Beams bow block.

## Already done or already planned

Don't propose these again. You may propose a better architecture for one of them, if you mark it as such.
- `.claude/OVERNIGHT_LOG.md` items 1–60.
- `.claude/AUDIT_ENTITY.md`, `AUDIT_HUD.md`, `AUDIT_TICK.md`, `AUDIT_WORLD.md`, `.claude/PROF_REGRESSION_REPORT.md` and `.claude/plans/*.md`.
- **Planned builds:**
  - Player Size rework (a memo, `AvatarRenderState` fields, and a name-tag offset via `@ModifyExpressionValue`);
  - skull cells hide immediately;
  - Pack Disabler instant text switch;
  - Light updates toggle;
  - Menu Cursor "Instant" mode (deferred OS cursor release);
  - mouse late-latch;
  - mob render-time interpolation toward move-packet targets;
  - a reserved non-blocking block-update build lane, replacing the "Instant Block Updates" promotion stall;
  - Blood Camp and Relics timers moved off Netty and recalibrated;
  - a low-latency mode for Polydium's present worker;
  - deleting the dormant living-entity GPU modes;
  - VertexReplay replaying bitwise-equal poses only;
  - the room-cull verdict computed once per tick per entity;
  - event-maintained never-drawn / kept flags;
  - Terrain Draw's and Chunk Build Engine's `sync()` polling replaced by events;
  - the 8 forced-on flags;
  - the GuiItemCache shared-entry cap derived from data.

## The owner's contract (judge every idea against it)

1. **Packets (perf features only).** No perf feature, in any toggle combination, may add, remove, modify, reorder or retime a packet the client **sends**, or change what gameplay features do with packets.
   - Changes to the order or timing of incoming-packet handling count if they could change what is sent or shown.
   - Gameplay features' deliberate packet behaviour (wrong-click blocking) is out of scope.
2. **Defaults are vanilla to the player.** On default settings, nothing perceivable changes.
   - Visible changes are acceptable only as opt-in toggles.
   - Forbidden as an FPS strategy: lowering update or animation rates, freezing far entities, delaying block updates, and the like.
3. **No added visual latency.** Nothing visible may appear later than vanilla would show it. Count frames precisely: "next tick", when vanilla shows it this frame, **is** a violation.
4. **Less latency is welcome by default** when it is stable and packet-free.
5. **Engineering.**
   - The correct end architecture, never band-aids: no widened caps, retries, loosened tolerances, or guards in front of the wrong thing.
   - Compute ahead of time (offline or at load) and reuse at runtime wherever possible.
   - Zero allocation on hot paths.
   - Every guessed constant becomes a tunable on an overlay.
   - Tech debt is high severity.

## Rules for claims

- Cite every claim: file:line in the repo, or `class#method` plus bytecode offset for vanilla, Sodium or Polydium.
- Verify against the code; earlier audits here have been wrong. Never guess: if you could not verify something, write "unverified" and say what would verify it.
- Quantify with the dumps wherever you can: ms per frame, % of frame, calls/s, MB/s of allocation, ms of latency.

## Output: your one report file

Markdown. Start with a 10-line executive summary, then one entry per idea with:
- `id` (L01…, P01…, T01…) and title;
- evidence: the number(s) from a dump or log, or file:line;
- player-visible effect (latency in ms and frames, FPS, 1% lows, stutter);
- estimated gain, and how you estimated it;
- end architecture: what to build and where, with mixin targets and descriptors verified by javap;
- contract check (packets, defaults, latency), and whether it is on by default or opt-in;
- risks: conflicts with Sodium, Polydium, OBE, MoreCulling, Lithium or OneConfig; threads; world swaps;
- cost (S/M/L).

End with a ranked list, highest player-visible gain per cost first.

Your final message to the main agent: the report path, the counts, and the top 10 with one line each.
