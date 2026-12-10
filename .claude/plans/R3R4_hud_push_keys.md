# R3/R4 plan: push-invalidated Engineer HUD keys

Source: Opus planning agent, 2026-12-10, against the tree at 39c47aea plus uncommitted prof/A-B work. Reuse `ProfPhases.HUD_KEYS` for timing.

## 1. Push invalidation

- **Primitive.** `io.github.aeterna.gui.HudSignal` (Java) holds `name`, `id` and `version`.
  - `bump()` works from any thread and is lock-free: a VarHandle `getAndAdd` on `version`, plus `getAndBitwiseOr` into `SIGNAL_DIRTY[id>>6]`.
  - `src/hud/HudSignals.kt` adds property delegates (`int`, `long`, `bool`, identity `ref`). They are volatile and non-boxing, and bump only on a real change.
  - Each `Module` gets a lazy `hudSignal`. The existing `HudVersions` bump methods also bump matching signals.
  - Built-in signals: `SERVER_TICK`, `INPUT`, `HOLDER`.
- **Declaration.** A HUD uses `HUDSetting.invalidatedBy(vararg HudSignal)`; its module's signal is implied. A HUD with no declaration is LEGACY and is hashed every frame as today. LEGACY is a migration state only, deleted at the end.
- **Self-armed schedules.** Before widget *i*'s `hash()`, its schedule is cleared. The helpers re-arm it:
  - `tickToken()`/`tickWhile` → next HUD tick;
  - `frameToken()`/`countWhile` → next `hudCountFrameNs` boundary;
  - new helpers `bucketNs(p)`, `secondsLeft(t)`, `untilNs(t)`, `untilServerTick(n)`, `bucketTicks(n)`.
  - All read one per-frame time snapshot, `EngineerHudCache.frameNanos()`. Draws read the same snapshot, so key and pixels agree.
- **Structural inputs** stay a per-frame base of about 10 field reads: screen, povHide, area/floor/room/sim flags, `HudVersions.settings`, `HudVersions.layout`, `HudPhases.possible`, world swap, HUD list size. Any change marks every widget dirty.
- **Per frame** in `computeFingerprint`:
  1. Drain `SIGNAL_DIRTY` and OR in the subscriber bitsets.
  2. On a new tick, OR in `dueNextTick`.
  3. Fire deadlines if `now ≥ nextDeadline` or the server tick moved.
  4. OR in `legacyMask`, then evaluate only the set bits.
  - A changed hash bumps `tierVersion[tier]`; a tier move bumps both tiers. The layer key is `mix(base, tierVersion[t])`.
  - `updateTier` runs once per tick over the cached hashes.
- **Freshness:** signals and deadlines are read where stateHash is read today, so nothing shows later. Idle cost estimate: 0.1–0.3 µs.
- **Contract:** rewrite `AGENTS.md:9` and rule 2.
  - Kept: stateHash is a zero-allocation hash of what is drawn, 0L when idle.
  - New: it is evaluated only on a dependency bump, a structural change, or a due schedule. It must not read clocks (use the helpers) or write fields, and every writer of state it reads must bump that state's signal.
- **Migration** (111 `HUD(` sites in 52 files, 116 `withStateHash`), ordered by measured cost (prof `topEvaluators`):
  - Tick timers (`tickWhile`, 62 uses: TickTimers about 20 HUDs, boss and M4 timers) → `by hudSignal.int()` + `untilServerTick`.
  - Splits (`countWhile` 10, `linesHash` 6) → SplitTracker signal.
  - `oncePerTick`/`p3TickWhile`/`p3Hash` (TerminalSection ×8, MelodyMessage, SkipCounter, LcmMapInfo) → owner signals instead of `HudVersions.packets`.
  - Clock readers (22 files) → the new helpers.
  - Dungeon Map → a `DungeonScan` signal plus indexed loops.
  - PlayerDisplay → an action-bar signal.
  - HUDs that read vanilla entity state → a signal bumped at the vanilla write (mixin), or tick cadence.
  - A HUD leaves `test/hud/legacy-huds.txt` only after a dungeon run in Full shadow with 0 misses.
