# Aeterna profiling analysis scripts

These scripts read the dumps that `/aeterna prof` writes into the instance's `.minecraft` folder, without loading
them whole. Each one answers a single question and prints a small table. All of them take `--help`.

## Files

| Script | Answers |
|---|---|
| `jfr2tsv.py` | Turns `aeterna-prof-<id>.jfr` into a cached `cpu-<id>.tsv` (one line per second and stack). Cross-checks the sample total against `jfr-summary.json`. |
| `jbuckets.py` | Where did per-frame render-thread Java time go between build A and build B? By subsystem bucket, per context. |
| `jdiff.py` | Which methods got more or less expensive per frame in a context between A and B? |
| `jdrill.py` | Method X got slower: which callee, leaf or mod frame under X moved? |
| `jpat.py` | How much does a feature (regex over frames) cost per frame in each context, and in which methods? |
| `spikes.py` | What ran inside each slow frame (frame watch stacks, time-weighted), and who is responsible across the session? |
| `ab_report.py` | Which settings measurably change frame time (or any metric), per context and pooled? It also re-fits the in-game A/B regression independently. |
| `head.py` | Which sessions exist, and what did each one look like overall? |
| `ctx.py` | How did each context (`screen\|area`) behave per dump: frames, fps, frame and GPU times? |
| `cmp1.py` | Did a GPU pass or a CPU frame phase change between sessions? |
| `winctx.py` | Per context, from the per-second windows: fps, draws, alloc, GPU ms and CPU phases per frame. |
| `winsample.py` | What does one real window line look like in this build? |
| `winschema.py` | Which fields do the window lines carry in this build, and in what shape? |
| `schema.py` | Which sections does a summary (or any JSON) have, and how big is each? |
| `jfrschema.py` | What does ProfJfr's off-thread JFR summary contain in this build? |
| `pkgs.py` | Which mods and packages appear on render-thread stacks, and whose Mixin handlers show up? |
| `secs.py` | Does a TSV span the session, and do its seconds line up with the windows (`t-1`)? |
| `proflib.py` | Shared code: paths, dump ids, TSV cache, window loading, context groups, frame-name shortening, calibration. |
| `jfrtool/JfrAgg.java` | JFR to TSV aggregator, run as a single-file Java program by `jfr2tsv.py`. |

## Requirements

- Python 3.12 or newer, standard library only (`math.sumprod` needs 3.12).
- Run with `-I` (isolated mode). Each script puts its own folder on `sys.path`, so it works from any working directory.
  On the dev machine the interpreter is `C:/Users/jonah/AppData/Local/Python/pythoncore-3.14-64/python.exe`.
- A JDK at least as new as the one that wrote the `.jfr`. Only `jfr2tsv` needs it, and the other scripts call it
  through `jfr2tsv`'s code when a TSV is missing. The lookup order is `--java`, then `AETERNA_PROF_JAVA`, then
  `C:/Program Files/Java/jdk-27.0.1.1/bin/java.exe` if present, then `java` on `PATH`. `JAVA_HOME` is ignored on
  purpose: on the dev machine it points at JDK 25, which cannot read JDK 27 recordings.

## Where the scripts look

| What | Flag | Environment variable | Default |
|---|---|---|---|
| Dump folder (instance `.minecraft`) | `--dir` | `AETERNA_PROF_DIR` | `%APPDATA%/PrismLauncher/instances/Skyblock Performance 26.3 TEST/minecraft` |
| TSV and calibration cache | `--tsv-dir` | `AETERNA_PROF_TSV` | `tools/prof/.cache/` (git-ignored) |
| Java for `JfrAgg` | `--java` | `AETERNA_PROF_JAVA` | see Requirements |

- Dumps are named by id `MMDD-HHMMSS`, for example `1209-231850`.
- Where a script takes a baseline, `a,b` pools several dumps into one baseline.
- `jfr2tsv.py` also accepts `all` and `latest`.
- The older helpers still accept the dump folder as a leading positional argument; it is treated as `--dir`.
- Diagnostics go to stderr as tagged lines (`[PROF][TSV]`, `[PROF][COVERAGE]`, `[PROF][CALIB]`), so stdout stays a
  clean table.

## Triage workflow

### Capture a session

- `/aeterna prof start 120` records one timed session.
- `/aeterna prof auto [seconds] [seed]` records a randomized A/B session.

Both write the following files:

