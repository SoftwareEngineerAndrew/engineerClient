# Handoff: EngineerClient audit, bugs and performance work

- **Date:** 2026-12-09 (second pass)
- **Audited code:** `perf-waves` at `5b2584d7` (46 commits on `102a2655`). Lossless logger and CI: `main` at `5371a2b`.
- **First pass:** `5e80eefa` on this branch, written against `main@5371a2b`. Its line numbers are for main.
- **State:** audit only. No source files were changed.

## What changed since the first pass

The first pass audited main, but the update is on `perf-waves`. That branch is **not merged into main**. It also conflicts with main in 20 files (31 hunks):

- `ExtraStats`, `LividSolver`, `WitherDragons`, `BetterPartyFinder`, `BloodCamp`, `InvincibilityTimer`, `MapInfo`, `Mimic`
- `PuzzleSolvers`, `WeirdosSolver`, `BossBarHealthOverlayMixin`, `ADR.kt`, `BossWaypoints`, `Relics`, `SalvageOverlay`
- `TerminalHitboxes`, `engineerclient.mixins.json`, `DungeonSplits`, `SplitsLook`, `TerminalUtils`

Most of these hunks are listeners that both main's `96d75f28` (Terminal, Splits, Clear and Party Finder performance) and perf-waves gated, in different ways. When merging:
- Keep the perf-waves gate mechanism (`gate =`, `SubscribeWhile`, `PostGuard`).
- Port 96d75f28's F7Boss `Pillars` gate and its terminal and device gating; perf-waves lacks them.
- Keep main's lossless logger (perf-waves has none of it).

perf-waves builds, and `gradle test` passes: 687 tests, 0 failures (JDK 25, Gradle 9.x, run locally).

This pass re-checked every first-pass finding, plus the [A] rows of the Dec 8 "cost while off" audit. Five reviewers each covered one area. They traced each claim marked ✔ through the live call path. Items marked PLAUSIBLE or UNVERIFIABLE depend on vanilla, Sodium or RenderPearl internals that aren't in the repo.

## Before you start
- **Read `AGENTS.md` and `CLAUDE.md`.**
  - Every HUD goes through `Module.HUD(...)` and has a zero-allocation `stateHash` that returns `0L` when idle.
  - Overlays are now live by rule (AGENTS rule 3).
  - `HudRetainedCacheMixin` priority must stay above 1000 (it is 1100).
- **Build:** JDK 25 and Gradle 9.4 or later. `gradle build` skips tests; run `gradle test` separately.
- **Feature off costs nothing:** this is the project rule. Vital P2P sharing is the only exception (Pose Share, terminal progress, map sync).

## Suggested order of work

1. **Merge perf-waves into main.** Resolve the 31 hunks as described above. Done when the merge builds, the tests pass on the merge, and `BlockUpdateEvent` has no listener outside the F7 boss.
2. **Item Model Memo shows the wrong held item ✔ (High, new).**
   - Where: `aeterna/.../ItemModelMemo.java:169-185, 232-244`, plus `Armed/LivingItemModelCacheMixin.java:29-34`.
   - Do: reset the record (`depth = 0; from = null`) on every path where the memo didn't produce `out`: `verdict != -1`, `!appearanceCaching()`, and before `original.call`.
   - Done when a teammate swapping Terminator → blade → Terminator is drawn holding the Terminator.
3. **Stale HUD composite after an overlay ✔ (High, new).**
   - Where: `RetainedHudCache.java:804-816`.
   - Do: while `mask == 0`, collect `changedMask` and test it when the overlay ends (or set `compositeBuiltMask = 0`). Do the same after a failed capture.
   - Done when chat and the scoreboard are current on the first frame after a room-alert, relic-leap, EE or leap vignette.
4. **Release-jar logging and debug checks on by default (Medium, new).**
   - `WorldOverlays.noteBuild/noteUpload` log INFO up to 20/s per owner, plus ColdStart lines (`render/overlay/WorldOverlays.kt:280-334`).
   - Shadow verify rebuilds every key-driven layer every 30 frames (`Tunables.java:61`), and its WARN has no budget (`WorldOverlays.kt:291-300`).
   - The upload-failure ERROR logs every frame (`:320-322`).
   - The terrain draw-list shadow check is on, and its mismatch log has no budget (`Tunables.java:174`, `TerrainMdiRenderer.java:209-212, 559-563`).
   - "ADR Shadow Verify" defaults to true, which cancels the ADR changed-only diff (`TickEngine.kt:56`).
   - The gate drift check runs every tick (`TickEngine.kt:46`).
   - Do: default every shadow, verify and drift check to off outside Devgineer, and put every log behind `logAllowed`.