- **Tripwires:**
  - **Key shadow**, HUD Engine > Push Shadow (Off / Sampled / Full):
    - Sampled re-hashes `Tunables.hudPushShadowPerFrame` widgets that aren't due, round-robin; Full re-hashes all of them.
    - A mismatch logs `[HUD][PUSH_MISS] widget= tier= deps= framesSinceEval= bumped=` within `Tunables.hudPushMissLogBudget`, and marks the widget dirty in the same frame.
    - A miss means a signal is missing: add it.
  - **Content shadow:** every `Tunables.hudContentShadowEveryFrames`, re-extract one Engineer tier through the probe path (new `LAYER_VERIFY`, no GPU flush). Compare with `HudLayerTarget.contentHash` when the tier key didn't move. Running hashes at widget boundaries in `HudLayer.renderAll` name the widget: `[HUD][CONTENT_MISS]`.
  - **Hotbar models (`HudKeys.modelTerm`):**
    - `ItemModelInputs.scanDecisions` tags each decision property as stack, holder-tick, world-tick, input, local-time or unknown.
    - A dynamic slot is re-walked (`walk` + `pathHash`) only on a tick, `INPUT`, `HOLDER` or a local-time deadline.
    - Unknown slots stay per-frame and are counted. `hotbarModelShadow` compares against a full resolve.

## 2. Settings version (R4)

- `Setting.changed()` calls `SubscribeWhile.changed()`, which bumps `HudVersions.settings` and re-runs gates and watchers. Today those never re-run for Color, Selector or String.
- `SettingState(initial, onChange)` fires only when the value differs.
- Coverage by type:
  - Color, Selector: through `SettingState`.
  - String, Keybind: in their setters.
  - List: setter, `read` and `markChanged`.
  - Map: setter, `read` and a new `markChanged`.
  - Boolean, Number, `Module.toggle`: already bump.
  - `abOverride`: its writers call `changed()`.
  - Dropdown and Action: exempt.
- **Layout:** `HudVersions.layout` replaces `layoutEpoch`. It is bumped by `HudElement` x, y, `scale` (made a property with a setter), enabled, phases, `linkTo`, `unlink` and `read`. `onMeasured` marks only its own widget dirty, when the drawn box changes.
- The base key mixes in both versions; delete the `frameSerial` lines. A change shows in the first HUD extraction after the write.

## 3. Zero-allocation debug HUDs

- `src/hud/SnapshotLines.kt`: a `TickEvent.End` producer runs every `Tunables.hudDebugSnapshotTicks` (20) or `hudStatsSnapshotTicks` (10). It builds the strings and bumps version and signal only on a change. The stateHash becomes `(snap.version shl 1) or 1L`.
- Apply to HUD Engine, Entity States, Driver Sync, Culling, and the ChunkBuild / Hook / ItemNameTag / Tick overlays.
- GUI Engine, Mob Smoothness, EntityEngine, WorldOverlays, TerrainDraw: switch to `bucketTicks(20)`.
- Performance HUD:
  - three stateHash lambdas;
  - FPS via SnapshotLines;
  - clock via `bucketNs`;
  - CPS via a click signal plus `untilNs(oldest + 1 s)`.

## 4. Instrumentation and tests

- **Prof `hudWave.push`:**
  - push and LEGACY widget counts;
  - evaluations per frame and hash changes, by reason (signal, tick, deadline, structural, legacy, shadow);
  - per-signal bumps (cross-thread, subscribers);
  - `topEvaluators` (evaluations, changes, ns);
  - shadow and content checks and misses;
  - deadlines armed, fired and lateness in µs;
  - settings bumps by type, layout bumps by source;
  - cost split under `HUD_KEYS`;
  - hotbar model re-walks by reason, plus misses.
- **Other outputs:** a per-second `hp` object, an 8th HUD Engine line, new Tunables in `describeHud()`, and `[HUD][PUSH_MODE] push= legacy= signals=`.
- **Tests:**
  - `test/hud/HudPushTest.kt`:
    - 10k idle frames → 0 evaluations;
    - a bump, tick, deadline or server tick re-hashes in the same frame;
    - a tier move bumps both tiers;
    - structural changes mark every widget dirty;
    - a cross-thread bump is seen;
    - Full shadow catches an undeclared input.
  - `test/clickgui/SettingVersionTest.kt`:
    - every Setting subclass bumps exactly once per real change, and never on an equal write;
    - layout setters bump;
    - OnScreen's legacy writes don't bump.
  - ASM `HudHashTest` over every StateHash implementation plus same-class callees two levels deep:
    - no allocation, string-concat indy, iterators, `String.format` or `String.hashCode`;
    - no field writes or clock calls;
    - no `AdmClickGui` instanceof in `computeFingerprint`;
    - the LEGACY list only shrinks.
  - `HudModelInputsTest`, `HudWaveCTest` keys.