- `aeterna-prof-<id>.summary.json`
- `aeterna-prof-<id>.windows.jsonl` (one line per second)
- `aeterna-prof-<id>.jfr` and `aeterna-prof-<id>.jfr-summary.json`

`prof auto` also writes `aeterna-prof-<id>.ab.json` and `aeterna-prof-<id>.ab-blocks.jsonl`.

Run `prof start` on its own for true frame times. A Spark profile in the same session distorts them.

### Check what the sessions look like

```sh
python -I tools/prof/head.py
python -I tools/prof/ctx.py 1208-172616 1209-231850
python -I tools/prof/winctx.py 1208-172616 1209-231850
```

### Convert the JFR

```sh
python -I tools/prof/jfr2tsv.py 1208-172616,1208-174745 1209-231850
```

This builds `cpu-<id>.tsv` in the cache. It rebuilds the TSV when the `.jfr` is newer, or when you pass `--force`. The
result is one of these:

- `OK`: the TSV total matches `renderThread.cpuSamples` in `jfr-summary.json`.
- `DIFF`: the TSV is short by the samples that had no stack.
- `MISMATCH`: exit code 1.

The analysis scripts below build missing TSVs themselves, so this step is optional.

### Find the subsystem that moved

```sh
python -I tools/prof/jbuckets.py 1208-172616,1208-174745 1209-231850 DC,HUB,DH
python -I tools/prof/jbuckets.py 1208-172616,1208-174745 1209-231850 DC,HUB,DH --deepest
```

By default the outermost matching frame decides a sample's bucket: `hud` swallows `hudKeys`. With `--deepest`, the
innermost matching frame decides, which separates nested buckets. Example: in DC, 1209-231850's HUD regression
(+16.9 µs/frame under `hud`) is almost all `hudKeys` (`computeFingerprint` / `computeVanillaKeys`): 0.72 to
16.44 µs/frame under `--deepest`.

### Find the methods that moved

```sh
python -I tools/prof/jdiff.py 1208-172616,1208-174745 1209-231850 DC,HUB inc 40
python -I tools/prof/jdiff.py 1208-172616,1208-174745 1209-231850 DC inner 25
```

The metric argument chooses how samples are attributed:

- `inc`: the method appears anywhere on the stack.
- `outer` / `inner`: the outermost or innermost mod frame.
- `self`: the leaf frame only.

### Drill into one method

```sh
python -I tools/prof/jdrill.py 1208-172616,1208-174745 1209-231850 DC computeFingerprint child 20
```

The pattern is a regex over short frame names (`Class.method`). The mode chooses what is broken out below the
matched root:

- `child`: direct callees, plus `<self>`.
- `child2`: two levels of callees.
- `inc`: every frame below the root.
- `inner`: the innermost mod frame.
- `self`: the leaf.

### Price a feature across contexts

```sh
python -I tools/prof/jpat.py 1208-172616,1209-231850 "RetainedHudCache|computeFingerprint"
```

### Rank the settings from a prof auto run

```sh
python -I tools/prof/ab_report.py                    # newest .ab.json, frameUs, every scope
python -I tools/prof/ab_report.py 1210-153012 --metric frameUs,p99Us --ctx pooled,DC --top 15
python -I tools/prof/ab_report.py --list-metrics
python -I tools/prof/ab_report.py --selftest
```

For each scope, the report contains:

- A table of factors ranked by `|t|`: effect (ON minus OFF, in the metric's unit) ± SE, the in-game `t`, the refit
  `t`, and the difference.
- `***` marks `|t| >= --flag-t` (default 3). `*?*` means the refit disagrees about the flag.
- Context and covariate coefficients, and dropped columns.
- A cross-check line with the verdict `OK`, `WARN` or `MISMATCH`.

The closing summary lists every flagged factor, and how many flags a run where nothing mattered would produce by
chance.

## Units and calibration

### Calibrated (default)

JFR does not take one render-thread sample per configured period. Measured against the profiler's own wall-clock
timers, the dumps so far give about 0.45 to 0.49 samples per millisecond of Java time: 1 sample is about 2.0 to
2.2 ms, not 1 ms.

`proflib.calibrate(id)` measures the factor `k` (samples per ms) per dump. It counts samples under regions that are
wall-timed in `summary.json`:

| Region (stack marker) | Summary timers |
|---|---|
| `Minecraft.tick` | `cpuPhasesAvgMs.tick` × frames |
| `GameRenderer.extract` | `extractWorld + extractGui + hudCapture` |

`k` is the total of those samples divided by the total of those wall times. `GameRenderer.renderLevel` against
`worldSubmit` is printed for information only. That timer also covers GPU submit waits, so its ratio is lower, about
0.31 to 0.39.

Every calibrated script prints one line per dump: each region's ratio, the spread between regions, and the
resulting ms per sample. Per-frame numbers are then `samples / k / frames`, in µs. The result is cached in
`<tsv-dir>/calib-<id>.json`, keyed by the TSV and summary modification times.

A large spread means the two regions disagree, so treat that dump's absolute numbers as uncertain. For example,
1208-191259 has a spread of 15.3% (tick 0.508 vs extract 0.439). Comparisons between buckets within one dump are
not affected.

If a dump lacks the timers, it falls back to the nominal `1 / executionPeriodMs` and is labelled `NOMINAL`.

### Raw mode

`--raw` (in `jbuckets`, `jdiff`, `jdrill` and `jpat`) restores the original convention: 1 sample = the configured
period (1 ms). Raw output is byte-identical to the original scratch scripts. Sanity check:

```sh
python -I tools/prof/jbuckets.py 1208-172616,1208-174745 1209-231850 DC,HUB,DH --raw
#   DC  TOTAL 105.00 -> 163.27 (+58.27)
#   HUB TOTAL 250.06 -> 414.33 (+164.27)
#   DH  TOTAL 144.11 -> 158.52 (+14.40)
```

The same command calibrated gives DC 227.98 to 333.50, HUB 547.22 to 846.32, and DH 309.61 to 323.79 µs/frame.

## Script reference

### JFR conversion

`jfr2tsv.py ids [--mode cpu|alloc|native] [--thread NAME|*] [--force]`

- Writes `<mode>-<id>.tsv` for the render thread (so `cpu-<id>.tsv` by default), `<mode>-<id>@<thread_slug>.tsv` for
  another thread, and `<mode>-<id>@ALL.tsv` for `--thread "*"`.
- Each line is `weight<TAB>secondSinceStart<TAB>root;...;leaf`.
- `alloc` weight is bytes. The check compares it against `sampledAllocMB` (±0.05 MB print rounding).

`jfrtool/JfrAgg.java <file.jfr> <out.tsv> <cpu|alloc|native> [thread]` is the converter that `jfr2tsv.py` runs.

### CPU attribution

- `jbuckets.py base new groups [--deepest] [--raw]`: bucket table per group. The buckets are regex lists at the top
  of the script. Every sample lands in exactly one bucket, and `other` is the remainder.
- `jdiff.py base new groups {inc,outer,inner,self} [topn] [--raw]`: the largest increases, then the largest
  decreases.
- `jdrill.py base new group pattern {inc,child,child2,inner,self} [topn] [--raw]`: a breakdown below the matched
  root.
- `jpat.py runs regex [--raw]`: per context, the per-frame cost of samples whose stack matches, with the top methods.
- `pkgs.py tsv|id`: package and mod census of a TSV.
- `secs.py tsv|id ...`: second range of each TSV and its alignment to the windows.

Context groups come from the window line's `ctx` (`screen|players|area`) through `proflib.group_of`.

With no screen open (`none`), the area decides the group:

| Area | Group |
|---|---|
| `DungeonClear` | `DC` |
| `Hub` | `HUB` |
| `DungeonHub` | `DH` |
| `PrivateIsland` | `PI` |
| anything else, including dungeon boss rooms | `OTHER` |

With a screen open, the screen decides the group:

| Screen | Group |
|---|---|
| `AdmClickGui` | `CLICK` |
| `ContainerScreen`, `ChatScreen`, `InventoryScreen` | `SCREEN` |
| `LevelLoadingScreen` | `LOAD` |
| any other screen | `OTHER` |

`ALL` is every sample. TSV seconds that no window covers are counted as `OTHER` and `ALL`, and reported on stderr as
`[PROF][COVERAGE]`. That has been about 0.5% so far.

### A/B report

`ab_report.py [id|path] [--metric m1,m2|all] [--ctx pooled,DC,...] [--top N] [--flag-t T] [--no-refit]
[--pivot-rule own|maxdiag] [--sig-digits 6] [--xcheck-tol 0.001] [--list-metrics] [--selftest] [--seed S]`

The model mirrors `AbAnalysis` and `AbRegression`. Each metric is fitted as:

```text
metric ~ intercept + factor indicators + context dummies (pooled only) + covariates
```

- **Reference context:** the pooled reference is the most frequent usable context. Ties go to the earlier context in
  `design.contexts`.
- **Fitting method:** weighted least squares, with weight = block field `w` (counted post-settle ms). `frames` is an
  outcome and is never used as the weight.
- **Usable blocks:** focused, and not `LOAD`. A missing covariate enters as 0, as it does in-game. A fit uses the
  rows with `w > 0` and a finite metric.
- **Per-context fits:** run only when a context has `n > 1 + factors + covariates` usable blocks.
- **Dropped columns:** a column whose Cholesky pivot is not greater than `k * ulp(1) * a_jj` is dropped. This is
  what `AbRegression.java` does. `--pivot-rule maxdiag` uses the max diagonal instead.

The refit takes an independent numerical route: weighted-mean centering and unit-diagonal scaling before Cholesky.
It is compared against every in-game number, with the allowed difference made of:

- the in-game number's own print rounding (half a unit in the 6th digit, `%.6g`);
- the first-order worst case of the blocks file's own `%.6g` rounding of `y`, covariates and `w`, propagated
  exactly through the fit for that estimate (the game fitted full-precision values);
- `--xcheck-tol` × SE, for floating-point differences between the two solvers.

The rounding part is a bound, not a z-score, so legitimate differences never exceed it. In the selftests they use at
most about 12% of it. The cross-check line also prints:

- the sigma convention that matched (in-game sigma is the residual SD of a row of average weight);
- the intercept convention that matched (which reference context, raw or centered covariates).

`--selftest` checks the following:

- Student-t tails.
- A closed-form one-factor fit.
- Exact recovery with zero-variance, duplicated and context-constant columns.
- SE calibration over noisy replicates.
- An end-to-end run: a Python port of `AbRegression.fit` / `AbAnalysis.resultsJson` writes the files (with a corrupt
  line, a bad bitstring, unfocused blocks and one injected +0.25 effect error). The report must flag exactly that one
  table.

It exits non-zero on any failure.

### Window and summary helpers

| Script | Usage |
|---|---|
| `head.py` | `[ids]` (default: every summary in the folder) |
| `ctx.py` | `ids` |
| `cmp1.py` | `ids` (the last dump defines the rows) |
| `winctx.py` | `ids [--ctx "screen\|area,..."] [--phases a,b,...]` |
| `winsample.py` | `ids [--ctx-suffix DungeonClear] [--min-frames 1000]` |
| `winschema.py` | `ids` |
| `schema.py` | `ids or JSON paths` |
| `jfrschema.py` | `ids` |

## Known caveats

These were found while moving the scripts here. All of them are kept as they were, so `--raw` output stays
comparable.

- **Lambda names are lost.** `proflib.short` collapses lambda and hidden classes (`X$$Lambda.0x...`) to
  `0x?.<method>`, so different lambdas merge. For example, the `0x?.hash` callee under `computeFingerprint` cannot be
  attributed to a HUD.
- **`jdiff` `inc` double counts.** It counts a short name once per stack occurrence, not once per sample, so
  recursive or merged names (such as `0x?.call`) can exceed the total.
- **`jdrill` `inner` mislabels mod frames.** It treats a class simple name as a mod frame if any mod-package frame
  has that simple name, so collapsed vanilla lambdas count as mod.
- **`winctx` folds in a sentinel.** `gpuAvgMs = -1` (no GPU timing) is averaged into the GPU ms/frame column.
- **Context groups differ.** `group_of` (scripts) and `AbHarness.ctxGroup` (game) are separate mappings. Boss rooms,
  for example, are `OTHER` here but `BOSS` in A/B blocks. The robust fix is for window lines to carry the game's own
  group.
- **Window alignment drifts.** Windows map to TSV second `t - 1` with drift (`windowStartNs = now`), and the profiler
  keeps at most 360 windows, so long sessions lose alignment past that.
- **Deep stacks are truncated.** JFR stack depth is 64. Deeper stacks start with a `[TRUNC]` frame and are attributed
  only from what remains.
- **`native` mode is always empty.** `JfrAgg` `native` produces nothing on these recordings.
- **The tick timer is rounded.** `cpuPhasesAvgMs` is printed with `%.4f`, so the tick wall total carries up to about
  0.4% rounding. The calibration spread already covers this.
- **The `present` bucket regex is loose.** It also matches `getIfPresent` (1 sample so far).