5. **Threading contract for packet events (from the first pass, still open).**
   - Add a client-thread `TickEvent.ServerClient`, posted once per server tick.
   - Move TerracottaTimer, WitherDragons/DragonCheck, TickTimers, I4Complete and DungeonSplits onto it.
   - Wrap `TerminalUtils.kt:68` (inventory write) and `EventDispatcher.kt:96` (world lookup) in `mc.execute`.
6. **Integrated-server leakage (still open).**
   - Add an `isClientSide()` guard to `LivingEntityMixin`, `EntityMixin`, `SynchedEntityDataMixin` and `AbstractContainerMenuMixin`, and a `PacketFlow` filter to `ConnectionMixin`.
   - Concrete effects in P3 Sim: HighlightLook can throw a CME (`HighlightLook.kt:279-280`), and Visibility removes server armor stands (`Visibility.kt:357`).
7. **Sodium mixin safety (still open, and wider).**
   - perf-waves adds 7 more required Sodium mixins.
   - The non-required config hides failed hooks; see the stale-graph fallback in section 3.
   - Do: add a Sodium version check in `AeternaMixinPlugin` and a range in `fabric.mod.json`, add `require=1` on the epoch hooks, and log which hooks applied.
8. **Lossless (main, unchanged):**
   - Make `parked` volatile and add a fence.
   - Bound the full-ring spin.
   - Filter private, guild and party chat and outgoing packets.
   - See section 6.
9. **Quick wins:**
   - `DeadPlayers.kt:23` should use `chatText()`.
   - `release.yml`: add `needs: test`.
   - `SecretItemChimeMixin`: replace with a direct hook (it targets the wrong lambda; section 4).
   - FOV Floor ≤ Ceiling clamp.
   - Mimic should bump its version only on change.
   - `CoreHuds` should use a shared `ZERO` pair.
10. **Make "off" mean old behaviour and no cost** (sections 2, 3 and 7).

---

# Detailed findings

Status: **FIXED** (with the commit), **PARTLY**, **OPEN**, **CHANGED** (the code was rewritten and the old finding no longer applies), **NEW**.

## 0. Top 12 now

| # | Area | Issue | Where | Status |
|---|---|---|---|---|
| 1 ✔ | Render | Item Model Memo keeps the old record after a stack-only item, so teammates are drawn with the wrong weapon | `ItemModelMemo.java:169-185,232-244` | NEW |
| 2 ✔ | HUD cache | The composite from before an overlay is reused when the overlay ends, so chat, scoreboard and hotbar are stale | `RetainedHudCache.java:804-816` | NEW |
| 3 | Merge | perf-waves isn't on main and conflicts in 20 files. It lacks main's F7Boss/terminal gates and the lossless logger | — | NEW |
| 4 ✔ | Threads | A netty-thread handler writes the player inventory | `terminals/TerminalUtils.kt:68` | OPEN |
| 5 | Threads | One event, two threads; about 27 listeners race (TerracottaTimer, WitherDragons/DragonCheck, TickTimers, I4Complete) | `ConnectionMixin.java:19-21`, `ClientPacketListenerMixin.java:24-27`, `ServerUtils.kt:91` | OPEN |
| 6 | Integrated server | Common-side mixins fire for the P3 Sim/ADS server. The gates don't help, because SP turns every gate bit on | `LivingEntityMixin` etc. | OPEN |
| 7 ✔ | Lossless | The park/unpark wakeup can be lost (`parked` is a plain var) | `AsyncEncoder.kt:53,173,287-294` (main) | OPEN |
| 8 ✔ | Lossless | The game thread spins forever on a full ring if the worker dies | `AsyncEncoder.kt:150-162` (main) | OPEN |
| 9 | Privacy | Lossless uploads include DMs, guild and party chat, and your own outgoing chat and commands | `lossless/line/TextLog.kt`, `You.kt` (main) | OPEN |
| 10 | Sodium | Required Sodium mixins have no version gate. perf-waves adds 7 more. Classes are byte-identical between 0.9.3 and 0.9.4, so nothing crashes today | `aeterna.mixins.json` | OPEN, wider |
| 11 ✔ | Culling | If either epoch hook is skipped (`defaultRequire:0`), the stale-graph fallback stays on for the whole session: a frustum walk with no occlusion and an allocation every frame | `ChunkBuildManagerMixin.java:314-325,379-383` | NEW |
| 12 ✔ | Logging | Overlay and terrain debug logs and shadow checks are on in the release jar, and some have no budget | `WorldOverlays.kt:280-334`, `Tunables.java:61,174` | NEW |