## 5. Phases

| Phase | Work | Risk |
|---|---|---|
| 0 | Counters and content shadow on today's keys; the baseline must read 0, anything else is an existing bug | Low |
| 1 | R4 settings and layout versions | Low |
| 2 | Debug HUDs and ASM tests | Low |
| 3 | Push engine with every HUD LEGACY, behind a "Push HUD Keys" A/B switch | Medium |
| 4 | Migrate HUDs by owner, each gated on a Full-shadow run with 0 misses | Medium each |
| 5 | Hotbar model term, behind an A/B switch and the model shadow | Medium-high |
| 6 | Delete LEGACY, `oncePerTick` cache and packets coupling; update `AGENTS.md` | Low |

## Conflicts and obsolete code (owner picks keep/remove each)

- `src/hud/EngineerHudCache.kt`:
  - :34/:248 `frameSerial`;
  - :274-275 the AdmClickGui frameSerial mix (delete for R4);
  - :35-36/:249 `currentPackets`;
  - :90 `linesHash` allocates a List every tick;
  - :95-111 `OncePerTick` (tick, packets) cache;
  - :252 `layoutEpoch`;
  - :258 `perFrameKeys` early return;
  - :295-343 per-frame loop over every widget;
  - :310-313 x/y/scale/centerOffset re-hashed every frame;
  - :318-325 tier update inside the frame loop.
- `src/aeterna/gui/HudWaveStats.java`: :27 `perFrameKeys` (Engineer half); :37 `oncePerTickPackets`.
- `src/aeterna/gui/HudVersions.java:24`: `packets`.
- `src/aeterna/mixin/HudPacketEpochMixin.java`: the whole file.
- `src/performance/AeternaModule.kt`:
  - :96/:592 "Per-Frame HUD Keys" (meaning changes);
  - :100/:596 "Packet-Fresh HUD Hashes" (obsolete);
  - :236-304 HUD Engine HUD hash and producer;
  - :331-337 and :449-472 Entity States;
  - :401-447 Driver Sync.
- `src/visual/Performance.kt`: :99, :105, :111, :384-444 (`hudFingerprint(String)`, clock reads).
- `src/culling/ChunkCulling.kt:118-122`: string hashing in stateHash.
- `List.hashCode` every frame: `src/performance/ChunkBuildEngine.kt:74`, `HookEngine.kt:85`, `ItemNameTagEngine.kt:184`, `TickEngine.kt:107`.
- `src/adm/features/impl/dungeon/map/DungeonMap.kt:83-119`: per-frame iterator loops.
- `src/aeterna/gui/HudKeys.java:468, 474-489`: `updateForTopItem` every frame.
- `src/adm/clickgui/settings/impl/HUDElement.kt`:
  - :15 `scale` has no write hook;
  - :26-27 phases setter only calls `HudPhases.changed()`;
  - :89-98 and :109-118 x/y setters;
  - :120 `enabled`;
  - :156 bumps only when centerOffset changes (**existing bug**, see the HudLayer entry);
  - :222 `layoutEpoch`.
- `src/adm/clickgui/HudLayer.kt:151-159`: clamp and scale pivot use the last measured size. **Existing bug:** a HUD that grows near a screen edge stays misplaced until it is recaptured.
- `src/misc/OnScreen.kt:63/:74`: legacy move/restore rewrites x/y every pass, which would bump layout every frame. Use raw writes, or drop its A/B switch at `HookEngine.kt:163`.
- Settings that never bump:
  - `ColorSetting.kt:33`
  - `SelectorSetting.kt:44`
  - `StringSetting.kt:27-31`
  - `ListSetting.kt:16-28`
  - `MapSetting.kt:16`
  - `KeybindSetting.kt:26`
- `src/hud/HudPhases.kt:51`: `possible` changes without a bump.
- `src/aeterna/gui/RetainedHudCache.java:660-669`: Engineer keys become tier versions (:623 keep).
- `AGENTS.md:9, :31-37`: wording.
- `test/aeterna/gui/HudWaveCTest.java:315`: keep.
