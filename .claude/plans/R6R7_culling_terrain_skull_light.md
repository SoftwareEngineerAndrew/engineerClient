# R6/R7 plan: chunk culling, terrain MDI, skull light

Source: Opus planning agent, 2026-12-10. Root causes were checked against bytecode and source.

## Root causes
- **Skull light:** fastutil `LongOpenHashSet.forEach` walks the whole backing array, and `clear()` never shrinks it. After the dungeon-load light burst, `LightSectionSwapMixin.java:41-42` scans four large, mostly empty tables every frame. Vanilla guards its own loop with `isEmpty()`.
- **`finalizeRenderLists` +0.8 µs:** since fcc7ecae, Sodium's tree is built from the view-free graph mask. List reads walk sections that are in the graph mask but not the view mask. `VisibleChunkCollector.visit` does the region lookup and list reset before our `ChunkRenderList.add` wrap drops the section.
- **Solver cost:** Exact View re-solves on any matrix bit change, and view bob changes it on every walking frame.
- **MDI:** per-layer GPU timestamps already exist (`TerrainGpuTimer`, `gpuUs` in windows). Sodium's `prepare()` is not timed.

## 1. Chunk culling: precomputed sightlines
What the exact solver gives beyond a view-free PVS:
- (a) direction (rooms visible only through off-screen doorways);
- (b) 3D door height vs pitch, bob, tilt and nausea;
- (c) the exact eye point.

**Design (`src/culling`):**
- **Build once at client init.** Today it starts on the first dungeon frame. `PvsBuilder.Worker.walk` also stores, per trie node and variant (DOOR/FULL):
  - a direction arc: the t-range of the (t,c) polygon, mapped to a per-quadrant "diamond angle" in [0,4) (no trig);
  - a `nearSkip` bit, set when a slot plane lies inside the cell.
- **`CellSight`, event-driven per (cell, `LinkTable.version`, broken flags, settings):**
  - walks the camera cell's trie with the live links (`PvsTable.visible` semantics);
  - produces per-tile merged arcs and an entry-slot mask;
  - graph mask = those tiles ∪ start tiles, which equals today's (reach ∩ pvs) ∪ start.
  - On each version bump, a background job precomputes every cell from an immutable snapshot of the 60 links, nearest first. A cell that isn't ready is walked synchronously and counted.
- **Per frame, in `CullView.capture`:**
  - compute the apex (3×3 solve), 4 side planes and the cone's horizontal arc (full circle if the cone contains ±y);
  - view = start ∪ {T : arc overlaps, and an entry aperture of T meets the cone}. An aperture is a door box (3×4×3 at y 69–73) or the full column for open, broken or unknown sides;
  - `nearSkip` paths skip the box test;
  - at most 36 arc tests and 4 plane tests per tile, skipped while `ViewMatrix.sameAs` holds.
- **Door events:** `LinkTable.onBlockChanged` already handles Wither/Blood/Entrance doors and Stonk/Dungeonbreaker breaks (`broken[slot]`), and `onChunkChanged` handles loads. All bump the version. No timers.

**Precision:**
- Kept: (a) exactly in 2D, (b) at each tile's entry door, (c) to cell size.
- Lost, as over-keep only: elevation coupling across chains of doors, and eye point vs cell.
- `DungeonPvs.CELL` becomes a Tunable (1/2/4/8).

**Proof:**
- **Headless tests:**
  - `PvsArcTest`
  - `FrustumArcTest` (bob, tilt, nausea, pitch ±90)
  - `ConeBoxTest`
  - `SightEndToEndTest`: rays ⊆ view ⊆ graph, and graph equals today's
  - no trie walk when keys are unchanged
  - bytecode pin: no `PortalBfs.traverse` per frame unless shadow mode is on
- **Offline replay (SkyblockData, script-only):**
  - Use `dungeon-recorder-data-2026-10-16\notes\hypixel-lag\ref\read.py` on 1–3 `*_Dungeon_*` recordings with `frames` lines (yaw, pitch, x, y, z, fov).
  - Emit a fixture with the per-frame camera plus decoded chunks and block changes.
  - `DungeonReplayTest` runs both solvers against ray-cast truth. Gate: 0 false culls.
- **In-game shadow ("Sightline Shadow Check"):**
  - `relevantAtView` runs alongside.
  - Tiles that the new path culls but the old one keeps are ray-checked from the apex to an aperture grid, through real blocks, using the `CullTripwire` DDA.
  - A hit logs `[CULL][FALSE_CULL] src=sight` and switches that world back to the exact solver.

**Sodium `finalizeRenderLists` fix:**
- `@WrapWithCondition` on the 5 `testChild` calls and the `CoordinateSectionVisitor.visit` call in `TraversableTree.traverse(IIII)`, only when the visitor is `VisibleChunkCollector`.
- Skip nodes whose columns are all view-culled, using a summed-area table built per `CullMask`.
- Same lists, minus empty regions. A shadow compares the lists.

**Room data:**
- Derive `roofY`/`maxRoom` from the placed `RoomDesign`s.
- Audit pack volumes: tile-boundary walls must be opaque up to the highest reachable eye height.

**Instrumentation (Culling HUD and prof):**
- build ms, nodes, bytes;
- synchronous cell walks (count, ns, max), version-lag frames, precompute ms;
- view tests (count, ns, max), key hits, arc and cone rejects, full-circle frames;
- shadow: new-only culled tiles, verified false culls, over-kept tiles and sections;
- traversal prune: nodes and visits skipped, mismatches.

Tunables: cell size, shadow interval, ray grid, log budget, `PvsGeometry.EPS`.