Also still open: DeadPlayers raw `§` text (`DeadPlayers.kt:23`) ✔, Instant Chime de-dup never applies ✔ (section 4), and `release.yml` has no `needs: test` ✔.

---

## 1. Retained HUD Cache and HUDs

**Re-check**

| First-pass finding | Status | Evidence (perf-waves) |
|---|---|---|
| Rebuild budget starves later layers | PARTLY | Oldest-dirty-first `pickLayerToRebuild` (7c1ab3e1, `:541-556`), and an idle third-party layer never goes dirty (8c511a45, `:671-686`). Left: an empty→empty capture still uses the frame's rebuild slot (`:1492-1494,1531-1543`). After `invalidateAll`, layers come back one per frame, so up to 5 frames are blank. |
| PosePov elements baked into a layer | FIXED | 7c1ab3e1: captures use their own `CAPTURE_STATE` and GuiRenderer (`:1365-1406`) |
| POV state missing from fingerprints | FIXED | 8c511a45: `HT_POV_HIDE`, `ST_POV_HIDE`, Engineer base hash |
| `invalidate()` blanks layers; drag-resize reallocates | PARTLY | Still blanks (`:218-220`). Resizing still destroys targets every frame the size changes (`:612-619`). Reallocation is now lazy, one layer per frame. |
| Third-party elements on vanilla roots freeze | FIXED | d194d968: attached-element probe term (`:1862-1900`), 20 Hz cap |
| CME retry in the map draw is undone | OPEN | `MapSizes.kt:79`, `LcmStyle.kt:120`; the flush sets `hasContent=true` (`:1605`) |
| Blit UVs `x/guiW` | OPEN / UNVERIFIABLE | `:1119-1122`, and the new tiled path `:1242-1245` |
| Hotbar scroll lag | OPEN | Recomputed only on a HUD tick (`:648`); a `HudVersions.hotbar` bump doesn't trigger it |
| Chat fingerprint (fade window, 20 lines, settings) | OPEN | `:1969-1987` |
| Attack indicator lost | OPEN | `HudCrosshairMixin.java:29-52`; the baked crosshair has none either |
| Tier-change flicker | OPEN ✔ | The tie goes to eng-static, so the widget is missing for one frame (`EngineerHudCache.kt:374-397`) |
| VRAM: 7 targets RGBA8 + D32 | PARTLY | Depthless unless a pipeline wants depth (d194d968). Targets are still full-res: up to 8, about 265 MB at 4K |
| Composite rebuilt at 60 Hz with splits | FIXED | d194d968: high-churn layers are blitted directly; the composite rebuilds on `changedMask` |
| GuiTextCache misses / no font-generation check | OPEN | `GuiTextCache.java:93-142,258` |
| GuiItemCache `custom_data` scan | OPEN | `GuiItemCache.java:144` |
| `DungeonSplits.lag()` lock and boxing | OPEN | `DungeonSplits.kt:700` via `SplitsLook.kt:367` |
| Overlays never cached | CHANGED | Live by rule; activity is evaluated once per tick or on `markOverlayDirty` |
| Performance HUD hash non-zero when idle | OPEN | `Performance.kt:384-418` |
| HUDs hashing the tick bucket | OPEN, wider | `ChunkCulling.kt:96-99`, and the new engine HUDs: HookEngine:74, ChunkBuildEngine:70, TickEngine:100, ItemNameTagEngine:189, AeternaModule:176/263/295 |
| Boss-bar colour/style not hashed | OPEN | `:1989-2001` |
| Effect blink at `hudTick/5` | FIXED | 8c511a45 |
| InvincibilityTimer identity hash | CHANGED | `wornMask()` returns a singleton, so it is stable |
| Dead `editing` | PARTLY | Still always false (`EngineerHudCache.kt:261`) |
| dec8 [A]: third-party layer and composite rebuilt every tick | FIXED | 8c511a45, d194d968 |
| dec8 [A]: targets kept with HUD Caching off | FIXED | d194d968: `freeTargetsWhenOff` destroys targets on persistent bypass |
| dec8 [A]: Mod HUD wrapper lookups | PARTLY | 6047e0be removed HudOnScreenMixin. `CoreHuds.kt:19-26` still allocates `0 to 0` per hidden HUD. `SplitsLook.kt:192` still does a map lookup per draw. |

