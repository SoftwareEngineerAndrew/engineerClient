# 2-hour autonomous goal (written 2026-12-10, ~09:10)

The owner is away for about 2 hours. **Ask no questions until the very end.** Work through the list below in order, then finish with a plain-English summary and the question batches.

## Ground rules

- Follow the global `CLAUDE.md`, this repo's `CLAUDE.md`, `GEMINI.md` and `AGENTS.md`.
  - Build the correct end architecture, never band-aids.
  - Instrument heavily.
  - Every new guessed number goes on the debug overlay and becomes a config setting.
  - Tech debt you find is **flagged at the end**, not fixed unasked.
- Fidelity contract (owner's words):
  - FPS-saving features never add, remove or change packets.
  - Defaults look vanilla.
  - Latency cuts are fine by default when stable and packet-neutral.
  - The packet rule covers FPS features only. Wrong-click blocking and similar features cancel packets by design.
- When a choice is the owner's, take the recommended end-architecture option and log it as **DECIDED**. Confirm those decisions in the end-of-run questions.
- Work directly; no subagents (the owner asked to hold off).
- Keep everything local and uncommitted on `main`.
- Log every item in `.claude/OVERNIGHT_LOG.md`, continuing from item 61. That file holds the full history (items 1–60) and every earlier decision.

### Build, test, install

Gradle:
```
timeout 1500 "C:/Users/jonah/.gradle/wrapper/dists/gradle-9.9.3-bin/190gi9k6l4f1fob4sut7oct5/gradle-9.9.3/bin/gradle.bat" "-Dorg.gradle.jvmargs=-Xmx8G" "-Pkotlin.daemon.jvmargs=-Xmx8G" <tasks> --console=plain
```

- After each item, run its targeted tests.
- Every 2–3 items, checkpoint:
  1. Run `test --continue` and tally `build/test-results/test/*.xml`.
  2. Run `rm -f build/libs/*.jar && EC_VERSION="2026.12.10+39c47ae.overnight.cpN" ... build`.
  3. Check the jar with Python `zipfile`.
  4. Install only after confirming no Minecraft java process is running. Copy it to `C:/Users/jonah/AppData/Roaming/PrismLauncher/instances/Skyblock Performance 26.3 TEST/minecraft/mods/EngineerClient-26.3.jar`.
  5. Log the checkpoint.
- Rollback jar: `.claude/backups/overnight-1210-0513/EngineerClient-26.3.jar.before-overnight`.
- Tests run without mixins applied. Code reached from tests uses slf4j, not the `Aeterna` class.
- Never raw-read prof dumps or `latest.log`. Filter them with short Python scripts.

### Timebox

- Stop starting large items when about 25 minutes remain.
- The run must always end with a working jar installed, the log updated, and the summary written.

## 0. Start-up (about 10 minutes)

- Items 55–60 are uncommitted and not yet in a jar:
  - the profiler change signal;
  - the multi-draw tripwire rule;
  - Hold Keys Until Server Opens;
  - the dead config keys plus the **Instant Block Updates** toggle;
  - the graph-dirty owner;
  - the `ProfSections` registry.
- Run the full suite, then build and install **cp12**.

## 1. P0: owner bug report, "couldn't shoot my bow in Creeper Beams"

- Shooting worked outside that room, so suspect Puzzle Solvers' beams wrong-click blocking.
- `src/adm/features/impl/dungeon/puzzlesolvers/BeamsSolver.kt` around lines 140–195 blocks a shot when `wrong(ownArrows() + landings(shot, new = true))` says its predicted landing hits a wrong lantern.
- Also check:
  - the one-line change to `PuzzleSolvers.kt` tonight (`git diff HEAD -- src/adm/features/impl/dungeon/puzzlesolvers/`);
  - `EarlyClickMixin` (`startUseItem` HEAD, cancellable);
  - the TEST instance's `latest.log` for that session.
- Find the real cause: why every shot counts as wrong, or why the use is cancelled. Fix the architecture: block only shots predicted to hit a wrong lantern, never all shots.
- Pin the fix with a headless test. Log `[PUZZLE][BEAMS][BLOCK]` lines with the reason for each blocked shot.

## 2. Analyse the owner's test session (about 20 minutes, data first)

- The dumps are in the TEST `.minecraft` folder:
  - `aeterna-prof-1210-085521.*` (Hub);
  - `aeterna-prof-1210-085842.*` (dungeon);
  - `aeterna-prof-1210-090154.*` (the A/B run: `.ab.json` and `.ab-blocks.jsonl`).
- Compare against `aeterna-prof-1209-231850.*` and the 1208 dumps. Remember that GPU numbers changed meaning: see `gpuRing.submitsPerFrame`.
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
  - the JFR summary, which now includes native samples.
- `latest.log` tags to check:
  - `Verify:` (accuracy-check mismatches): every one is a bug to fix, top priority after item 1;
  - `[AETERNA][SYNC][THREAD]` (must be absent);
  - `[AETERNA][ITEM_MODELS_APPLIED]` (`listeners=2 failures=0`);
  - `[AB][...]`;
  - `[TerrainDraw][Tripwire]`;
  - `[CULL][TUNABLES]`;
  - `[ChunkBuild][PROMOTION]`.
- **A/B results:** for every factor with a significant effect, make the measured-fastest state the default when it is visually lossless (the owner's goal: "the most performant settings are the default"). Log each change as DECIDED. Anything visual or behavioural becomes a question instead.
- Write the regressions and improvements into the log as a short table.

## 3. Decided builds (the owner answered these; build them in this order)

1. **Player Size rework.**
   - Resolve each player's size once: a memo on the player, versioned by setting changes and cosmetic-map refreshes.
   - Store it as primitive fields on `AvatarRenderState` (a mixin interface).
   - `scale()` reads the stored fields and does nothing when every size is 1.
   - Apply the name-tag offset with `@ModifyExpressionValue` on both `nameTagAttachment` GETFIELDs in `EntityRenderer.submitNameDisplay(...I)V`; see the existing `src/aeterna/mixin/EntityRendererNameDisplayMixin.java`.
   - Cache the adjusted Vec3 per state by source identity.
   - Drop `GAME_PROFILE_KEY`.
   - This also fixes a real bug: today `scale()` rewrites the reused state's `nameTagAttachment` every frame, so with Reuse Entity States a scaled player's name tag climbs.
2. **Skull cells hide immediately.**
   - A removed or retextured skull stops drawing in the same frame (per-resident ranges).
   - The 4-builds / 1 MiB-per-frame budgets apply only to the background compaction rebuild.
   - Counters: `staleCellDraws` must become 0.
3. **PD2 instant switch.** Build both Pack Disabler text pipelines on every reload, so its text toggles switch with no resource reload. Log which pipeline each frame uses; the owner will verify it on Vulkan.
4. **Light updates toggle.**
   - New setting, default **off**, and an A/B factor. When on, light checks run after server block changes even though Sodium Extra's `light_updates` is off; when off, never interfere.
   - Read Sodium Extra's implementation by javap from the TEST mods folder.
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
   - Instrument "first frame drawn within ε of the target".
   - Retire the Server Rate stopgap only after the data shows parity or better.
8. **Block-update reserved non-blocking lane.**
   - The switch already exists: Render Engine > Input & Feel > **Instant Block Updates** (default on; off = Sodium's own timing).
   - Replace what *on* does: a reserved build lane plus an upload slot, so changed blocks show next frame without the frame stall. The audit measured 597 stalls in 180 s, avg 0.92 ms, max 11.3 ms.
   - This removes the guessed 24-block radius.
   - Study Sodium 0.9.4 first: `scratchpad/sodium_x`, or javap from the TEST mods folder. Look at `ChunkBuilder`, `ChunkJobQueue` and the defer modes.
9. **Netty timers** (owner chose "move + recalibrate").
   - Move Blood Camp's `serverMs` and Relics' counters to the client thread (`TickEvent.ServerClient`, packet order).
   - Re-derive their offsets in **ping-independent** terms (server ticks and packet order, never wall-clock arrival). The owner notes the ~500 lossless recordings are one player at about 30 ms ping.
   - Validate across `C:\Users\jonah\Documents\SkyblockData\runs\` (many players, varied ping). That data is script-only and read-only; follow `GEMINI.md` §5.
10. **Low-latency mode (#10/#11).**
    - The owner asked whether Polydium's present worker could keep its throughput without the extra frame of latency, either by a mixin that fixes its worker or by our own re-implementation.
    - Research Polydium by javap from the TEST mods folder, measure, then build the best option.
    - If it costs any FPS, it is **default off**, with an on/off description written for non-technical players.

## 4. If time remains: open decisions (recommended option, logged DECIDED)

- R1 §3 item 7: delete the dormant living-entity GPU modes (`EntityResident` `RETAINED_GPU`/`RIGID_INSTANCE_GPU` promotion, `RigidGpuBatchManager`). Keep `GpuRegionBatchManager`, which skulls and items still use.
- R1 §3 item 10: VertexReplay camera-shifted replays only for bitwise-equal poses. Remove the guessed `POSITION_TOLERANCE` (1e-4) in `VertexReplay` and `SubmitReplay`.
- Perf audit 2b: compute the room-cull verdict once per tick per entity, keyed on the swept tile span plus the mask epoch.
- Perf audit 2c: event-maintained per-entity "never drawn" / "kept" flags for invisible stands and the starred keep check.

## 5. End of run

1. Write the plain-English summary: in-game impact, what to test, new prof fields and log tags, and the rollback jar.
2. Then ask the AskUserQuestion batches: at most 4 per call, self-contained, recommended option first labelled "(Recommended)", end architecture in slot 1, each option saying what it does.
   - **Confirm** every DECIDED item from this run.
   - **Ask** the tech-debt flags, each with 1 = keep / 2 = fix:
     - Terrain Draw's `sync()` polls every tick (Iris shader state has no change signal);
     - Chunk Build Engine's `sync()` polls every tick (dungeon, boss and level state should come from events);
     - `AeternaProfiler.onDisconnect()` is never called (dead code; a session runs across a disconnect);
     - 8 more flags are forced on at every sync with their `aeterna.properties` keys ignored: `nameTagLayouts`, `vertexReplay`, `nameTagReplay`, `submitReplay`, `hologramFastPath`, `retainSkullBlocks`, `guiTextCache`, `cacheWindowTitle`;
     - `GuiItemCache.MAX_SHARED_ENTRIES=512` is guessed and not on the overlay;
     - HudKeys: a pending head slot stays dynamic until its stack changes;
     - driver audit items 2/3: worst-frame records are blind to Polydium, and `encoderSubmitExcl` includes the hand-off;
     - driver audit item 7: possible `CallbackInfo` allocation in the await hook;
     - the stale "N-2" comment at `ProfVulkanEncoderMixin.java:46` (the wait is on the previous submit);
     - DECIDED confirmations still open: R1 phase 2 deferred until phase 1; the Gradle 10 fixes; PD5 part ii deferred until the shared-eviction data is in.
3. Offer the report as an artifact page in one line.
