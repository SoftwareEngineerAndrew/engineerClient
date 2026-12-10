# Autonomous goal (written 2026-12-10, ~09:25): fix the test session's bugs, run a deep latency audit, build 100 ideas

This file replaces `.claude/GOAL_2H.md`. Everything in that file is included below.

The owner ran a full test session (Hub, F7 and Dungeon Hub; prof runs; one A/B run; two `/aeterna verify` runs). They did **no boss fight**. Their only complaint was the Creeper Beams bow bug. The owner is now away.

## Hard rules for this run

- **Ask nothing, at any point, including at the end.** Don't use AskUserQuestion and don't ask questions in text.
  - `CLAUDE.md` would normally have you ask about tech-debt flags (1/2), conflicts found while rearchitecting, tuning values and owner choices.
  - In this run, take the recommended option for each: the actual end architecture that removes the root cause.
  - Do it, then add one row to `.claude/DECISIONS.md`: the decision, what you chose, the alternative, the evidence, and how to flip it (the setting name, or the file and git hunk). The owner will review that file later.
  - Tuning: derive the value from the data. If the data doesn't settle it, keep the current value, make it a tunable, and log the decision.
- **"Good enough" doesn't apply.** There is no timebox.
  - When the list below is finished, start the next round (§8) and keep going until the owner sends a message.
  - Don't end your turn while work remains.
- **The run must be safe to stop at any moment.** The installed jar is always a fully tested checkpoint, and the log always describes where things stand.
  - After every checkpoint, rewrite the **Current state** block at the top of this run's section in the log.
  - After a context compaction, re-read this file and the end of `.claude/OVERNIGHT_LOG.md` before you continue.
- Follow the global `CLAUDE.md`, this repo's `CLAUDE.md`, `GEMINI.md`, `AGENTS.md` and `.claude/WAVE_RULES.md`, plus the memory notes (fidelity contract, owner never reads code, local build setup).
  - Build the correct end architecture, never a band-aid. Cost is never the tiebreaker.
  - Instrument everything: counters, structured `[SUBSYSTEM][EVENT] key=val` lines, tripwires, a `ProfSections` entry and an overlay line.
  - Every guessed number goes into `Tunables` / `CullTunables`, on the debug overlay, and into config. Derive it from data wherever you can.
  - Every behavioural change gets an A/B switch, with the old path when off. Where a cheaper path replaces a computation, add a shadow mode that runs both and counts mismatches.
  - HUDs go through `Module.HUD(...)` and `EngineerHudCache`, with a zero-alloc `stateHash` that returns `0L` when hidden. `HudRetainedCacheMixin` priority stays above 1000.
  - Mixins are non-destructive and zero-alloc on hot paths (see `WAVE_RULES.md`).