**New**
- **High ✔: stale composite after an overlay.** See Top 12 #2. The same happens after a failed capture (`:830-836`).
- **Low: `[HUD][CHURN_SPLIT]` has no hysteresis.** A layer near the 3/s limit flips every second. Each flip logs INFO with no budget and forces a composite rebuild (`:892-899`).
- **Low: depth-target thrash.** A layer that gains and loses a depth element reallocates its full-res target and logs a WARN each time (`:1572-1590`). Keep the depth target once allocated.
- **Low: stale baked crosshair** for a few frames after switching to third person (`:767,827-829`).
- **Low (cost while off):** GuiRenderStateFlagMixin (`:226-277`) and TextureContentVersionMixin (`:28-49`) run per element and per pass with the engine off. They are zero-alloc; gate them on `Aeterna.enabled && retainedHud`.
- **Low:** HudRegistryScan rescans only when a root's layer count changes (`HudRegistryScan.java:110-117`). A replaced element keeps the third-party layer from going idle.

**Opportunities**
- Keep stale content on `invalidate()` behind a separate `dirty` flag. This fixes the warp/F1 blanks and the map CME side effect.
- Use tight-bounds targets.
- Clear only the old and new tile rects (`:1592-1600`).
- Spend the slot on a second layer when a capture comes back UNCHANGED.
- Give FAST widgets their own sub-targets.
- Make the budget FPS-aware.

---

## 2. Aeterna render engine

Main has no Aeterna changes since `102a2655`.

**Re-check**

| First-pass finding | Status | Evidence |
|---|---|---|
| Rigid-mesh normals lit as yaw 0 | OPEN | `RigidGpuBatchManager.java:358-371,267-274` |
| Matrix refs in dynamic uniforms | OPEN / UNVERIFIABLE | The old paths are unchanged; the new engines copy their matrices |
| Glow outline skipped in beginModel/tryBeginModel | OPEN / UNVERIFIABLE | `VertexReplay.java:145-180`, `ItemGpuBatchManager.java:368-396` |
| Slab bump allocators | OPEN | `GpuVertexSlabPool.java:27-50`. The first pass's "full slab not retired" part was wrong: `Allocation.release` retires it |
| `closeAll()` doesn't close slabs | OPEN ✔ | `GpuRetainedPool.java:192-221` → `GpuVertexSlabPool.closeAll` re-queues |
| Nested `beginRecord` corrupts the stack | OPEN ✔ | `SubmitReplay.java:380-389`, `EntityRenderDispatcherSubmitMixin.java:36-42` |
| Frozen idle `ageInTicks` | OPEN (static pose only) | `RenderStateCache.java:363-368` |
| SynchedEntityDataMixin over-invalidates | PARTLY | Name-only and live entries are now handled (`:55-71`); health still drops non-live entries |
| Translucent cells unsorted | OPEN | `GpuRegionBatchManager.java:380-460` |
| No level-frame guard on water-mask/outline | OPEN | `PreparedFrameGpuMixin.java:62-77` |
| Font change doesn't clear text | OPEN, wider | Retained text meshes keep old glyph UVs while a tag stays on screen |
| Rejected item captures allocate first | OPEN | `ItemGpuBatchManager.java:445-466` |
| `unloadChunk` O(n²), `retireMesh` O(n), `Transform` per draw, Diagnostics boxing, toggle syncs twice | OPEN | Unchanged |
| Hologram phase fixed at upload | PARTLY | The retained text path decides it per frame (bb8a3e79) |
| Opp: instanced draws | PARTLY | Items are instanced (bb8a3e79); rigid stands are not |
| Opp: light per draw | FIXED for retained items and text | bb8a3e79 |
| Opp: persistent upload ring | PARTLY | Instance records use a ring; mesh uploads don't |
| dec8 [A]: nametag wall-hide rays when off | FIXED ✔ | 79afe165, with Hook Engine "Nametag Rays Only When Read" (default on) |
| dec8 [A]: nametag replay `noteDirectWrite` | FIXED ✔ | bb8a3e79 |
| dec8 [A]: GuiRenderStateFlagMixin CIR | FIXED | d194d968 |
| dec8 [A]: BlockEntityRenderDispatcherMixin CIR | CHANGED | f5735267: a per-section filter that runs while off (see new findings) |
| dec8 [A]: animate-tick wrappers, vertex replay wrappers, width cache CIRs, SynchedEntityData per assign | OPEN | `aeterna/mixin/ClientLevelMixin.java:260-379`, Model/Item/BlockModel/EntityRenderDispatcher mixins, `StringSplitterWidthMixin.java:17-30`, `SynchedEntityDataMixin.java:81-104` |

**New**
- **High ✔: Item Model Memo shows the wrong held item.** See Top 12 #1.
- **Medium ✔: pooled GPU buffers are never freed outside a level swap.**
  - `SodiumRendererPool.closeAll()` is only called from `ChunkBuildEngine.kt:176`. Up to 8 arena buffers (16-256 MB each) plus the indirect ring stay held on the title screen and while Aeterna is off.
  - Nothing closes them on device close either, nor the `RetainedInstanceStream` rings.
  - Fix: close them on disconnect, on `setEnabled(false)` and on device close.