## 2. Terrain MDI
**How keep vs remove is decided:**
- Arms: "One Call Per Layer" × "Draw From Sodium's Buffer". A warm-up after each toggle is discarded. GPU timing is on in both arms.
- Total frame time cannot resolve about 1 µs (that would need 10⁵–10⁶ frames). So fit the low-noise components:
  - ΔC: terrain CPU ns per frame. Add `prepareNs` and `prepareHookNs`; use the existing `mdiNs`, `directNs`, `oldNs`.
  - ΔG: the sum of layer GPU ns.
  - Covariates: sections, regions, commands, context.
  - p: the GPU-bound fraction of frames.
- **Rule:** keep only if the 95% CI of (1−p)·ΔC + p·ΔG lies entirely below 0. Shadow mismatches and fallbacks must stay at 0 either way.

**End state if kept (GPU-built commands):**
- A persistent section draw table (SSBO) and a per-frame visible bitset, or GPU frustum + dungeon-mask culling.
- A compute pass culls by facing and compacts commands into per-pass indirect buffers, drawn with `vkCmdDrawIndexedIndirectCount`. Translucent stays ordered on the CPU.
- RenderPearl exposes neither compute nor indirect-count, so this needs an Aeterna Vulkan extension (like `ProfVulkanEncoderMixin`).
- It removes Sodium's per-region `prepare()` for opaque layers. Measure that first: it is the ceiling of the win.

## 3. Skull light
Keep `BY_SECTION`, plus a dense `LongArrayList` of tracked section keys, maintained by `track`, `untrack` and `onUnload`.
- **A:** at HEAD, return if the index is empty or both sets are `isEmpty()`. Otherwise test each tracked key with `changed.contains(k) || affected.contains(k)`.
- **B (end state):**
  - Wrap the `changedSections`/`sectionsAffectedByLightUpdates` assignments in `LayerLightSectionStorage.<init>` (client only) with a subclass whose `add` checks the index in O(1) for new keys.
  - This covers `setStoredLevel`, `getDataLayerToWrite`, `initializeSection`, `markNewInconsistencies` and `markSectionAndNeighborsAsAffected`.
  - The HEAD hook goes away. Check conflicts with Lithium's light mixins.

**Correctness:** pending = (changed ∪ affected) ∩ tracked, exactly as today. The `lightShadow` sweep must stay at 0.

**Instrumentation:** swaps that had changes, probes, probe ns, max tracked sections.

**Tests:**
- random sets compared against the old `forEach` path;
- zero probes when the sets are empty;
- the index equals the tracked sections;
- bytecode pin: no `forEach` or `iterator` calls.

## 4. Phases
1. P0: instrumentation and the replay fixture (no behaviour change).
2. P1: skull light A (low risk).
3. P2: sightlines. Ship default-off with shadow on, then default-on with the exact solver shadow-only (medium).
4. P3: Sodium traversal prune (medium).
5. P4: MDI decision; GPU-built commands only if kept (high).
6. P5: skull light B and the room-data constants (low/medium).

## Obsolete or conflicting code (owner picks keep/remove each)
**Chunk culling**
- `src/culling/DungeonCullEngine.kt`: 28-31 (exactView/usePvs), 52-58 (legacy keys), 200-205, 236-283, 312-323.
- `src/culling/PortalRule.kt`:
  - 55-92 `relevantAt`;
  - 97-113 `relevantAtView` and 198-269 become the shadow oracle;
  - 117-132 `connectedAt`;
  - 271-320 `projectBox`;
  - keep `topology` at 156-182.
- `src/culling/DungeonPvs.kt`: 70-90, 336-345, 362-376.
- `src/culling/CullTunables.kt`: 10-24, 39-50.
- `src/culling/ChunkCulling.kt`: 31-33, 35-39, 41-42, 55-56, 67-75.
- `src/culling/TileRule.kt`: 71-93 (test-only).
- `src/culling/CullState.kt`: 80-88.
- `src/mixin/sodium/ChunkCullingCollectorMixin.java`: 25-29 becomes a backstop.
- Tests: `MaskSplitTest` 31-62, `ExactViewTest`, `PortalRuleTest`, `ProjectIWaveTest`, `CullTunablesTest` 75-80, `OldPortalRule`.
- Keep `PortalBfs.kt`: POV Previews uses it (`src/pov/PovCull.kt` 177-182, 237).

**Terrain MDI, if removed**
- `src/aeterna/terrain/`: `TerrainMdiRenderer`, `TerrainMdiEncoding`, `TerrainMdiPipelines`, `TerrainMdiValidation`, `TerrainRegionTable`, `TerrainIndirectBatch`.
- `src/aeterna/mixin/SodiumTerrainMdiMixin.java` 61-102 and 135-153, plus `SodiumIndirectBatchMixin`, `TerrainMdiPipelineCacheMixin`, `SodiumBatchCommandsAccessor`, and `AeternaMixinPlugin.java` 52-54.
- `aeterna.mixins.json` 143, 149, 153, 162.
- `src/render/terrain/TerrainDraw.kt` 41-43.
- Tests: `TerrainMdiTest`, `TerrainMdiShaderTest`.
- Keep `TerrainGpuTimer` and the old-path counters.
- If MDI is kept: the copy encoding (`TerrainDraw.kt` 43) and the stamping in `TerrainMdiRenderer.java` 153-185 go once GPU-built commands land.

**Skull light**
- `src/aeterna/mixin/LightSectionSwapMixin.java` 38-44.
- `src/aeterna/residency/BlockEntityFilter.java` 354, 362-367.
- `SkullLightEventTest` 70-109.