- Fidelity contract (owner's words):
  - FPS-saving features never add, remove or change packets.
  - Defaults look vanilla.
  - Latency cuts are fine by default when stable and packet-neutral.
  - The packet rule covers FPS features only. Wrong-click blocking and similar gameplay features cancel packets by design.
  - Nothing visible may show later than vanilla shows it. "Next tick" when vanilla shows it this frame is a violation.
- Keep everything local and uncommitted on `main`. Log every item in `.claude/OVERNIGHT_LOG.md`, continuing at item **61** under a new heading `## Away run (2026-12-10)`.
- Never raw-read prof dumps, `.jfr` files or `latest.log`. Filter them with short `py -I` scripts kept in this session's scratchpad. The `tools/prof/` scripts read dump keys generically.

## Subagents: at most 3 in the whole run

- Use the Agent tool only, not Workflow. Launch all three in one message during start-up, in the background, so they work while you do §1–§3.
- All three are **read-only researchers**: no repo edits, no builds, no commits. Each may create exactly one file, its report, under `.claude/`. You (the main agent) make every edit, so nothing conflicts on `main`.
- Each brief must stand alone. Paste in:
  - the contract and reporting rules from `.claude/AUDIT_BRIEF.md`, with its branch/commit line replaced by "inspect the working tree of `main` as it is, uncommitted changes included";
  - the source paths below;
  - the dedupe list: `OVERNIGHT_LOG.md` items 1–60, the §4 builds, `.claude/AUDIT_*.md`, `.claude/plans/*.md`, `.claude/PROF_REGRESSION_REPORT.md`;
  - the output format.
- Require file:line for every claim, verified by javap where it matters.
- Output format for each idea: id, title, evidence (a number from a dump or log, or a file:line), player-visible effect, estimated gain (ms per frame, ms of latency, or MB/s of allocation), end architecture (not a stopgap), contract check (packets, visuals, latency), risk and cost.

1. **Agent L: latency audit, at least 25 new ideas.** Report: `.claude/IDEAS_LATENCY.md`.
   - Trace every path from "information reaches the client" to "pixel on screen" in vanilla 26.3, Sodium 0.9.4 and Polydium 1.4.37, with our mixins applied.
   - **Packets:** which handler runs when (Netty, then `runAllTasks` once per frame, versus the client tick). Then list what is held until the next client tick or spread over lerp steps: entity position and rotation, equipment, metadata, block updates and section-rebuild scheduling, block entities, container contents, scoreboard, tab list, boss bar, titles, action bar, chat, particles, sounds versus visuals, item pickup, effects.
   - **Render latency:** where input is sampled versus the camera update, the submit and the present. Frames in flight, swapchain and present mode, Polydium's PresentThread hand-off, GPU queue depth, every fence wait.
   - **Our own engines:** every place a cache, retained HUD or replay shows something a frame late. Each one is a contract violation; mark it CRITICAL.
2. **Agent P: performance ideas, at least 75 new.** Report: `.claude/IDEAS_PERF.md`.
   - Evidence first:
     - the three new dumps (summary, windows, jfr-summary with native samples, threads, A/B files);
     - the 1209 and 1208 dumps, for regressions;
     - top allocation sites and the worst frames.
   - Then read the code. Rank by measured cost removed.
3. **Agent T: data work.** Report: `.claude/DATA_TIMERS.md`.
   - Ping-independent offsets for Blood Camp's `serverMs` and the Relics counters, in server ticks and packet order, never wall-clock arrival. Validate them across many players and pings.
   - From the lossless recordings, measure the real packet cadences Agent L's ideas depend on: move-packet interval per mob type, block-change bursts, and tab/scoreboard update rates.
   - Data: `C:\Users\jonah\Documents\SkyblockData`. It holds about 500 lossless one-player recordings at roughly 35 ms ping, plus about 160,000 multi-player runs. It is read-only and script-only (`GEMINI.md` §5).
   - Deliver formulas and validation tables, not code edits.

When a report lands, read it and triage it in §6. Don't redo an agent's research yourself.

## Paths

- **TEST instance:** `C:\Users\jonah\AppData\Roaming\PrismLauncher\instances\Skyblock Performance 26.3 TEST\minecraft\`
  - Installed jar: `mods\EngineerClient-26.3.jar` (cp11, 07:40).
  - `.mixin.out\` (written 08:49 today): if it holds class files, they show what actually got applied.
- **Rollback jar:** `.claude/backups/overnight-1210-0513/EngineerClient-26.3.jar.before-overnight`
- **Vanilla 26.3**
  - Decompiled tree, may be partial: `C:\Users\jonah\AppData\Local\Temp\claude\C--Users-jonah-Documents-engineerClient\4d5453a3-bf52-473d-9376-d02791516c67\scratchpad\mcsrc\`
  - Bytecode, the authority (`javap -c -p`): `C:\Users\jonah\.gradle\caches\fabric-loom\26.3\minecraft-client.jar`
- **Sodium 0.9.4**
  - Sources: `...\4d5453a3-...\scratchpad\sodsrc\` and `C:\Users\jonah\AppData\Local\Temp\claude\s\534947033468\scratchpad\sodium_x`
  - Jar: in the TEST mods folder.
- **Polydium:** the TEST mods jar is now **1.4.37**. The old extract (`...\4d5453a3-...\scratchpad\poly\`, from 2026-12-08) may be an older version, so re-extract it into this session's scratchpad.
- Temp folders can be cleared. If a path is gone, re-extract from the jars.
- **The mods folder has changed since `GEMINI.md` was written:** Polydium 1.4.37, OneConfig 1.11.1, PolyCompose 3.1.4, Lithium 0.26.5, and ImmediatelyFast is **disabled**. Trust the mods folder.

### Build, test, install

Gradle (Bash tool):
```
timeout 1500 "C:/Users/jonah/.gradle/wrapper/dists/gradle-9.9.3-bin/190gi9k6l4f1fob4sut7oct5/gradle-9.9.3/bin/gradle.bat" "-Dorg.gradle.jvmargs=-Xmx8G" "-Pkotlin.daemon.jvmargs=-Xmx8G" <tasks> --console=plain
```

- After each item, run its targeted tests.
- Every 2–3 items, checkpoint:
  1. Run `test --continue` and tally `build/test-results/test/*.xml`. Fix any failure before going on; never install a red build.
  2. Run `rm -f build/libs/*.jar && EC_VERSION="2026.12.10+39c47ae.away.cpN" ... build`, numbering from **cp12**.
  3. Check the jar with Python `zipfile`.
  4. Install only if no TEST Minecraft is running. Check `Get-CimInstance Win32_Process` for `java`/`javaw` whose command line contains `Skyblock Performance 26.3 TEST` (Gradle daemons are java processes too). If the game is running, leave the jar in `build/libs` and say so in the log.
  5. Copy the jar to `...\minecraft\mods\EngineerClient-26.3.jar`.
  6. Back up the source: `git diff HEAD` patch plus an untracked tar into `.claude/backups/away-1210/cpN/`.
  7. Update the log and the **Current state** block.
- Tests run without mixins applied, so a headless pass proves nothing about injection points (see §2b). Code reached from tests uses slf4j, not the `Aeterna` class.
- `ConfigMigrationTest.etherwarpsLegitZpewIsItsOwnModule` is a known Windows file-lock flake; it passes when run alone.

## 0. Start-up (about 10 minutes)

1. Before touching anything, back up: tracked patch, untracked list and tar, and `HEAD.txt` into `.claude/backups/away-1210-HHMM/`.
2. Launch the three subagents.
3. Items 55–60 are uncommitted and not yet in a jar:
   - the profiler change signal;
   - the multi-draw tripwire rule;
   - Hold Keys Until Server Opens;
   - the dead config keys plus the **Instant Block Updates** toggle;
   - the graph-dirty owner;
   - the `ProfSections` registry.
4. Run the full suite, then build and install **cp12**.
5. Create `.claude/DECISIONS.md` (a table) and the log heading with its **Current state** block.

## 1. P0: "couldn't shoot my bow in Creeper Beams"

The owner could shoot outside the room, so suspect Puzzle Solvers' beams wrong-click blocking.

- `src/adm/features/impl/dungeon/puzzlesolvers/BeamsSolver.kt`, around lines 140–195, blocks a shot when `wrong(ownArrows() + landings(shot, new = true))` says the predicted landing hits a wrong lantern.
- Also check:
  - the one-line change to `PuzzleSolvers.kt` (`git diff HEAD -- src/adm/features/impl/dungeon/puzzlesolvers/`);
  - `EarlyClickMixin` (`startUseItem` HEAD, cancellable).
- The session's `latest.log` has only `[STDOUT]` solver lines (`Creeper Beams - WEST || clay: BlockPos{x=-170, y=100, z=-104}`). Nothing logs the blocking decision, so add `[PUZZLE][BEAMS][BLOCK]` lines first (shot origin, predicted landing, lantern state, reason), then find the cause.
- Find the real cause: why every shot counts as wrong, or why the use is cancelled. Fix the architecture so only shots predicted to hit a wrong lantern are blocked, never all shots.
- Pin the fix with a headless test that replays the room's geometry.

## 2. P0: bugs in the test session's log

A pre-scan ran at 09:20. Re-run your own census on `latest.log` (and the `.gz` logs from 1209/1208) before you fix anything.

a. **`/aeterna verify` found 4 mismatches.** Each is a reused entity state that differs from a fresh one:
   - `armor_stand: lightCoords` and `player: lightCoords`: light isn't refreshed on the reuse path;
   - `bat: flyAnimationState` and `bat: restAnimationState`.
   - Find each root cause in the reuse/refresh path (`RenderStateCache`, the live and pose-only refresh, `StateVerifier`).
   - If the refreshed field set is a hand-written list, derive it instead (from the extract method's writes, checked by a bytecode test), so a new field can never be missed again.
   - Pin each fix with a test.
b. **`[MIXIN][PARTIAL]`: 6 mixins applied with handlers that found no injection point, so those features are silently off:**
   - `ChunkBuildManagerMixin` → Sodium `RenderSectionManager`: `ec$awaitImmediate`, `ec$captureSync`, `ec$passConsumed`, `ec$graphPass`. These cover Instant Block Updates' wait and the graph pass. Item 59's new handler is in this mixin too, so check it before relying on cp12.
   - `ChunkBuildLatchMixin` → `LevelExtractor`: `ec$latch`
   - `SodiumRendererAccessMixin` → `SodiumWorldRenderer`: `ec$latchBeforeTerrain`
   - `ChunkJobQueueIdleMixin` → `ChunkJobQueue`: `ec$routeIdle`
   - `ChunkCullingOcclusionMixin` → `OcclusionCuller`: `ec$visitUnlessHiddenRoom`
   - `PersonalBestSimMixin` → `PersonalBest`: `ec$noNewPb`

   For each, work out whether it is an intended optional alternative (`require = 0` for another Sodium/Polydium variant) or a broken target. Polydium 1.4.37 may rewrite these Sodium methods; check with javap against the TEST jars and `.mixin.out`. Fix the target, or rearchitect if Polydium replaced the method.

   Then build the tripwire: a handler that must apply but didn't is logged as ERROR and shown on the overlay and in the prof, and a test pins every descriptor.
c. **`[Overlay][Fallback] reason=classicSort`: 2,568 WARN lines.** These world overlays fall off the GPU batch path every time:
   - MIMIC / chests
   - MAP_INFO / portal
   - DOOR_HIGHLIGHT / doors
   - BLOCK_OVERLAY / target
   - BR_WAYPOINTS / shapes
   - SECRET_BOXES / clicked
   - ETHERWARP / guess

   Find why the batch path can't take classic sort, and make it able to (end architecture), so these overlays stay retained. Then change the log to one line per cause, plus counters.
d. **Command tree:** `Ambiguity between arguments [adm, chathide, list|remove] and [adm, chathide, regex]` (98 lines each). Fix the Brigadier tree.
e. **Not ours.** Mention these in the summary and take no action:
   - "Can't ping" server-list errors;
   - Hypixel pack "Missing texture references";
   - refmap warnings;
   - "Error loading class" probes for mods that aren't installed.

## 3. Analyse the test session (data first)

- The dumps are in the TEST `.minecraft` folder:
  - `aeterna-prof-1210-085521.*` (Hub);
  - `aeterna-prof-1210-085842.*` (dungeon);
  - `aeterna-prof-1210-090154.*` (the A/B run, with `.ab.json` and `.ab-blocks.jsonl`).
- Compare them against `aeterna-prof-1209-231850.*` and the 1208 dumps. GPU numbers changed meaning (item 53): see `gpuRing.submitsPerFrame`.
- Fields to read:
  - `netLatency`;
  - `gpuRing`;
  - the `chunkBuild` promotion counters;
  - `caches.guiItem` (heads, `sharedEvictionsTotal`, `sharedSize`);
  - `packDisabler.starredFallbacks`;
  - `guiWave.cursorRelease`;
  - `terrainDraw.tripwire*`;
  - `replayGate.hologram*`;
  - the `blockEntityFilter.cellBudget` counters;
  - the JFR summary, including native samples;
  - every worst frame, classified by the `GEMINI.md` §6 checklist.
- `latest.log` tags to check:
  - `[AETERNA][SYNC][THREAD]` (must be absent; the pre-scan found none);
  - `[AETERNA][ITEM_MODELS_APPLIED]` (`listeners=2 failures=0`; the pre-scan found that);
  - `[AB][...]` (86 factors, 71 skipped);
  - `[TerrainDraw][Tripwire]`;
  - `[CULL][TUNABLES]` (243 lines; find out why it changes that often);
  - `[ChunkBuild][PROMOTION]`, which says `ourRadius=24 (guessed)`; §4 item 8 removes that number.
- **A/B results:**
  - Where a factor's effect is significant and it is visually lossless, make the measured-fastest state the default (the owner's goal: "the most performant settings are the default").
  - Where it is visible or behavioural, keep the vanilla-looking default (fidelity contract).
  - Log every change in `DECISIONS.md`.
- **No boss data.** Tune nothing boss-specific from this session. Boss-specific claims need the older dumps or the recordings.
- Write the regressions and improvements into the log as a short table.

## 4. Decided builds (the owner chose these; build them in this order, interleaved with §6 by gain)

1. **Player Size rework.**
   - Resolve each player's size once: a memo on the player, versioned by setting changes and cosmetic-map refreshes.
   - Store it as primitive fields on `AvatarRenderState` (a mixin interface).
   - `scale()` reads the stored fields and does nothing when every size is 1.
   - Apply the name-tag offset with `@ModifyExpressionValue` on both `nameTagAttachment` GETFIELDs in `EntityRenderer.submitNameDisplay(...I)V`; see `src/aeterna/mixin/EntityRendererNameDisplayMixin.java`.
   - Cache the adjusted Vec3 per state by source identity.
   - Drop `GAME_PROFILE_KEY`.
   - This also fixes a real bug: today `scale()` rewrites the reused state's `nameTagAttachment` every frame, so with Reuse Entity States a scaled player's name tag climbs.
2. **Skull cells hide immediately.**
   - A removed or retextured skull stops drawing in the same frame (per-resident ranges).
   - The 4-builds / 1 MiB-per-frame budgets apply only to the background compaction rebuild.
   - Counters: `staleCellDraws` must become 0.
3. **PD2 instant switch.** Build both Pack Disabler text pipelines on every reload, so its text toggles switch with no resource reload. Log which pipeline each frame uses.
4. **Light updates toggle.**
   - New setting, default **off**, and an A/B factor.
   - When on, light checks run after server block changes even though Sodium Extra's `light_updates` is off. When off, never interfere.
   - Read Sodium Extra's implementation by javap from the TEST mods folder (an old extract is `...\4d5453a3-...\scratchpad\x_sodium-extra-fabric-0.9.7+mc26.3.jar`).
   - Count the skipped and forced `checkBlock` calls.
5. **Menu Cursor, rebuilt to actually work** (owner: "make the feature but actually functional").
   - The OS cursor release costs 1.4 ms on average and 2.4 ms at most per menu open (`guiWave.cursorRelease`).
   - New "Instant" mode: apply vanilla's game-side state at once (`mouseGrabbed=false`, `xpos`/`ypos` = centre, so clicks land exactly where vanilla's would). Defer only the OS call (`InputConstants.releaseMouse`, i.e. SDL relative-mode exit plus warp) to right after that frame's submit.
   - Verify how SDL3 3.4.14 reports motion in relative mode. Moves inside the window must match vanilla, never be dropped silently.
   - Old attempts are in git `6f382df1`: `VirtualGuiCursor` and `MouseHandlerLatencyMixin`. They hid the cursor and moved clicks; don't repeat that.
   - Default off until the owner tests it. The GUI Engine HUD and the prof show before and after.
6. **Mouse late-latch (#13).**
   - Re-read only mouse-motion events right before the camera update, in order and only in-game.
   - Outgoing rotation must equal vanilla's at a higher FPS. Prove it with a counter and a shadow comparison.
7. **Mob render-time interpolation (#1).**
   - Interpolate at render time toward each move packet's target, about 65 ms sooner than vanilla's stepped handler. Client-only; packets untouched.
   - Use Agent T's measured move-packet cadences.
   - Instrument "first frame drawn within ε of the target", with ε a tunable.
   - Retire the Server Rate stopgap only after the data shows parity or better.
8. **Block-update reserved non-blocking lane.**
   - The switch already exists: Render Engine > Input & Feel > **Instant Block Updates** (default on; off = Sodium's own timing).
   - Replace what *on* does: a reserved build lane plus an upload slot, so changed blocks show next frame without the frame stall. The audit measured 597 stalls in 180 s, avg 0.92 ms, max 11.3 ms.
   - This removes the guessed 24-block radius.
   - Do §2b first: the current wait hooks may not even apply.
   - Study Sodium 0.9.4 first: `ChunkBuilder`, `ChunkJobQueue` and the defer modes.
9. **Netty timers** (owner chose "move + recalibrate").
   - Move Blood Camp's `serverMs` and the Relics counters to the client thread (`TickEvent.ServerClient`, packet order).
   - Use Agent T's ping-independent offsets.
10. **Low-latency mode (#10/#11).**
    - The owner asked whether Polydium's present worker could keep its throughput without the extra frame of latency, either through a mixin that fixes its worker or through our own re-implementation.
    - Research Polydium 1.4.37 by javap, measure, then build the best option.
    - If it costs any FPS, it is **default off**, with an on/off description written for non-technical players.

## 5. Open decisions and tech-debt flags: do them now, with the recommended option, and log each in `DECISIONS.md`

- **R1 §3 item 7:** delete the dormant living-entity GPU modes (`EntityResident` `RETAINED_GPU` / `RIGID_INSTANCE_GPU` promotion, `RigidGpuBatchManager`). Keep `GpuRegionBatchManager`, which skulls and items still use.
- **R1 §3 item 10:** VertexReplay replays camera-shifted poses only when they are bitwise equal. Remove the guessed `POSITION_TOLERANCE` (1e-4) from `VertexReplay` and `SubmitReplay`.
- **Perf audit 2b:** compute the room-cull verdict once per tick per entity, keyed on the swept tile span plus the mask epoch.
- **Perf audit 2c:** keep event-maintained per-entity "never drawn" / "kept" flags for invisible stands and the starred keep check.
- **Terrain Draw's `sync()` polls every tick.** Iris isn't installed (the log shows "Error loading class: net/irisshaders/iris/Iris"). Decide "Iris present" once at start-up. With Iris absent, poll nothing; with it present, hook its pipeline change.
- **Chunk Build Engine's `sync()` polls every tick.** Drive dungeon, boss and level state from events.
- **`AeternaProfiler.onDisconnect()` is never called.** Delete it: a session runs across a disconnect by design.
- **8 more flags are forced on at every sync,** and their `aeterna.properties` keys are ignored: `nameTagLayouts`, `vertexReplay`, `nameTagReplay`, `submitReplay`, `hologramFastPath`, `retainSkullBlocks`, `guiTextCache`, `cacheWindowTitle`. Handle each flag on its own:
  - if its off path works, make it a real setting and an A/B factor;
  - if its off path is dead, delete it and its key, as the owner chose for item 58.
- **`GuiItemCache.MAX_SHARED_ENTRIES=512` is guessed.** Derive it from the new dumps' `sharedSize` and eviction counters, and put it in `Tunables` and on the overlay.
- **HudKeys:** a pending head slot stays dynamic until its stack changes. Fix it.
- **Driver audit items 2/3:** worst-frame records are blind to Polydium, and `encoderSubmitExcl` includes the hand-off. Fix the profiler.
- **Driver audit item 7:** a possible `CallbackInfo` allocation in the await hook. Confirm it with JFR allocation samples, then switch to a non-allocating hook.
- **`ProfVulkanEncoderMixin.java:46`:** the "N-2" comment is stale (the wait is on the previous submit). Correct it.
- **Earlier decisions now count as confirmed:**
  - R1 phase 2 is deferred until phase 1 is done.
  - The Gradle 10 fixes stand.
  - PD5 part ii was deferred until the shared-eviction data was in. The new dumps have it, so PD5 part ii is now eligible for the build queue.

## 6. The 100 ideas: triage, then build

- Merge Agent L's and Agent P's reports with your own additions: anything the dumps or the code show that they missed. Target at least 25 latency and 75 performance ideas, all new.
- Give every idea a verdict, **build**, **reject** or **defer**, with its reason and evidence, in one table in `.claude/IDEAS_100.md`.
  - "Worth it" means a measurable gain in a dump, or a proven latency cut, and contract-clean on defaults.
- The build queue holds every "build" verdict plus any §4 item not yet done. Order it by player-visible gain:
  1. latency cuts and contract violations;
  2. frame-time spikes;
  3. average frame time;
  4. allocation.
- Each build gets:
  - a setting and an A/B factor;
  - instrumentation, a `ProfSections` entry and an overlay line;
  - tunables for any guessed number;
  - headless tests (descriptors, equivalence, invalidation);
  - an item in the log.
- When a rearchitecture makes other code obsolete or conflicting, handle each piece with the recommended option and log it in `DECISIONS.md`.

## 7. Self-audit after every few builds

Check every path you touched against the `GEMINI.md` §2 self-audit list:
- zero-alloc `stateHash`;
- the retained/live split;
- thread boundaries;
- world-unload and server-swap cleanup;
- mixin compatibility with Sodium, Polydium, OBE, MoreCulling, Lithium and OneConfig.

## 8. When everything above is done: the next round

- Generate the next round of ideas from the code you touched, the reports' deferred items and the remaining evidence. Triage them and build the worthwhile ones.
- Repeat until the owner sends a message.

## End of run (when the owner returns, or nothing at all is left)

1. Install the final checkpoint.
2. Write a plain-English summary at the top of this run's log section:
   - in-game impact and what to test, using exact setting names;
   - new prof fields and log tags;
   - the rollback jar;
   - the number of `DECISIONS.md` rows.
3. Ask no questions. Point to `.claude/DECISIONS.md` and `.claude/IDEAS_100.md`.
4. Offer the report as an artifact page in one line.