- **Low: retained name tags upload a mesh for every text change.**
  - The 250 ms settle is gone, and each mesh keeps a heap copy only shadow verify uses (`NameTagReplay.java:246-267`, `RetainedTextEngine.java:202-269`).
  - 30 tags changing at 4 Hz is about 120 uploads/s. Dead meshes pin about 5 s of slabs.
- **Low ✔:** direct hologram tags call `font.width` per frame (`HologramNameTags.java:49`), although the commit says they don't.
- **Low ✔: per-entity and per-section work while Aeterna is off.**
  - `EntityAppearanceCacheMixin` boxes light above 127.
  - `HumanoidEquipmentCacheMixin` and `Armed/LivingItemModelCacheMixin` run their wraps.
  - `FreshStateMark.mark` runs on every render state.
  - `BlockEntityFilter.filter` copies lists per section per frame (`BlockEntityListFilterMixin.java:34-46`, `SodiumBlockEntityFilterMixin.java:20-50`).
- **Low ✔:** live refresh calls `nanoTime` ×2 and `getCurrentThreadAllocatedBytes` ×2 per live entity per frame, profiler or not (`RenderStateCache.java:113-124`).
- **Low:** `RetainedTextEngine.clearAll()` frees no meshes, although the log says "meshes freed" (`:367-378`, `ItemNameTagEngine.kt:100-101`). `onPipelinesReloaded` is never called.
- **Low:** the item mesh LRU can retire a mesh queued this frame (`RetainedItemEngine.java:104-113`), so the item is invisible for one frame when more than 512 meshes are in view.

**Opportunities**
- Key `BlockEntityFilter` per section. Today any cell upload rebuilds every section's list (`BlockEntityFilter.java:91-99`).
- Drop the `local` byte[] copies unless shadow verify is on.
- Move rigid residents onto `RetainedInstanceStream`. This fixes the yaw-normal lighting and instances skull stands.
- Check the `LevelExtractorMixin.java:56-71` `@Redirect` against other mods' redirects of `extractEntity`.

---

## 3. Sodium / Polydium / culling

Culling files on main equal `102a2655`. Sodium 0.9.3 (installed) and 0.9.4 (compiled against) are byte-identical for every class and method we target.

**Re-check**

| First-pass finding | Status | Evidence |
|---|---|---|
| Sodium mixins in the required config | OPEN, wider | 7 more required mixins (SodiumTerrainMdi, SodiumBatchCommandsAccessor, SodiumBlockEntityFilter, SodiumArena×3, SodiumIndirectRingPool). The only gate is `isModLoaded`. |
| Hidden rooms never meshed | PARTLY | 1f133b00 added dungeon pre-mesh and the stale-graph fallback (`ChunkBuildManagerMixin.java:216-293,379-383`). With the engine or Pre-Mesh off, rooms pop in. Pre-mesh only gets the leftover budget. |
| Dynamic FOV ignored | OPEN | `ChunkCulling.kt:134`, `DungeonCullEngine.kt:83`, `PortalRule.kt:112` |
| Disabling Chunk Culling doesn't redraw | PARTLY | Fixed on Sodium by the fallback, at a per-frame cost (see new findings). Unchanged on vanilla. |
| `reset()` leak (old ClientLevel kept) | OPEN | `DungeonCullEngine.kt:102-107` |
| Keep Starred checks the wrong entity | OPEN | `EntityCulling.kt:114` → `EntityVisibilityBridge.kt:183` |
| `cullsBox` ignores Entity Culling | PARTLY | Now gated (`CullState.kt:140`); still no keep rules |
| Shared FrameMixin; `frameHook` never read | OPEN | `ChunkCullingFrameMixin.java:19-42`, `CullState.kt:39-40` |
| Off-grid chunks culled | OPEN (PLAUSIBLE) | `TileRule.kt:99-102` |
| WorldSwap 250 ms window | CHANGED | 7c1ab3e1: fresh-renderer flag |
| Volatile store per section; mask read once | FIXED | 745b7def |
| `removeIf` | OPEN | `VanillaChunkCullingMixin.java:56-62` |
| Sections HUD ≈ 0 | PARTLY | Fixed in the HUD; PerfMonitor still reads vanilla (`PerfMonitor.kt:117`) |
| Shortcut ignores resize / TTL | PARTLY | Aspect ratio is still not in the key |
| Ambient particles skip keep-near | OPEN | `aeterna/mixin/ClientLevelMixin.java:276-278` |
| Polydium detected via `Class.forName` | OPEN | `ModCompat.java:100` |
| dec8 [A]: particle cull boxing | FIXED ✔ | 8f8d3d10: `QuadParticleGroupMixin.java:80-89` |
| dec8 [A]: LevelExtractorCullingMixin boxing | CHANGED | 745b7def: a per-frame prefilter that runs with everything off (see new findings) |
| dec8 [A]: Sodium `frame()` while off; `updateFromCamera` up to 3×/frame | OPEN | `ChunkCulling.kt:129-137`, `SpatialVisibilityCache.java:268` |
| dec8 [A]: collector mixin per section | FIXED | 745b7def |

