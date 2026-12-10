# Aeterna prof: release 39c47aea (12-09 23:18) vs pre-refactor (12-08 17:26 and 17:47)

Revision 2 (2026-12-10). Revision 1 was adversarially re-verified against the raw dumps with independent scripts. Every correction is folded in below and also listed in "What revision 1 got wrong". Plans for the large fixes are in `.claude/plans/` (`R1R2_entities_nametags.md`, `R3R4_hud_push_keys.md`, `R6R7_culling_terrain_skull_light.md`).

## How this was compared

- **Dumps.** All from the same TEST instance.
  - New build: `aeterna-prof-1209-231850`.
  - Pre-refactor baselines (both on 102a2655): `1208-172616` and `1208-174745`.
  - `1208-191259` is an intermediate build that had its own regressions. It is used only where the baselines lack a counter, and is labelled when it is.
- **Unit.** Everything is per area (dungeon clear, hub, dungeon hub, screens, click GUI) and per frame. The sessions mix areas very differently: the new one spent 21.7k frames in the click GUI in a 70-player hub, which neither baseline did. Session-wide averages are misleading here.
- **Wall-clock timers** (the profiler's own counters and phases) are exact and are quoted as measured.
- **JFR CPU samples are calibrated.** In regions that are pure Java and CPU-bound, one render-thread sample corresponds to about 2.1 ms of wall time, not 1 ms:

  | Region | 17:26 | 17:47 | New |
  |---|---|---|---|
  | `Minecraft.tick` (samples per ms) | 0.480 | 0.452 | 0.474 |
  | `GameRenderer.extract` (samples per ms) | 0.471 | 0.450 | 0.491 |

  Every JFR figure below is calibrated µs per frame, unless it is marked "raw" (samples per 1000 frames). `renderLevel` measures only 0.32–0.39 samples per ms because it also contains native Vulkan time, which execution samples cannot see.
- **Measured vs. inferred.** Every claim cites a counter, a JFR stack, or the code. Confounds (different scene, different player count) are stated.

## Headline

Frames are CPU-bound everywhere: GPU time is 0.17–0.20 ms against frames of 0.4–1.1 ms.

| Area | 17:26 | 17:47 | New | Change |
|---|---|---|---|---|
| Dungeon clear (per-frame avg) | 0.409 ms (2445 fps) | 0.440 ms (2273 fps) | 0.508 ms (1969 fps) | −13 to −20 % fps |
| Hub | 0.730 ms (1370) | 0.751 ms (1332) | 1.069 ms (935) | −30 to −32 %; see note |
| Dungeon hub | 0.488 ms (2049) | 0.461 ms (2169) | 0.534 ms (1873) | −9 to −14 % |
| Click GUI (hub) | not used | not used | 1.888 ms (530) | 12-08 19:12 build: about 1160 fps; see R4/R5 |
| p95 frame (session) | 0.87 ms | 0.92 ms | 1.78 ms | the p95 tail doubled (mostly click-GUI frames) |
| p99.9 frame (session) | 2.84 ms | 3.83 ms | 3.70 ms | between the baselines. 4,531 of the new session's 7,040 frames ≥ 2 ms were click-GUI frames |
| GC pauses | ≈0 | ≈0 | 0.2 ms total | none. The dumps' `gcMs` is concurrent ZGC cycle time, not pauses (see M1) |
| Render-thread allocation | 225.9 MB/s | 186.6 MB/s | 227.9 MB/s | +1 % / +22 %, an area-mix effect, not a regression (see R8) |

**Confounds**
- The 17:26 hub was *busier* than the new one (median 80 players vs 71), so the hub drop is real.
- The new dungeon hub had *fewer* players (20 vs 26–27), so its drop is, if anything, understated.
- The new session's hub data is thin: only 14 windows, most of them 1–10 s after a world load.

**Where the time went (dungeon clear).**
- Wall frame time rose by 68–99 µs.
- Calibrated Java CPU rose by 93–118 µs. Java grew *more* than the frame, so non-Java render-thread time (driver, waits) fell by about 19–25 µs. That is consistent with `presentWait` dropping: a slower CPU leaves the GPU more time to finish.
- So the whole regression is Java work the mod added. None of it is driver or native.

### Java CPU per frame, by subsystem (raw samples per 1000 frames; ×≈2.1 for µs)

| Subsystem | DC before | DC now | DC Δ | Hub Δ | DH Δ |
|---|---|---|---|---|---|
| Entity culling | 8.75 | 14.20 | +5.4 | +12.0 | −1.5 |
| Entity state extract | 7.69 | 13.67 | +6.0 | +24.8 | −0.1 |
| Entity submit | 4.47 | 15.06 | +10.6 | +28.1 | +6.1 |
| Feature prepare (model drawing) | 19.17 | 34.45 | +15.3 | +53.4 | −2.8 |
| Feature execute | 5.82 | 9.17 | +3.4 | +14.6 | +2.2 |
| Terrain + chunk culling | 7.36 | 11.96 | +4.6 | +4.9 | +3.1 |
| HUD | 4.88 | 13.45 | +8.6 | +7.4 | +8.6 |
| Level update | 0.40 | 1.19 | +0.8 | +1.8 | +1.1 |
| GUI render | 3.89 | 5.28 | +1.4 | +0.8 | +0.7 |
| Everything else (residual) | — | — | +2.6 | +16.4 | −3.0 |
| **Total Java** | **105.0** | **163.3** | **+58.3 raw ≈ +93 to +118 µs** | **+164.3 raw** | **+14.4 raw** |

**Notes on this table**
- Rows are assigned by the **first** matching frame from the root of each stack. When attribution goes to the **deepest** match instead:
  - world overlays turn out to have *improved* by 5.7 (raw) in dungeon clear, which first-match hides inside "everything else";
  - feature prepare becomes +17.5 instead of +15.3.
- The calibrated table with both attribution modes comes from `tools/prof` once calibration lands there. It will replace this one.

## Regressions

### R1. Entity rendering CPU: a volume regression, not a per-entity one

**Evidence**
- The entity pipeline (cull + extract + submit + prepare + execute) is +40.7 raw in dungeon clear (about +85 µs calibrated) and +133 raw in the hub.
- Model drawing: 5.8 → 25.5 raw in dungeon clear; 44.6 / 36.1 → 75.7 raw in the hub.
- **Normalized per vanilla model submit:**
  - The count of `ModelFeatureRenderer$Submit` allocations follows the same code path in both builds. In dungeon clear it rose **×4.1–4.9**, while the cost rose only ×1.9.
  - Per submit, the new build is **−56 % in dungeon clear**, −8 % in the hub, and +13 % in the dungeon hub (noisy).
  - So the new per-entity path is cheaper. The regression is how many entities go through it.

**Why the volume rose.** Each cause below is verified.
1. **Entities that used to be drawn from retained GPU batches now go through extract and submit every frame.**
   - Holograms: the baselines drew 7.5 / 10.9 per frame through `NameTagReplay` → `HologramGpuBatchManager`. The new build draws 0 that way: bb8a3e79's retained name-tag text engine replaced that path, and tags now cost one draw each (R2).
   - Rigid entities: 1.9 / 0.7 per frame from `RigidGpuBatchManager` → 0.
2. **More mobs survive culling.** The wall-ray entity cull was removed because it hid mobs you could actually see. That fix is correct.
   - The new session averages 34.4 survivors per frame session-wide, about 24 in dungeon clear.
   - The baselines have no survivor counter. Revision 1's "13" came from the 19:12 build.
3. **Every entity's pose is re-extracted every frame** (correct: before, a pose could be up to 5 ticks old).
   - 17:26: 5.06 refreshes per frame at 2.69 µs, about 13.6 µs (session-wide).
   - New: 17.6 per frame in dungeon clear at 1.13 µs, about 20 µs. Session-wide it is 25.2 per frame, about 28.5 µs.

**What the new per-entity path costs.**
- **Entity instancing ("Project J")**
  - Bounds-checked memory writes (`ScopedMemoryAccess`): about 5 µs in dungeon clear.
  - The per-entity part walk (`RetainedModelEngine.walk`): about 18 µs in dungeon clear. It sits outside the instancing timers, which cover only `finish()` and execute.
  - One GPU sub-draw per body part: about 106 per frame in dungeon clear.
  - Part records are pooled. Revision 1's "one object per part per frame" was wrong.
- **Entity GPU time is unknown.** World entities draw inside the single "Main" pass, which the profiler files under terrain. Revision 1's "entity GPU 14.2 → 13.7" was the hand and held-item passes. Per-feature GPU timestamps inside the main pass are being added (logging item L2).
- **The replay shortcut is dead weight.** Its cost model routes every major mob type to the normal path:
  - armor stands replay 0.5 % of the time, zombies 0.1 %, skeletons and players 0 %;
  - 10.7M submits went to the normal path, against 64K replays.
  - `ReplayRoute.newFrame` alone costs about 0.8 µs per frame in dungeon clear.
  - Why the exact-compare key fails:
    - values that never matter drift every frame (armor stand `walkAnimationSpeed`, `elytraRotX`);
    - player render states carry a Fabric-attached `Reference2ObjectOpenHashMap`, so players can't be keyed at all.
- **Culling prefilter.**
  - It recomputes each entity's box and room verdict every frame: about 10 µs in dungeon clear.
  - `EntityCullPredicate` also takes the `ClassValue` slow path (`getFromBackup`) on every call: about 4 µs.
  - Invisible armor stands are re-tested every frame through a team lookup: about 1.3 µs in dungeon clear, about 11 µs in the hub.
- **Allocation per pose refresh**, in bytes: 1044 (17:26) / 58.5 (17:47) / 88.9 (19:12) → 200.2 now.
  - The rise since 17:47 is vanilla `ItemStack.copy` on every refresh, about 4.7 MB/s.
  - The allocation-free equipment-copy wrap was removed in 1f4fb327.
- **Armor-stand light is never cached:** about 2 µs and 2.1 MB/s.

**Fix (end architecture):** compute only what changed, keep the rest on the GPU, and draw it in few calls. Full plan in `.claude/plans/R1R2_entities_nametags.md`.
- **Input versions per entity.** Tick, packet and appearance versions are bumped where the input changes, never polled. An entity with no changed input skips extraction entirely. An entity whose only change is its age skips everything except the age field.
- **Read sets precomputed from bytecode.** Each renderer's read set is computed ahead of time, so fields a renderer never reads never invalidate it. That removes the drift and the player-map problems at the root, with no tolerances.
- **Memoized part chain, zero allocation.**
  - Unchanged nodes reuse last frame's pose.
  - Records are `int[]` staging plus one memory copy, with no bounds-checked per-field writes.
- **Vertex pulling.** One draw per slot in submission order: about 106 sub-draws become about 3 in dungeons.
- **Remove the replay gate and its route machinery** (your decision; see the 1/2 list).
- **Smaller fixes:**
  - The cull verdict is kept per tick and per mask epoch.
  - The profile is stored on the renderer.
  - "Never drawn" flags are maintained by events.
  - The `ItemStack.copy` wrap returns, as an allocation-free miss-only wrap.
  - Armor-stand light gets a key.

### R2. Name tags: one GPU draw per tag, plus allocations

**Evidence**
- Tags and tag draws per frame:
  - dungeon clear: 4.31 tags → 8.04 draws;
  - hub: 88.1 → 106.7;
  - click-GUI hub: 173.5 → 201.6.
- Whole text engine CPU: about 3.4 µs per frame in dungeon clear, 46 in the hub, and 76 in the click-GUI hub. Revision 1 counted only `flush`.
  - That total includes a per-frame `ArrayList.sort`: about 10 µs in the hub and 17 in the click-GUI hub.
- Allocations:
  - `RetainedTextEngine.typeTransforms` caches only 16 render types and allocates a `Matrix4f` beyond that: 2.46 MB/s session-wide, 12 MB/s in the hub.
  - TimSort allocates a merge buffer once a list reaches 32 elements.
- Binds rose (uniform binds 115 → 208), but only as session-wide figures. There is no per-area bind counter yet (logging item L1).

**Why.** Glyphs are retained on the GPU, but every tag is its own draw, with its own transform and binds.

**Fix (end architecture).**
- Direct name-tag submission keyed by Component identity.
- One arena per vertex format.
- Per-frame instance data written into preallocated storage.
- An allocation-free stable index sort.
- One indirect multi-draw per group, in exact submission order. Fallback: one `drawIndexed` per command.

See the R1R2 plan.

### R3. HUD keys computed every frame

**Evidence (wall-clock timers, all areas)**
- Engineer keys: 11.4 µs per frame. Vanilla keys: 4.74 µs per frame.
- The fingerprint loop visits every widget every frame.
- The heaviest hashes are listed below in raw samples per 1000 frames; multiply by about 2.1 for µs:
  - Dungeon Map `staticMapHash`, 0.56–0.60: it iterates every room and door;
  - four debug HUDs, 0.75 together: they build strings inside `stateHash`, which breaks the `AGENTS.md` zero-allocation rule;
  - `P3Sim.inSim`, a server-name `startsWith` called by 6 HUDs: 0.34;
  - hotbar model terms, 0.96 + 0.44.

**Why.** 2c49ad01 made keys per-frame so that HUD changes appear on the same frame. That is the correct goal, since it fixes up-to-50 ms-late HUD updates. But it gets there by re-hashing every widget every frame.

**Fix (end architecture): push-invalidated keys.**
- Data sources bump signals.
- Clock-based HUDs arm deadlines.
- Only widgets that are dirty or due get re-hashed.
- Debug HUDs snapshot their text on ticks.

Shadow checks prove no change is missed. Plan: `.claude/plans/R3R4_hud_push_keys.md`.

### R4. Opening the click GUI rebuilds every HUD layer every frame

**Evidence**
- Each engineer layer was recaptured about 21.7k times, once per click-GUI frame. In 21.2k–21.6k of those, the content was unchanged.

**Cause.** `EngineerHudCache.kt:275`, added in 2c49ad01:

```kotlin
if (screen is AdmClickGui) base = mixLong(base, frameSerial)
```

- Before that commit, the preview refreshed at 20 / 4 / 2 Hz. Now it refreshes at full fps.
- It exists because Color, Selector, String, List, Map and Keybind settings never bump any version. Without it, the preview would not update when you edit them. It is a band-aid.

**Fix (end architecture).**
- Every setting type bumps a settings version when its value actually changes, and layout edits bump a layout version.
- Both versions go into the key, and the `frameSerial` line is deleted.

Plan: R3R4 file, section 2.

### R5. The click GUI's own rendering

**Evidence**
- Click-GUI hub frames take 1.888 ms, vs 1.069 ms for the plain hub in the same session.
- Screen extract is about 216 µs per frame.
- `GuiRenderer.render` is about 190 µs per frame, vs about 13 µs in dungeon clear.
- The largest self costs:
  - the GUI intersection search (`indexedIntersection` + `navigateToAboveHighest…`): about 65 µs;
  - vanilla `sortElements` comparator: about 45 µs, plus 15 MB/s of `Integer` boxing;
  - §k obfuscated text: about 13 µs;
  - a record `equals` that goes through MethodHandles: about 12 µs.
- Context allocation: 422 MB/s, vs 170 MB/s in dungeon clear.

**Why.** Every glyph and panel is rebuilt every frame, even when nothing changed. On top of that comes R4's layer rebuild.

**Fix (end architecture): a retained click GUI.**
- It captures through the same `RetainedHudCache` path.
- It is keyed by a UI version bumped by input, scrolling, setting changes and running animations.
- Hover is keyed by the hovered widget id.

Estimate: most of the roughly 0.8 ms gap to the plain hub.

### R6. Terrain + chunk culling

**Evidence** (raw samples per 1000 frames; multiply by about 2.1 for µs)
- **Sodium's `RenderSectionManager` is the bulk: +3.5 to +5.2.**
  - Since fcc7ecae, Sodium's tree is built from the view-free graph mask.
  - List reads walk sections that are in the graph but not in the view, and the region lookup happens before our filter drops them.
- **Chunk culling: +1.3.**
  - The view-dependent portal solver (`relevantAtView` + `PortalBfs.traverse`) replaced `relevantAt`.
  - It re-solves whenever any bit of the view matrix changes, and view bobbing changes it on every walking frame.
- **The terrain multi-draw path** has its own timers: about 100 µs per frame of GPU and 11.8 µs per frame of CPU (wall-clock).
  - Sodium's own path has no matching timer, so the GPU comparison is still open.

**Fix (end architecture):** plan in `.claude/plans/R6R7_culling_terrain_skull_light.md`.
- **Precomputed sightlines.**
  - A per-cell direction-arc trie, built once at client init.
  - Event-driven per-cell sight sets on door and link changes.
  - Per frame: an arc and aperture test of at most 36 arcs per tile, skipped while the view matrix is unchanged.
  - Proved by a shadow ray check that reports false culls.
- **Sodium traversal prune.** Sections that our mask drops are never visited, so the lists are the same minus empty regions. Proved by a list shadow.
- **Terrain multi-draw.** Decided by the auto A/B on the terrain CPU and GPU components, not on frame time. Frame time cannot resolve about 1 µs.
  - If it is kept, the end state is GPU-built indirect commands.

### R7. Level update: the skull-light scan

**Evidence**
- `LightSectionSwapMixin.noteLightSections` costs about 1.4 µs per frame.
- 0 skull invalidations happened in the whole session.

**Why.**
- The per-section skull index already exists (`BY_SECTION`, 52 sections); revision 1 proposed it as the fix by mistake.
- The real cost is fastutil's `LongOpenHashSet.forEach`, which walks the whole backing array. `clear()` never shrinks that array.
- After the dungeon-load light burst (about 410k changed sections), the scan covers four large, mostly empty tables every frame.

**Fix (end architecture).**
- A: return immediately when the sets are empty; otherwise probe each tracked key with `contains`.
- B (end state): wrap the client light storage's sets, so that adding a tracked key notes it in O(1) and the per-frame hook disappears.

The `lightShadow` sweep proves both. Plan: R6R7 file, section 3.

### R8. Render-thread allocation: not a regression, but reducible

**Evidence**
- Session-wide: 225.9 (17:26) and 186.6 (17:47) → 227.9 MB/s.
- Per dungeon-clear frame: 88.2 / 76.2 → 83.1 KB.
- The click GUI accounts for 40 % of the new session's allocation. Without it, the new session runs at 176 MB/s.
- ZGC ran 30 cycles with negligible pauses, so allocation costs concurrent GC CPU rather than stalls.

**Reducible sources:**
- the click GUI (R5);
- `ItemStack.copy` per refresh, 4.7 MB/s (R1);
- `Matrix4f` per text flush, 2.5 MB/s (R2);
- GPU infrastructure, about 6 MB/s:
  - `FencedRing` slices, maps and duplicates on every upload;
  - `OverlayStreamRing` creates a fence and a `PointerBuffer` per write;
  - region runs re-slice every frame;
- armor-stand light, 2.1 MB/s.

### R9. Profiler telemetry bugs

- **Driver and present stats all read 0.**
  - Polydium's PresentThread takes over the present, acquire and blit calls our hooks are attached to.
  - The per-frame numbers are divided by a present count of 0.
  - A fix is in progress and is not in the tree yet.
- **"Submit 100 → 20 µs" is not an improvement.** Since 153aca86 (12-09), the metric excludes the frames-in-flight wait it used to include.
- **The rise in counted draws is real** (187 → 347 per frame; dungeon clear 143 / 170 → 287).
  - Draws are counted identically in both builds (`ProfFrontendPassMixin` → `onDraw`).
  - Revision 1's "accounting artifact" was wrong.
  - Whether API calls went down can't be checked: no counter separates API calls from sub-commands (logging item L2).
- **The entity draw counter reads 0 under multi-draw.** It counts only the non-multi-draw path.
- **More metrics that read wrong or dead** come from the instrumentation audit. They are listed as M1–M8 below and fixed in the logging work.

### Other costs found (not regressions; ranked by size)

| # | Cost | Where | End-architecture fix |
|---|---|---|---|
| O1 | ADR recorder: 201 µs per recorded tick (max 2.7 ms), 42 % of the mod's tick time. It polls every entity, skull, player and HUD element each tick and builds JSON on the render thread. | `adr/ADR.kt:135-147`, `RunRecorder.kt:116-151, 760-836` | Build those tracks from the lossless packet log that already exists. Keep live only the client-only signals (camera, container GUI). |
| O2 | The world-render event runs about 40 listeners every frame, about 13 µs. Many are static overlays that poll every frame (DoorHighlight polls `certainDoors`, BlockOverlay calls `getBlockState`). | `EventBus.kt:387-404`, `DoorHighlight.kt:147` | Persistent overlay registrations re-keyed by owner versions, plus room and puzzle gate bits. |
| O3 | `syncToEngine` copies about 100 settings every tick (12–19 µs per tick, plus a one-tick lag). Tick spikes: SecretPing 3.3 ms, BrWaypoints2 3.0, ChestWatch 2.5, DungeonSplits 1.5. | `AeternaModule.kt:511, 531-639` | Push settings on change. Move first-visit room work into the map-scan event. |
| O4 | `animateTick` block lookups: 40 µs per tick. | `ClientLevelMixin.java:313` | A per-section "has animate-tick blocks" bitset that consumes the RNG identically. |
| O5 | Alpha fades recapture the static HUD layer: 5,082 recaptures (title, chat fade, heart animation). | `RetainedHudCache` | Apply fades as blit parameters; give title, actionbar, sidebar and chat their own sub-targets. |
| O6 | The HUD blit is 37.6 µs of GPU per frame (22 % of GPU time) across 7.5 draws. | HUD composite | One draw that samples every layer over the tile mesh. Mostly a power win on a laptop. |
| O7 | Sodium's async cull thread: our BFS check runs on every neighbour probe, 8.8 ms/s. | `ChunkCullingOcclusionMixin.java:48` | Bake hidden rooms into the section graph. |
| O8 | `Diagnostics.noteModelMiss` does a `HashMap.addTo` per vanilla model submit (about 1.1 µs per frame), despite its "zero per-frame cost" comment. It duplicates `byModel`. | `Diagnostics.java:55` | Remove it, or count only while a report is collecting. |
| O9 | `PlayerSize` resolves a profile per avatar per frame (up to about 3.8 µs in the click GUI). | `PlayerSize.kt:31` | Resolve once per player; do nothing when every size is 1. |

## Improvements

| # | What improved | How | Right end architecture? |
|---|---|---|---|
| I1 | HUD composite GPU, per frame with no screen open: about −19 to −20 %. Revision 1 said −23 %; screen time differed between sessions. | HUD layers are blitted only over the tiles that hold content | **Yes.** Compositing only non-empty regions is the end state. The remaining step is O6 (one draw for every layer). |
| I2 | World-swap frames: Vulkan buffer creations went 6 / 3 → 0 | buffers are pooled, and the level swap is deferred | **Yes.** Swap frames are 14–22 ms in every session (vanilla packet handling). The worst new frame is a 28.5 ms open-screen packet in the hub. |
| I3 | Against the regressed 12-08 19:12 build: worst 0.1 % 16.6 → 3.7 ms; frames ≥ 16 ms 374 → 8 | the 19:12 regressions were fixed | A recovery, not a net gain over the pre-refactor baseline. |
| I4 | GPU per frame in dungeon clear: 181 / 183 → 172 µs | the HUD composite (I1) | Yes, via I1. The main pass itself *rose* (107.7 / 111.5 → 117.4 µs), so revision 1's "plus terrain" was wrong. |
| I5 | Fidelity fixes: every-frame poses, no wrongly culled mobs, same-frame HUD updates, vanilla crosshair | correctness work | **Keep all of them.** They are part of the regression's cost; R1 and R3 win it back without undoing them. |
| I6 | Terrain draw calls 8.2 / 9.6 → 2.97 per frame; zero fallbacks and tripwires all session | terrain multi-draw (direct) | **Unproven.** Decided by the A/B on CPU and GPU components (R6). |
| I7 | Twin shaders derived from the live source: 37 OK, 0 failed, 2 reloads | each twin vertex shader is derived from vanilla's or the resource pack's own source | **Yes.** No hand-copied shaders that can drift. |
| I8 | The entity path got cheaper per submit (−56 % in dungeon clear) | instancing skips vanilla per-vertex work | **Right primitive, wrong granularity.** Finished by R1 and R2. |
| I9 | World overlays: about −12 µs per frame in dungeon clear (deepest-match attribution) | the world overlay engine (7b5e949f) | **Partly.** O2 turns per-frame listeners into persistent registrations. |

## What revision 1 got wrong

1. **JFR samples were taken as 1 ms each; the real figure is about 2.1 ms.** Every absolute JFR figure was about 2× too low. This also flipped the conclusion: revision 1 said there was "+10–40 µs of unmeasured native time", but non-Java time actually *fell*.
2. **FPS figures came from per-window averages.** Per-frame figures are used now. Revision 1 also missed the doubled p95.
3. **"+22 % allocation" depended on which baseline was used.** Against 17:26 it is +1 %; the rest is area mix.
4. **R1 was presented as a per-entity cost.** It is a volume regression: the per-submit cost fell. Revision 1 also missed the holograms and rigid entities leaving the retained GPU batches.
5. **The "13 → 34 survivors" baseline came from the 19:12 build.** The baselines have no survivor counter.
6. **"Record allocated per part" was wrong.** Records are pooled.
7. **"Entity GPU 14.2 → 13.7" was the hand and held-item passes.** World entities are inside the main pass.
8. **Name tag CPU was undercounted about 2–3×,** because only `flush` was counted.
9. **"Draws doubled is an accounting artifact" was wrong.** The rise is real.
10. **R7 proposed a section index that already exists.** The real cost is iterating a hash table that never shrinks.
11. **The click-GUI cost ranking was wrong.** The intersection search is the largest single cost.
12. **The dungeon-hub column didn't add up to its total.** The residual is now −3.0.

## Tech debt found (to be asked one by one as 1 / 2)

1. The click-GUI `frameSerial` line (R4): a band-aid.
2. Debug HUD `stateHash` functions that build strings every frame (R3): a rule violation.
3. The replay gate, record/replay and `ReplayRoute` machinery (R1).
4. Bounds-checked record writes through `ScopedMemoryAccess` (R1).
5. The `Matrix4f` allocated per `RetainedTextEngine` flush, plus the 16-entry type cache (R2).
6. `EntityCullPredicate`: the per-frame box and room recompute, plus the `ClassValue` slow path (R1).
7. The `noteLightSections` full-table scan (R7).
8. Driver stats divided by present count (R9): being fixed as part of the logging work.
9. `Diagnostics.noteModelMiss`, a per-submit `HashMap`, which contradicts its own comment (O8).
10. `syncToEngine`, which copies every setting every tick (O3).
11. The allocation-free `ItemStack.copy` wrap removed in 1f4fb327 (R1).
12. The deprecated Gradle `by registering` / `by creating` delegates in `build.gradle.kts`. Gradle 10 will reject them.

## Measurement bugs (fixed in the logging work)

- M1. **GC metrics.** `gcMs`/`gcTotalMs` add ZGC's concurrent *cycle* time to its pauses, so a worst frame's `gc>0` fires whenever a cycle ends. `GEMINI.md`'s triage rule "gc>0 → ZGC pause" therefore misfires.
- M2. **Dead metrics.**
  - `recordGuiRenderNs` has no caller, so `cpuPhasesAvgMs.guiRender` and the A/B `guiRenderUs` metric are always 0.
  - `onBlitBegin/End` are never called.
  - `ProfCounters.gpuPassNs` is never written.
- M3. **Pass bucket names lie.** "Main" is filed as terrain but is the whole main pass. "Entity Outline" lands in ENTITIES_AND_FEATURES.
- M4. **GPU ring.**
  - It caps at 32 pass pairs per frame with no drop counter.
  - It averages partial results as if they were whole frames.
  - Its total misses clears, copies and gaps.
  - It rotates on every encoder submit rather than every frame.
- M5. **`topHudRebuilders`** counts only on a tick change, so widgets that change every frame show at most 20 per second.
- M6. **`topModules`** double-counts nested posts and collapses class names. Netty-thread listeners are never timed.
- M7. **Wrong threads and double counting.**
  - `presentWait` overlaps with the world and GUI phases.
  - The Vulkan `record*` hooks have no thread check, so Polydium's PresentThread writes the render thread's counters.
- M8. **Provenance.**
  - `schemaVersion` hasn't changed across 28 profiler commits.
  - The dump doesn't record that JFR was on.
  - There is no build id or settings snapshot.

## Logging system

- **Built this session.**
  - `/aeterna prof auto` is a randomized factorial A/B over every Performance toggle in one run.
  - 13 new world sub-phase timers.
  - The HUD key phase.
  - Window-line caps with drop counts.
- **The next instrumentation wave** is the audit's L-list: per-second max/p99 and core counters, GPU timestamps inside the main pass, a per-frame trace ring, the client tick split, per-listener cost including netty, other-thread CPU, input-to-present latency, Sodium internals, uploads, packet queue wait, provenance, and the remaining JFR events.
