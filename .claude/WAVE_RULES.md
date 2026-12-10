# Shared rules for perf-wave implementer agents (read fully before starting)

Repo: C:\Users\jonah\Documents\engineerClient — Minecraft 26.3 Fabric client mod (Kotlin + Java). EngineerClient features under src/**, embedded "Aeterna" render engine under src/aeterna, mixins in src/mixin + src/aeterna/mixin (configs in src/resources/*.mixins.json). Sodium 0.9.4 is a compileOnly dependency.

## Step 0: base
You run in your own git worktree. If `git log --oneline -1` is not `e3493aa0` (branch `perf-waves`), run `git reset --hard e3493aa0` first (fresh tree). Never touch `main`. Do not merge into perf-waves; do not push.

## Read first
`AGENTS.md` (HUD contract rules 1-8, retained world overlay rules), `GEMINI.md`, `CLAUDE.md`.

## Owner's standing rules (mandatory)
- Correct end architecture that removes the root cause, never band-aids (no widened caps, retries, loosened tolerances, guards in front of the wrong thing). Cost is never the tiebreaker.
- Instrument massively: counters, timings, rebuild/fallback reasons, structured `[SUBSYSTEM][EVENT] key=val` log lines, runtime tripwires that log loudly when an invariant breaks. Every subsystem gets a debug overlay HUD (registered via `Module.HUD(...)` with a zero-alloc `stateHash` returning 0L when hidden) and a section in `/aeterna prof` summaries (`src/aeterna/prof/AeternaProfiler.java`; follow how `tickWave`/`hudWave`/`hookWave`/`worldOverlays` are wired: a volatile Supplier<String> json + Runnable start hook set by the owning module). Per-second numbers belong in the windows.jsonl lines too when they vary over time.
- Every numeric constant not derived from real data goes into `io.github.aeterna.Tunables` (or `CullTunables` for culling) with its old/guessed value as default, is shown on a debug overlay, and is a config setting (Render Engine > Tuning or the owning module). Derive from real data (vanilla constants, measured values, monitor refresh) wherever possible instead.
- Every behavioural change has an A/B switch (old path when off), and where a cheaper path replaces a recomputation, a "shadow" switch that runs both and counts mismatches.
- Tech debt is high severity. When the new architecture makes code obsolete or conflicts with it, handle it. The owner never reads code and cannot be asked mid-task: make judgment calls and list every one in your final report.
- Mixins: non-destructive (prefer @WrapWithCondition / @ModifyExpressionValue / @ModifyReturnValue / @ModifyArg / @Local, zero-alloc; avoid cancellable @Inject on hot paths since it allocates CallbackInfo, avoid @WrapOperation on hot paths since Operation.call allocates Object[] + boxing; never @Overwrite; avoid @Redirect where another mod may target the same call). Never lower HudRetainedCacheMixin priority to <= 1000. Coexisting mods in the test instance: Sodium 0.9.4, Polydium, OBE, MoreCulling, Lithium, ModernFix, FerriteCore, Particle Core, ImmediatelyFast (sometimes absent), OneConfig/PolyCompose.

## Tests
Headless JUnit tests pin every new mixin target/descriptor against the 26.3 bytecode (and Sodium's where relevant; see `test/aeterna/gui/HudWaveCTest.java`, `test/render/OverlayEngineTest.kt`, `test/render/OverlayShaderTest.kt` for compiling shaders with shaderc + spvc reflection), each key/invalidation rule, each equivalence claim (new path output == old path output), and every new Tunables default.

## Build
Gradle wrapper is absent; use:
`~/.gradle/wrapper/dists/gradle-9.9.3-bin/190gi9k6l4f1fob4sut7oct5/gradle-9.9.3/bin/gradle --no-daemon -Dorg.gradle.jvmargs=-Xmx6g -Pkotlin.compiler.execution.strategy=in-process build test --console=plain`
(`build` alone does not run tests here.) Python: `py -I`. `ConfigMigrationTest.etherwarpsLegitZpewIsItsOwnModule` is a known Windows file-lock flake (passes alone). Write multi-line patch scripts to files rather than bash heredocs with escapes. Ground-truth dungeon data at `C:\Users\jonah\Documents\SkyblockData` is read-only and script-only (never list `runs\`, never open raw captures or runs.json directly; inspect 1-3 samples with a short `py -I` script).

## Finish
Commit on your worktree branch (several commits fine), each message ending with:
`Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`
Final report: branch + commits, build/test counts, per item what changed (or why not), toggles/overlays/prof sections added, every judgment call and tech-debt decision, what you didn't do and why, risks to watch in game. Nothing is tested in game; say so.