**New**
- **Medium ✔: the stale-graph fallback can stay on for the whole session.** See Top 12 #11. Fix: `require=1`, or arm the fallback only once both hooks have fired.
- **Low/Medium ✔: disabling Chunk Culling in a dungeon starts a per-frame frustum walk** that lasts until the camera moves (`ChunkCulling.kt:118`, `ChunkBuildManagerMixin.java:379`). Fix: a one-shot redraw flag in `frame()`.
- **Low ✔: pre-mesh runs with Chunk Culling off** and meshes the whole 6×6 grid (`ChunkBuildEngine.kt:168`). Also require `CullState.mask != null`.
- **Low ✔: Chunk Build Engine "off" isn't the old behaviour.**
  - Per frame it still runs a CallbackInfo, `drain`, the premesh TAIL hook and `ec$trackReveal` scans.
  - Sodium's waits are replaced even when off (`ChunkBuildManagerMixin.java:102-472`).
  - The 1 s window reads about 60 lambdas.
- **Low ✔: Terrain Draw "off" still runs `gateOrFallback` and the counters** (`SodiumTerrainMdiMixin.java:59-114`).
- **Low ✔: the draw-list shadow check is on by default, and its mismatch log has no budget.** See step 4 of the order of work.
- **Low ✔: the entity prefilter runs with Aeterna and Entity Culling both off.** It copies the entity list every frame (`LevelExtractorCullingMixin.java:128-137`).
- **Low ✔: culling tunables only sync while Chunk Culling is on** (`ChunkCulling.kt:111`). A `maxRoom` change isn't part of the topology key (`PortalRule.kt:72`).
- **Low: FOV Floor can exceed FOV Ceiling.** This culls visible rooms (`ChunkCulling.kt:34-35`, `PortalRule.kt:112`).
- **Low (PLAUSIBLE):** `ChunkBuildState.complete()` counts permits from cancelled jobs (`:168-171,220-228`), so a one-frame rebuild can miss its refresh.

**Opportunities**
- Add a Sodium version plugin that also logs which hooks applied, for both configs.
- Gate `frame()` and `beginExtract`'s `updateFromCamera` on any culling module being active.
- Test with Polydium. It pools SectionTrees and forces VK_INDIRECT; check how both interact with the fallback collector and Terrain Draw.
- Skip culling and pre-mesh work in the Iris shadow pass.
- Use the `WORLD_SURFACE` heightmap for column emptiness (`DungeonCullEngine.kt:205-214`).

---

## 4. Mixins, events and gameplay

**Re-check**

