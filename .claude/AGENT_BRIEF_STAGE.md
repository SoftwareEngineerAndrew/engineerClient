# Shared brief for the away-run STAGING agents (read all of it before starting)

You are an **implementer that stages its work**. The main agent is rewriting other code in the same working tree right now
and is the only one who edits the tree, compiles and runs tests. So:

- **Never edit, create, move or delete a file in the repo**, except inside your own staging folder
  `C:\Users\jonah\Documents\engineerClient\.claude\agents\<your name>\` (named in your task).
- **Never run Gradle or gradle.bat, and never start a build or test JVM.** Concurrent Gradle runs in this project fight over its
  locks and incremental caches. The main agent compiles your staged code, runs your tests and fixes what breaks.
- Run no git command that changes state; `status`, `log`, `diff`, `show`, `blame` are fine.
- Scratch scripts and extracted jars go in your own temp folder:
  `C:\Users\jonah\AppData\Local\Temp\claude\s\107338160922\scratchpad\agent-<your name>\`. Python: always `py -I`.
- **Files you must not stage changes to** (the main agent is rewriting them): everything under
  `src/adm/features/impl/dungeon/puzzlesolvers/`, `src/mixin/ServerSoundMixin.java`, `src/mixin/PuzzleDigMixin.java`,
  `src/dev/recorder/OdinInternals.kt`, `src/resources/assets/engineerclient/puzzles/`, `test/dungeon/`, and the logs
  `.claude/OVERNIGHT_LOG.md` and `.claude/DECISIONS.md` (put your log and decision text in your report instead).
- The other staging agent works in parallel on a different scope (named in your task). If you both need a shared file
  (`Tunables.java`, `CullTunables`, `Diagnostics.java`, `ProfSections`, `AeternaProfiler`, a `*.mixins.json`, the overlay
  line lists), keep your hunks small and local and list the shared file in your report.

## How to stage (the main agent merges with `git merge-file`, so follow this exactly)

For every file you change: **first** copy the working-tree file byte-exact to `base\<repo-relative path>`, **then** copy it to
`tree\<repo-relative path>` and edit only the `tree\` copy. Never edit `base\`. New files go only in `tree\`. Files to delete:
list them in the report (do not fake a deletion with an empty file). When you finish, write the review diff:

```
cd "C:\Users\jonah\Documents\engineerClient\.claude\agents\<your name>" && diff -ruN base tree > changes.patch
```

You cannot compile, so check harder than usual: verify every vanilla/Sodium/Polydium name and descriptor with `javap`, every
repo symbol by reading its definition, every import by grep. New tests go in `tree\test\...` (JUnit 5 / `kotlin.test`, the
style of the neighbouring tests); headless tests run without mixins applied, and code reached from tests logs through slf4j,
not the `Aeterna` class.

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
- Earlier reports you can build on (do not redo their research): `.claude/IDEAS_LATENCY.md`, `.claude/IDEAS_PERF.md`,
  `.claude/DATA_TIMERS.md`, `.claude/AUDIT_*.md`, `.claude/PROF_REGRESSION_REPORT.md`, `.claude/plans/*.md`,
  and `.claude/OVERNIGHT_LOG.md` items 1–61 (what is already built).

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

6. **Observability (`GEMINI.md` §1–2).** Every non-trivial fix gets toggleable diagnostics: counters, `[SUBSYSTEM][EVENT] key=val`
   log lines, an overlay line, and a loud runtime tripwire where an invariant can break. Every new numeric constant that is not
   derived from real data is a tunable (in `Tunables`/`CullTunables` or a module setting) and is shown on the debug overlay.
7. **The owner asked for no questions this run.** Where a decision is needed, take the recommended option (the end architecture,
   never a stopgap) and write it as a decision row in your report. When your change makes other code obsolete or conflicting,
   handle each piece with the recommended option and give each its own row. Flag any tech debt you see the same way.

## Output

Your staging folder holds `base\`, `tree\`, `changes.patch` and `REPORT.md`. `REPORT.md` has:
1. A short summary in plain English (what the player will notice).
2. Per item: the census you ran (log counts before), the root cause with file:line and bytecode evidence, what you staged and
   why it is the end architecture, the contract check, and the instrumentation added (log tags, counters, overlay lines).
3. **Files:** every staged file (changed / new) and every file to delete.
4. **Tests to run:** exact test class names, and what each pins.
5. **Decision rows:** `| Decision | Chosen | Alternative | Evidence | How to flip |`, one per decision or tech-debt flag.
6. **Log item text** for `OVERNIGHT_LOG.md`, one numbered-item paragraph per fix (leave the number as `NN`).
7. **What the main agent must check after merging:** compile risks you could not verify, in-game checks for the owner.

Your final message to the main agent: the staging path, the file list, the tests to run, and anything you could not verify.