| First-pass finding | Status | Evidence |
|---|---|---|
| TerminalUtils netty inventory write | OPEN (main too) | `TerminalUtils.kt:68` |
| One event, two threads, and the 5.3 races | OPEN | `TerracottaTimer.kt:37-45`, `WitherDragons.kt:159-163` vs `DragonCheck.kt:46`, `TickTimers.kt:406-516`, `I4Complete.kt:46-81` |
| Integrated-server leakage | OPEN | No `isClientSide` guards. `HighlightLook.kt:279-280` CME risk; `Visibility.kt:357` |
| `BlockUpdateServerThreadMixin` never applies | CHANGED: it does apply | Bytecode: `BlockUpdateEvent` has its own bridge `postAndCatch()`, and `LevelChunkMixin` calls it with `invokevirtual`. Left: the event is still allocated per server block change in SP. |
| `EventDispatcher` TakeItemEntity on netty | OPEN | `EventDispatcher.kt:96` |
| DeadPlayers raw text | OPEN | `DeadPlayers.kt:23` |
| Respawn-only transfers skip resets | OPEN | `EventDispatcher.kt:38`. Gate bits now follow the stale state too. |
| CI `needs: test` | OPEN | `release.yml:18`; build uses `-x test` (`:43`) |
| `alwaysSendPing`, EarlyClick carried item, ScoreboardSidebar cancel, `@Redirect` clashes, PosePovRenderMixin, ModTakeover, Yggdrasil | OPEN | Files unchanged |
| ClientLevelMixin CI and ParticleEvent per particle | FIXED | e183a2a7, pinned by `AllocHooksTest:54-77` |
| Screen/container events without `hasListeners` | FIXED | 3628ad4b `PostGuard`. A CI per frame and slot remains |
| ConfigMigration one big try; tab-list regexes | OPEN | Not touched |
| dec8 [A]: Visibility particle handlers | FIXED | 3628ad4b |
| dec8 [A]: Early Pickup boxing | FIXED | b35ba196 |
| dec8 [A]: BossBar without `hasListeners` | FIXED | 3628ad4b + e183a2a7 (main has its own version, which will conflict) |
| dec8 [A]: Zoom per frame | FIXED (non-dev) | 6047e0be. Devgineer `CameraFovMixin` and `I4Aims.kt:404-412` remain |
| dec8 [A]: Mono Audio | FIXED | 6047e0be |
| dec8 [A]: POV pools / PoseShare strings | FIXED | de39ad98 + 5ef80e63 |
| dec8 [A]: LevelChunkMixin BlockUpdateEvent everywhere | OPEN on perf-waves, FIXED on main | `F7Boss.kt:135` is still permanently subscribed; main's 96d75f28 gates it. Port it in the merge. |
| 7.2 chat flattening | FIXED | bd6f6e4a `ChatLines` |
| 7.4 entity bucket | PARTLY | `EntityIndex` is used by ADR, BrWaypoints2 and MimicFinder. ItemHighlight, EarlyPickup and InstantChime still walk the list. |

**New**
- **Medium ✔: Instant Chime de-dup never applies.**
  - `SecretItemChimeMixin.java:12-15` targets `SecretClicked$3`, which is the Bat lambda; the Item handler is in `$4`.
  - `defaultRequire: 0` hides the failure, so item secrets chime twice. Main has the same lambda order.
  - Fix: a direct check in SecretClicked instead of a mixin on an anonymous class.
- **Low ✔: Mob Highlight loses its area-flip rescan when Tick Engine or Event Gates is off** (`GateState.kt:129`, `HighlightLook.kt:318-321`). Fire it from `computed` changes instead.
- **Low ✔: "ADR Shadow Verify" defaults on.** The changed-only diff therefore saves nothing (`TickEngine.kt:56`, `RunRecorder.kt:766,901`).
- **Low ✔: drift check every tick, and `setterBits()` recomputed every frame and tick** (`TickEngine.kt:46`, `EventDispatcher.kt:43,49`).

Checked and clean:
- All 25 chat keyword keys, and all 82 `gate =` sites.
- `SubscribeWhile` re-evaluation, EntityIndex, the event bus lock order and epochs.
- PiecePool adopt logic, and the `ChunkCapture.direct` index order.

**Opportunities**
- `EventBus.wantsPacket(cls)` from the `PacketInvoker` cache, checked before allocating `PacketEvent.Receive/Send` (`ConnectionMixin.java:20,26`).
- Precompute `activeClasses` per invoker rebuild, and add hysteresis on F7 phase band edges.
- Strip each chat packet once everywhere. `ChatLines` already exists; move the remaining callers onto it.

---

## 5. World overlays, profiling and tunables (new code)

**New**
- **Medium ✔: World Overlays logs INFO on every rebuild and upload in the release jar.**
  - Up to 20/s per owner, plus about 20 unbudgeted ColdStart lines per owner, 37 owners in all (`WorldOverlays.kt:280-289,318-334,358-397`).
  - Block Overlay while the camera moves writes about 20 lines/s.
- **Medium ✔: overlay shadow verify is on in release** (`Tunables.java:61`, `OverlayLayer.kt:78`, `RetainedBatch.kt:273-276`).
  - Every 30th draw of every key-driven layer rebuilds it again.
  - Its mismatch WARN has no budget (`WorldOverlays.kt:291-300`).
- **Low ✔: the upload-failure ERROR logs every frame, and the upload is retried every frame** (`WorldOverlays.kt:320-322`, `OverlayLayer.kt:126`).
- **Low ✔: module off doesn't restore old behaviour.**
  - `seeThroughPhase` and `NoDepthSubmits.pooled` aren't ANDed with `on` (`WorldOverlays.kt:175-176`).
  - Neither is `PiecePool.adoptInFlightDecodes` (`HookEngine.kt` sync).
- **Low ✔: `WorldOverlays.beginFrame` runs every frame with GPU Overlays off.** It allocates a `Vec3` and runs the variant loop (`WorldOverlays.kt:194-218`).
- **Low ✔: Mimic bumps its version on every scan,** so it rebuilds, re-uploads and logs with no change (`Mimic.kt:209`).
- **Low ✔ (visual): instanced see-through boxes are drawn per variant, not per item.** Overlapping ESP boxes tint differently from before (`OverlayGpuBatchManager.java:1101-1124`).
- **Low (PLAUSIBLE):** a pooled see-through submit that is never drawn stays unconsumed forever, and the pool grows (`NoDepthFeatureRenderer.kt:73-89`).
- **Low (UNVERIFIABLE):** submission counters never reset if RenderPearl reuses `Submission` (`ProfVulkanSubmissionMixin.java:21-58`).
- dec8 [A]: the FreezeReport watchdog (1 s, base jar, `EngineerClient.kt:173`) and the PerfMonitor threads (never stopped after recording) are OPEN but negligible.

Checked and clean:
- Every prof hook checks `AeternaProfiler.active` or `DriverStats.on()`.
- Overlay GPU memory is freed on world change.
- About 35 owner keys hold every input.
- Tunables defaults equal the old constants (pinned in `CleanupWaveTest`).
- No TODOs were added.
- Graph Skip, the only experiment, is off by default.

**Opportunities**
- Bulk `put(ByteBuffer)` in `prepareInstances`/`addInstance` (`:745-748,853-856`).
- A growable instance ring instead of a new slab every frame (`:858-863`).
- Gate the `HookEngine` and `WorldOverlays` 1 s `window()` on their HUDs being on.
- Indexed loops over CopyOnWriteArrayList in `BossWaypoints.kt:70-76`, `BrWaypoints2.kt:237` and `SecretWaypoints.kt:196`.

---

## 6. Lossless logger / ADR / IO (main only; unchanged since the first pass)

perf-waves has no lossless code. Every first-pass finding stands. These were re-confirmed on main:
- `parked` is a plain `var` (`AsyncEncoder.kt:53`), with `if (parked) unparkWorker()` at `:173` and no fence.
- The full-ring loop at `:156-162` has no bound.
- No private or party chat filtering under `src/lossless`.

**High**
- Lost wakeup: make `parked` volatile, add `VarHandle.fullFence()` before the producer reads it, and use `parkNanos` in the worker.
- Upload privacy: reuse `UploadPacker.privateChat`/`partyChat`, and drop or claim outgoing chat, command, sign and book packets. `party_roster` uploads other players' names and UUIDs.

**Medium**
- Catch-up uploads are signed as the current account.
- Shutdown can block for 10+10 s and kill a pack mid-write.
- `.part` files are never salvaged.
- The full ring has no bound.
- Encoder exceptions are swallowed (`Bus` is a stub).
- The manifest header can exceed 8 KB (PLAUSIBLE).
- ADR is force-enabled with no consent prompt.
- Cancelled packets are not logged.
- Memory spikes at run end.

**Low**
- Uploads have no retry.
- `/have` is capped at about 200 hashes.
- Local logs have no size cap.
- `SessClock` skew.
- The WebSocket fragment buffer is unbounded.
- The log reader trusts array lengths from the file.
- The update sha256 comes from the same release as the jar, and `update.jar` is written non-atomically.

---

## 7. Vanilla areas worth taking further

1. **Packet threading:** one client-thread server-tick event, and bundle-aware posting. Still the largest correctness and allocation win.
2. **Packet event allocation:** `wantsPacket(cls)` before `new`.
3. **Tab list and scoreboard:** dispatch on a literal prefix before any regex, and share one flattened entry list. Make team-packet invalidation selective (`ScoreboardDirtyMixin`).
4. **Entity iteration:** move ItemHighlight, EarlyPickup and InstantChime onto `EntityIndex`.
5. **GPU memory:**
   - Free pooled renderer buffers and instance rings outside level swaps.
   - Use tight-bounds HUD targets.
   - Use free-list slabs.
   - Instance rigid meshes.
6. **"Off" means old behaviour:** every engine module (Hook, Tick, Chunk Build, Terrain Draw, World Overlays, Item & Name Tag) should leave vanilla and Sodium paths untouched and stop counting when off. That is what makes their A/B toggles trustworthy.

## 8. Process
- Add `needs: test` to the `release` job.
- The `defaultRequire: 0` configs (core, devgineer, sodium) hide broken injections. This pass found one real case (`SecretItemChimeMixin`) and one risky one (the epoch hooks). Log applied and failed mixins at startup, or add a test that runs `MixinEnvironment.getCurrentEnvironment().audit()`.
- Ship debug checks (shadow verify, drift checks, verbose logs) off in the release jar, and on in Devgineer.
