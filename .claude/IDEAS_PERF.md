# IDEAS_PERF — performance ideas from the 2026-12-10 dumps (Agent P)

Dumps: `aeterna-prof-1210-085521` (Hub, 120 s), `-085842` (dungeon, 180 s), `-090154` (A/B, 150 s, dungeon). Baselines: `-1209-231850`, `-1208-172616`, `-1208-174745`. JFR numbers are render-thread µs/frame from rebased TSVs (calibration k = 0.4845 DC / 0.4955 Hub, spread ≤ 6.1 %). "inc" = inclusive, "self" = leaf. DC = dungeon context, HUB = Hub context.

## Executive summary

1. Hub averages 0.797 ms/frame (p99 2.29 ms, 1 % low ≈ 437 fps). The dungeon averages 0.531 ms (p99 1.56 ms, ≈ 641 fps). The A/B run averages 0.623 ms. Every context is CPU-bound: the GPU takes about 0.215 ms/frame and there is 1 queue submit per frame.
2. The render thread allocates 247 MB/s in Hub, 199 MB/s in the dungeon and 289 MB/s in the A/B run. ZGC pauses are 0 ms, so allocation costs CPU and memory bandwidth, not stalls.
3. Nothing regressed in the dungeon. The cost per entity fell 11–15 % against 1209; the totals rose because there were more entities (26.6 against 17.6 refreshes/frame). Hub got faster than 1209 (1.069 → 0.797 ms).
4. The largest new cost that can be removed: translucent-sorted entity models (player skulls, player skins) skip instancing and go through vanilla compile plus a per-frame quad sort. They are 32 % of all model submits. They cost about 42 µs/frame in Hub and 20 µs in the dungeon (P01).
5. Hub-only costs: display entities have no state reuse (26.8 µs/frame, about 10 MB/s). Text displays go through vanilla text (13 µs plus 12 MB/s). Skull skin-cache lookups take 15.3 µs/frame (P03, P05, P06).
6. Mid-sized costs: retained-text rescans per phase (about 10 µs Hub), team and attribute map lookups (about 12 µs Hub), memoized RenderType lookups, and Debugify's armor-stand light at submit (6 µs Hub).
7. Third-party costs: Polydium's MemoryStack owner miss (4.5–7.4 µs), Polydium ZyxRotation's `determineProperties` (6.7 µs Hub), MoreCulling's per-face CallbackInfoReturnable (14.6 MB/s on chunk builders) and MoreCulling's sign strings (7 MB/s Hub).
8. In the A/B run only Room PVS (−74 µs) and Hide Unseen Rooms (−59 µs) are significant on frame time. Per-Frame HUD Keys costs 35 µs, which R3R4 recovers. Cached Tab List adds 11.5 µs of hudKeys, by an unknown mechanism.
9. Tooling bug: JfrAgg's time base was shifted 75 s and 87 s in two dumps, so 40.8 % of samples were unmapped and the rest were credited to the wrong context. Every number here comes from TSVs I rebased.
10. This report has 75 ideas (63 P, 1 L, 11 T), ranked at the end. The top 10 overlap; together they are worth an estimated 85–115 µs/frame in Hub (11–14 %) and 23–35 µs in the dungeon (4–7 %).

## 1. Triage

### 1.1 Headline numbers

| Dump | frames | avg ms | p50 | p95 | p99 | p99.9 | max | ≥2 ms | alloc MB/s | GPU ms (ctx avg) |
|---|---|---|---|---|---|---|---|---|---|---|
| 1210-085521 Hub | 150,362 | 0.797 | 0.72 | 1.55 | 2.29 | 3.26 | 17.73 | 1.75 % | 246.9 (204.8 KB/frame) | 0.216 |
| 1210-085842 DC | 338,864 | 0.531 | 0.48 | 0.92 | 1.56 | 2.85 | 130.46 | 0.46 % | 199.4 (104.1 KB/frame) | 0.215 |
| 1210-090154 A/B | 240,837 | 0.623 | 0.60 | 1.02 | 1.64 | 2.61 | 30.23 | 0.47 % | 289.4 | 0.225 |
| 1209-231850 | 276,550 | 0.65 | 0.49 | 1.78 | 2.43 | 3.70 | 29.81 | 2.55 % | 227.9 | — |
| 1208-172616 | 403,744 | 0.45 | 0.35 | 0.87 | 1.64 | 2.84 | 28.02 | 0.59 % | 225.9 | — |
| 1208-174745 | 380,231 | 0.47 | 0.37 | 0.92 | 1.99 | 3.83 | 23.11 | 0.99 % | 186.6 | — |

- By context: none|Hub 0.80 ms (1208: 0.73/0.75, 1209: 1.069). none|DC 0.53 (1208: 0.409/0.44, 1209: 0.508). AdmClickGui|DC 0.646 (231 KB/frame). InventoryScreen|Hub 1.087 (272 KB/frame). ContainerScreen|Hub 0.86.
- CPU against GPU: GPU 0.215 ms against frames of 0.53–0.80 ms. `gpuRing.submitsPerFrame` = 1.0 in all three dumps, so no GPU figure needs correcting. GPU savings do not raise FPS here.
- GPU passes (gpuAvgUs / cpuSubmitUs / draws per frame): Hub "Main" TERRAIN_SOLID 121.4/102.0/646.5, ENTITIES 12.1, GUI_HUD_BLIT 31.1, SWAPCHAIN_BLIT 48.0 (22 % of GPU). DC Main 110.9/64.3/336.4, GUI_HUD_BLIT 37.1, SWAPCHAIN_BLIT 48.1.
- cpuPhasesAvgMs, Hub / DC: extractWorld 0.196/0.104, worldSubmit 0.431/0.252, hudCapture 0.019/0.024, guiRender 0.021/0.023, presentWait 0.015/0.038, tick 0.019/0.012.
- framePhases, avg µs (alloc KB/frame), Hub / DC: rFeaturePrepare 179.1 (53.9) / 88.7 (29.2); xEntities 134.8 (15.9) / 60.3 (3.0); rSubmitFeatures 91.4 (47.3) / 39.2 (15.5); rExecTranslucent 56.9 / 25.8; extractGui 31.6 / 32.0; xTerrainSetup 24.7 / 17.8; guiRender 20.9 / 23.4; rTerrainDraw 13.8 / 12.4; hudKeys 13.7 / 14.7.
- JFR render-thread buckets (µs/frame), DC / Hub: featurePrepare 94.7/182.2, entitySubmit 39.3/87.5, entityExtract 36.7/69.0, entityCull 34.7/73.0, hud 24.4/20.0, featureExecute 23.1/45.4, terrain 21.8/33.5, guiRender 13.4/–, worldOverlays 12.3/6.5, clientTick 11.6/20.6, other 46.2/55.0. Totals: 379.3 / 645.0.
- 1 % lows: in the dungeon, tick frames are about 1.06 % of frames and `Minecraft.tick` costs about 1.1 ms per tick (11.6 µs/frame). So the 1 % low is mostly the client-tick cost, and every µs cut from tick handlers moves the 1 % low.

### 1.2 Worst frames (§6 checklist)

| Class | Frames (dump:frame ms) | Signature | Covered by |
|---|---|---|---|
| World swap | Hub 28145 17.7, 38438 13.7; DC 127311 21.0, 238793 16.6; A/B 9303, 126170 | draws 0; packets phase 19.5–27.4 ms; `Login` 7.3–12.1 ms; about 21 MB allocated | P57, P58, T06 |
| Swap, next frame | Hub 28144 9.3, 38437 6.9; DC 238792 7.1; A/B 9302 7.5, 126169 7.0 | `UpdateTags` 2.5–3.4 ms; unaccounted 5.8–8.2 ms; 6.5–6.8 MB | P58, T06 |
| Pack Disabler reload | DC 251530 130.5, 134780 129.8; then 73.8/70.4; 16.8/15.9; about 6 × 27–32 ms | `tasks` 129 ms, 16 VMA creates, 48.9 MB; HUD rebuild; then frames with 25–30 ms "unaccounted" | P61, T06 |
| rFeaturePrepare first use | A/B 208442 30.2 (26.25 ms prepare), 218549 10.0; Hub 133255 6.7, 9034 5.4 | 1.37 MB alloc; `meshBuildUsMax` is only 0.95 ms, so mesh builds are not the cause | T06 |
| rSubmitEntities | A/B 146346 9.7 (6.85), 6884 5.9 (5.53) | — | T06 |
| rTerrainDraw | A/B 18271 11.5 (11.22) | — | T06 |
| rExecTranslucent | DC 193783 7.5 (6.83) | — | T06 |
| guiRender / extract (screens) | Hub 2674 6.3 (InventoryScreen 5.30), 34364 5.7, 3873 extract 9.35; A/B 224157 6.3 | sub-phases do not add up | T07 |
| Tick | Hub 147569 7.36, 23849 4.08, 2496 4.08 (→Inventory), 866 3.52; DC 11644 9.59; A/B 207473 6.72, 112027 5.19 (→Chat), 1647 4.61 (→Chat) | opening chat or the inventory costs 3.5–5 ms of tick | T07 |
| Packet | Hub 59309 `TakeItemEntity` 3.75 ms; A/B 208431 `BlockEvent` 4.91 ms (924 KB); DC 11643 `SectionBlocksUpdate` 1.20 ms (257 packets, 6.67 ms) | — | T11 |
| Present blit | A/B 138341 18.2 (`blitMs` 17.72, 0 vkSubmits, 0 swapchain recreates) | cause unknown | T06 |
| HUD capture renderer recreated | A/B 6378 (extractGui 3.97 ms, 15 PiP-UBO VMA creates), 95377 (2.66) | HUD caching toggled by the A/B harness | P62 |
| Profiler flush | every second: average 311–482 µs, max 4.26 ms (Hub) | profiler `flushWindowLine` | T02 |

### 1.3 Allocation and GC

- ZGC: Hub ran 5 cycles taking 1.47 s of concurrent time; DC ran 7 cycles taking 2.41 s. Pauses were 0, allocation stalls 0, safepoint sync 0, and the heap peaked at about 7.8 GB.
- Biggest render-thread sites in DC (total 37.6 GB/180 s): equipment `ModelFeatureRenderer$Submit` 1.06 GB; `ReferenceArrayList$1` iterators 1.01 GB; `StagedVertexBuffer$Draw.append` Object[] 813 MB; Polydium `writeThroughPersistentView` DirectByteBuffer 780 MB; Polydium radix-sort int[] about 1.26 GB; our `aeterna$prepare` Object[] 498 MB plus its Operation lambda 349 MB; `getModelViewMatrixCopy` Matrix4f 490 MB; BufferBuilder plus VertexFormatElement[] about 1.5 GB; MeshData objects about 930 MB; LocalRefImpl in `FrontendRenderPass.setUniform` 229 MB; Debugify `BlockPos.offset` 217 MB.
- Hub extras: text submits (Matrix4f 858 MB, TextFeatureRenderer$Submit 412 MB, Content$Text 262 MB); display-entity render states about 1.16 GB; MoreCulling sign strings about 836 MB; light `MapEntry` 279 MB; Sodium shouldRender lambda 248 MB; StandingSignRenderState 213 MB.
- Off the render thread (DC 7.3 GB): MoreCulling CallbackInfoReturnable on the Chunk Render Task Executor 2.62 GB (35.8 %); Sodium async cull long[] 286 MB; ADR upload int[]/char[]/byte[] about 480 MB; Netty `DataResult$Success` 186 MB.

### 1.4 Threads and driver

- CPU as % of one core, Hub / DC / A/B: Render 94.4/90.7/93.1; Sodium Async Cull 18.0/18.9/22.0; Polydium Present 15.5/19.8/18.9; chunk builders 11.7/6.7/5.7; ADR upload –/2.19/2.7; ec-waterboard-backup –/–/4.71 (7.06 s CPU); ec-waterboard-planner –/–/1.32.
- Driver: 1 queue submit/frame (3 command buffers). Polydium worker presents cost about 92–100 µs each. Inline presents on the render thread: Hub 1,664 and DC 13,312 at about 100–108 µs each, which is 3.9 µs/frame in DC. semWait is 37.5 µs/frame in DC (0.28 waits × 133 µs).
- Render-thread parks: Polydium `drainBeforeSuboptimal` 20.7 ms over 10 events (max 2.16 ms); `ChunkBuildLatch` 14.9 ms (planned lane); `PathPackResources.listPath` 2.8 ms.

### 1.5 Regressions against 1209-231850 and 1208

| µs/frame | 1208 base | 1209 | 1210 | per refresh 1209 → 1210 |
|---|---|---|---|---|
| DC total (JFR) | 227.98 | 333.50 | 379.34 | — |
| featurePrepare | 41.64 | 70.37 | 94.72 | 4.00 → 3.56 (−11 %) |
| entityExtract | 16.59 | 27.93 | 36.70 | 1.59 → 1.38 (−13 %) |
| entitySubmit | 9.71 | 30.76 | 39.32 | 1.75 → 1.48 (−15 %) |
| hud | 10.60 | 27.47 | 24.39 | — |
| terrain | 16.01 | 24.42 | 21.83 | — |

The entity-state refreshes per frame (a proxy for visible entities) were 17.6 in 1209 and 26.6 in 1210. Normalized per refresh, every entity bucket got cheaper, so the DC increase is workload, not code. Hub: average 1.069 → 0.797 ms against 1209; its JFR total 597.5 → 645.0 µs mixes in the 1208 baselines. Against 1208, DC is +151 µs/frame, almost all entity work; it appears from 1209 on, and I did not compare 1208's entity counts, so that step is not split into code and workload.

### 1.6 A/B run 1210-090154 (`tools/prof/ab_report.py`)

- Design: 150 s, 500 ms blocks, 150 ms settle, pOn 0.5, 86 factors, 231 usable blocks (DC 220, SCREEN 11). dof is 106 in game and 139 in the refit. On frameUs the SE is about 21–56 µs, so effects under about 60 µs cannot be resolved.
- Significant on frameUs (|t| ≥ 3): Room PVS −74.2 ± 21.0 µs (t −3.51). Hide Unseen Rooms −59.3 ± 24.2 (t −3.14). Both are default ON and correct.
- Significant on components (68 of 4,042 tests flagged; about 13.6 expected by chance):
  - HUD Caching: guiRender −110.3, extractGui −94.8, allocKB −117; GUI_HUD_BLIT GPU +8.8.
  - Tiled HUD Blit: GUI_HUD_BLIT −12.4 (t −23), gpuUs −30.4.
  - Per-Frame HUD Keys: hudCapture +36.2, hudKeys +35.6, extractGui +34.8 (t 13).
  - Vignette Tick Cache: hudCapture −11.4, hudKeys −10.6, extractGui −13.2.
  - Cached Tab List: hudKeys +11.5, hudCapture +11.5 (t 3.75).
  - Room PVS: gpuUs −24.4, extractWorld −26.8, draws −151, p99 −212.
  - Event-Driven Doorways: extractWorld −22.9, p99 −211, tickUs −2.55.
  - Instanced Entity Models: rExecSolid +14.2, draws +282 (frame +62.5 ± 54, not significant).
  - Retained Items: rExecSolid −11.0.
  - Draw From Sodium's Buffer: rTerrainDraw −3.2.
  - Hotbar Versioning: hudKeys −16.8.
  - Skip Empty Mod HUD Layer: draws −225.
  - Retained Enchant Glint: gpuUs +23.6.
  - Three flags have no mechanism and are probably aliasing or chance (max correlation between factors 0.386): Zero-Alloc HUD Frame on xTerrainSetup +16.3, Skip Off-Screen on GUI_HUD_BLIT +1.2, Tiled HUD Blit on xTerrainSetup −22.9.
- Skipped (71), with the harness's reasons: DEFAULT_OFF (shadows and verifiers that do not ship), EVENT_ONLY (act at world swaps, reloads, chat lines or run boundaries), DEBUG (timers), UI (visible choices), UNSAFE (Lean HUD Memory reallocates every HUD texture) and HIDDEN (Switched On).
- Measured-faster state differs from the default:
  - Per-Frame HUD Keys: OFF is 35 µs faster, but OFF adds up to a tick of HUD latency, so it must stay ON. R3R4 HudSignal is the real fix, and this run measures the budget it recovers.
  - Cached Tab List: OFF is 11.5 µs faster in hudKeys. `HudWaveStats.tabLayer` is only read in `RetainedHudCache.extractTabList` (RetainedHudCache.java:1967), which runs only while the tab list is shown, so the mechanism is unknown (T09).
  - Instanced Entity Models: OFF is faster in rExecSolid and draws only; the frame effect is not significant.
  - Retained Enchant Glint: OFF is 23.6 µs faster on GPU only, and the run is CPU-bound.
  - Pooled See-Through Submits (+1.6 µs rExecSeeThrough) and One Call Per Layer (+4.8 µs rExecSeeThrough, −9.1 µs guiRender): mixed results.
- Cross-check failure: the in-game fit has p = 125 and the offline refit p = 92, so 33 columns differ; effects disagree by up to 3.2 SE (instanced_entity_models) and t by up to 4.97 (hud_caching). The report cannot reproduce the in-game regression (T05).

### 1.7 Tooling caveat: JFR time base (T01)

`tools/prof/jfrtool/JfrAgg.java:68` computes `sec = (start − minTs)/1000`, with `minTs` = the earliest start of any event (lines 10, 31–39). In 085842 and 090154 one event started 75 s and 87 s before the recording. TSV seconds therefore began at 75 and 87, `[PROF][COVERAGE] unmappedPct=40.78`, and the mapped 60 % were credited to the windows (contexts) 75–87 s later. Check: after rebasing, `handleLogin` samples fall at seconds 72 and 130 against login events at tMs 72172 and 129560, and the reload samples fall at 75–76 and 134–135 against the Pack Disabler frames; unmapped drops to 0.83 %. Every JFR number in this report uses rebased TSVs in my scratch folder.

## 2. Ideas

Each entry gives: evidence (dump and number), player-visible effect, estimated gain and how it was estimated, end architecture, contract check, risks, and cost (S/M/L). µs/frame figures are JFR render-thread inclusive times unless marked otherwise. "Verified" means read in the repo at the cited line or checked with javap on `minecraft-client.jar` or the mod jar. FPS conversions use Hub 0.797 ms (≈ 1255 fps) and DC 0.531 ms (≈ 1883 fps).

### 2.1 Entities and models

#### P01 — Instance translucent-sorted entity draws whose quad order cannot change pixels
- **Evidence:**
  - DC `entityInstancing.modelReasons`: `sorted` = 22,084,717 of 69.2 M model submits (32 %).
  - By model: `SkullModel` 10,019 instanced against 14,443,535 fallbacks (99.9 % fallback); `PlayerModel` has 7,715,710 fallbacks.
  - The fallback is `reasonFor` → `R_SORTED`, taken when the draw's BufferBuilder has quad sorting (RetainedModelEngine.java:1494, :1515–1516).
  - Cost of the fallback: vanilla compile `ModelPart.render` 23.09 µs Hub / 13.01 DC, which includes Sodium `EntityRenderer.renderCuboid` 13.76/7.66 and a MemoryStack push per cuboid. Per-frame quad sort `MeshData$SortState.writeSortedIndexBuffer` → Polydium radix/QuadSort plus `Arrays.sort` = 18.70 µs Hub / 7.45 DC (DualPivotQuicksort 8.31 Hub is inside it).
  - Polydium radix int[] allocations are about 7 MB/s in DC.
  - Player skulls use `PlayerSkinRenderCache.playerSkinRenderType` → `SkullBlockRenderer.getPlayerSkinRenderType` (javap); `RenderTypes` has `sortOnUpload()` on the entity-translucent builders (javap `RenderTypes`: five `sortOnUpload()` call sites).
- **Player-visible:** Hub −15 to −42 µs/frame (+25 to +70 fps). DC −8 to −20 µs (+30 to +75 fps). The 1 % lows move by about the same µs, because every frame draws these.
- **Gain (how):**
  - Upper bound: the measured fallback compile plus sort, removed entirely.
  - Lower bound: subtract the instanced cost of the same submits at the measured DC rate (`renderVanilla` 25.4 µs over 131.5 instanced submits/frame ≈ 0.19 µs/submit × 65 sorted submits/frame ≈ 12.6 µs).
  - Hub assumes the DC sorted share.
- **End architecture:** prove order invariance from data instead of sorting.
  1. At texture upload or resource reload, precompute an `alphaClass` per texture: BINARY when no texel alpha lies in [discard threshold, 254]. Read the threshold from the live entity-translucent fragment shader source, as `TwinShaders` already does for twins.
  2. In `reasonFor`, a sorted slot is order-invariant when `alphaClass == BINARY` ∧ submit color alpha = 255 ∧ the pipeline writes depth ∧ depth compare is LESS/LEQUAL.
  3. Such a submit is instanced. Its records draw before any vanilla-sorted quads of the same slot. Opaque-or-discarded fragments with depth write then give the same pixels in any order. Coincident quads keep submission order, which equals vanilla's stable sort on equal keys.
  4. Add counters: invariant, partialAlpha, alphaFromColor, and depthOff.
- **Contract:** Pixel-identical by construction; no packets. **Default:** on, after a run with the existing "Shadow Instanced Models" comparison.
- **Risks:**
  - Resource packs that change the entity shader's discard threshold: recompute at reload, otherwise deny.
  - Animated skin textures: evaluate each frame of the animation.
  - Polydium's sort hooks (`polydium$sortShared`) still run for the vanilla remainder.
  - Verify with javap that `RenderPipelines` entity-translucent has depth write on before enabling.
- **Cost:** M.

#### P02 — Exact quad-order instancing for genuinely order-dependent sorted draws
- **Evidence:** This is the remainder of P01's 22.08 M sorted submits, the textures with partial alpha. Their share is unmeasured, and P01's `partialAlpha` counter measures it.
- **Player-visible:** the rest of P01's range.
- **Gain:** the P01 upper bound minus P01's realized part.
- **End architecture:**
  1. Keep the baked part meshes and instance records.
  2. Per frame, compute one sort key per quad as camera distance of `pose × localCentroid` (the local centroid is precomputed at bake), sort stably, and emit an index list of (record, quad).
  3. A vertex-pulling twin draws it in one call.
  - This reproduces vanilla's per-quad order exactly, without writing vertices. It builds on R1R2's vertex-pulling phase.
- **Contract:** exact (same stable order, same vertices). **Default:** on, after a shadow comparison.
- **Risks:** this needs vertex pulling; shaders from packs.
- **Cost:** L.

#### P03 — Display entities: retained render state (input-gated)
- **Evidence (Hub):**
  - `DisplayRenderer` 26.84 µs/frame inclusive: `ItemDisplayRenderer.extractRenderState` 13.33 (`ItemModelResolver.updateForNonLiving` 11.58; `PlayerHeadSpecialRenderer.extractArgument` → `PlayerSkinRenderCache` 4.2), `DisplayRenderer.submit` 8.97, TextDisplay extract 2.83.
  - Allocations: ItemDisplayEntityRenderState 480 MB, ItemStackRenderState 231 MB, TextDisplayEntityRenderState 254 MB, LayerRenderState Matrix4f 198 MB over 120 s (9.7 MB/s). All are from `DisplayRenderer$ItemDisplayRenderer.createRenderState` < Polydium `EntityStateReuse.create:67` (javap: offset 100 calls `createRenderState` again).
  - `RenderStateCache` reuses only `LivingEntity` states plus armor-stand and Interaction holograms (RenderStateCache.java:658, :700).
  - DC: 0.16 µs.
- **Player-visible:** Hub −12 to −15 µs/frame (+20 to +25 fps); 9.7 MB/s less allocation.
- **Gain:** Extract (13.3 + 2.8) minus the fields that must still be refreshed every frame (about 2 µs, an estimate).
- **End architecture:**
  1. Extend `RenderStateCache` entries to `Display` entities.
  2. The state is a function of: synced data version (the existing `dataVersion`), interpolation in progress (refresh every frame while `interpolationDuration` is active), item stack identity and component version (ItemModelMemo key), light (B2 light epoch), and camera fields (`cameraYRot`/`cameraXRot`, written every frame and cheap).
  3. Reuse the state object; skip `updateForNonLiving` when the stack key is unchanged.
- **Contract:** Exact (same function of the same inputs). **Default:** on, with the existing shadow-compare pattern.
- **Risks:** Polydium `EntityStateReuse` and `EtfStateReuse` hold the same states. Billboard modes read the camera, so those fields must stay per frame.
- **Cost:** M.

#### P04 — ItemModelMemo for `updateForNonLiving`
- **Evidence:**
  - `ItemModelResolver.updateForNonLiving(ItemStackRenderState, ItemStack, ItemDisplayContext, Entity)` (javap) costs 11.96 µs/frame in Hub and 0.22 in DC.
  - `ItemModelMemo` and `ItemAppearanceCache` cover `updateForLiving` and GUI `updateForTopItem` only (ItemModelMemo.java:254–262; ItemAppearanceCache.java:98, :181; no hook for non-living).
  - Other callers: ItemEntity, item frames, item displays.
- **Player-visible:** Hub up to −10 µs/frame without P03; on top of P03 it helps the changed-input case and dropped items.
- **Gain:** The measured inclusive time minus a memo hit cost (about 1 µs, from GUI memo hit rates).
- **End architecture:** Add a `@WrapOperation` at each `updateForNonLiving` call site (the item display, ItemEntity and item frame renderers), or one `@Inject(HEAD, cancellable)` on the method. Route it through `ItemModelMemo` with the existing "function of the stack alone" predicate (`ItemAppearanceCache`, line 181). Model inputs that depend on the entity (for example the `time` or `compass` properties) are excluded by that predicate.
- **Contract:** Exact. **Default:** on.
- **Risks:** Properties that depend on the entity must be denied by the predicate, as they already are for living entities.
- **Cost:** S.

#### P05 — Memoize skull render info by profile identity
- **Evidence:**
  - `PlayerSkinRenderCache.lookup/getOrDefault` costs 15.34 µs/frame in Hub: `CustomHeadLayer.resolveSkullRenderType` 10.37, `PlayerHeadSpecialRenderer` 4.50, `SkullBlockRenderer` 0.3. It costs 4.22 in DC.
  - javap: a Guava `LoadingCache` with `expireAfterAccess(Duration.ofMinutes(5))` keyed by `ResolvableProfile`. `getOrDefault` → `lookup` → `getUnchecked` → `CompletableFuture.getNow`. While the skin is still loading, a second `defaultSkinCache.getUnchecked` runs.
  - The lookup runs at submit for every headed entity and every head item, every frame.
- **Player-visible:** Hub −13 µs/frame (+20 fps); DC −3.5 µs.
- **Gain:** The measured inclusive time minus one field read plus `getNow` per head.
- **End architecture:**
  1. Keep an identity map `ResolvableProfile` → {future, resolved RenderInfo}, filled from `lookup`.
  2. On a hit, use the future directly: `getNow` while loading, a constant RenderInfo once done.
  3. Keep Guava's access recency exact enough: each memo entry touches `renderInfoCache.getIfPresent` at most once per `skullCacheTouchMs` (new tunable, default 1000 ms, shown on the overlay). Eviction can then shift by at most 1 s on a 300 s window, and only for heads that were not drawn.
  4. Clear the map at world swap and resource reload.
- **Contract:** Exact for everything drawn. **Default:** on.
- **Risks:** The touch interval is a new constant (tunable plus overlay). Other mods that replace `PlayerSkinRenderCache`.
- **Cost:** S.

#### P06 — Text displays through RetainedTextEngine
- **Evidence (Hub):**
  - `TextFeatureRenderer.buildGroup` → our replay → `NameTagReplay.tryVisit` 13.09 µs/frame; `DisplayRenderer$TextDisplayRenderer.submit` 3.49.
  - Allocations: `Matrix4f @ SubmitNodeCollection.submitTextPart:198` 858 MB (7.15 MB/s), `TextFeatureRenderer$Submit` 412 MB (3.44 MB/s), `Content$Text @ submitText:189 < TextDisplayRenderer.submitInner:296` 262 MB (2.18 MB/s).
  - Name tags already go to `RetainedTextEngine` (`nameTagsItems.tagDrawn` 34 M); text displays do not.
- **Player-visible:** Hub −10 to −14 µs/frame (+16 to +22 fps) and about 12.8 MB/s less allocation.
- **Gain:** Replay and submit cost (16.6 µs) minus a retained draw (about 2–3 µs at name-tag rates).
- **End architecture:**
  1. Hook `DisplayRenderer$TextDisplayRenderer.submitInner`. Lay the text out with `TextLayoutCache`, keyed on the synced text component, line width, background, alpha, shadow, see-through and alignment.
  2. Queue a `RetainedTextEngine` mesh with the pose from the display transformation and billboard.
  3. Use the same Slice and pipeline path as name tags. Text displays inherit retirement and ordering from P07 and P08.
- **Contract:** Exact, with the same glyph quads and pipelines as vanilla through the twin path. **Default:** on, after shadow comparison (the name-tag shadow already exists).
- **Risks:** The text display background color, see-through and text-opacity flags must map exactly onto the Slice (verify with javap on `DisplayRenderer$TextDisplayRenderer.submitInner`).
- **Cost:** M.

#### P07 — Retained text: event-driven retirement and texture resolution
- **Evidence:**
  - Hub `RetainedTextEngine` costs 26.13 µs/frame. `Mesh.isRetired` takes 5.43 (389 self samples); it loops over slices checking `alloc.isClosed()` (RetainedTextEngine.java:137).
  - It is called for every frame item in each `flush` (:475), and `flush` runs twice per phase (:458–466).
  - `GpuTextures.resolve` runs for every slice every frame in `prepareFrame` (:449–455): 172 Hub samples ≈ 2.4 µs.
  - DC total for the engine: 4.07 µs.
- **Player-visible:** Hub −7 µs/frame (+11 fps); DC −1 µs.
- **Gain:** Measured `isRetired` time plus `resolve` time.
- **End architecture:**
  1. The allocator that closes a slice notifies its Mesh (`retire()` already exists), so `isRetired` becomes a field read.
  2. `GpuTextures` publishes a texture epoch, bumped on register, release and reload. Each Slice caches its resolved view and re-resolves only when the epoch changes.
  3. Keep `staleAtDraw` as a tripwire counter.
- **Contract:** Exact. **Default:** on.
- **Risks:** A missed close notification would draw a freed slice. Keep the `isClosed` check as a debug shadow every N frames (tunable).
- **Cost:** S.

#### P08 — Retained text: one ordering pass per frame
- **Evidence:**
  - Hub `StableSort.sort` costs 6.90 µs/frame (`merge` 3.00, `insertion` 2.48).
  - `FRAME_SORT` sorts once in `prepareFrame` (:449). `PASS_SORT.sort(PASS, GROUP_ORDER)` sorts again in every `flush` (:494), which is 2 × the number of phases per frame, each after re-filtering all frame items (:472–491).
- **Player-visible:** Hub −3 to −4 µs/frame.
- **Gain:** The sort cost minus one sort per frame.
- **End architecture:** In `prepareFrame`, after `FRAME_SORT`, build the per-(phase, background/foreground) `SliceDraw` lists once and sort each by `GROUP_ORDER`, so `flush` only iterates. The sort is stable and the input is identical, so the draw sequence is identical.
- **Contract:** Exact (same order). **Default:** on.
- **Risks:** `frameUseOit` and `stage` changing between phases: build the lists per stage.
- **Cost:** S.

#### P09 — Retained text: bind the instance stream once per pass
- **Evidence:**
  - `pass.setVertexBuffer(1, instances)` runs for every draw (RetainedTextEngine.java:508), and slot 1 is never deduplicated (GpuPassState only deduplicates slot 0).
  - Hub: `FrontendRenderPass.setVertexBuffer` 2.37 µs/frame. `LocalLongRefImpl @ VulkanRenderPass.setVertexBuffer:164 < FrontendRenderPass.setVertexBuffer:204 < RetainedTextEngine.flush:508` 540 MB plus `LocalRefImpl` 284 MB over 120 s (6.9 MB/s).
  - The MixinExtras ref objects come from Polydium's `MixinVulkanBindSkip`, which is the only mixin on `VulkanRenderPass.setVertexBuffer` in the loaded configs (it uses `@Local MemoryStack/long`). How it allocates is unverified.
- **Player-visible:** Hub −2 µs/frame and 6.9 MB/s less allocation.
- **Gain:** The measured bind time.
- **End architecture:** Add slot-1 deduplication to `GpuPassState` (`bindInstanceBuffer`), invalidated at pass begin. This is superseded by R1R2's name-tag multi-draw when that lands; until then it is a correct deduplication of redundant state, not a band-aid.
- **Contract:** Exact. Vulkan vertex bindings persist across pipeline binds; verify FrontendRenderPass does not reset slot 1 on `setPipeline`. **Default:** on.
- **Risks:** Backend binding-reset semantics.
- **Cost:** S.

#### P10 — `isInvisibleTo`: test `isInvisible()` first for visible entities
- **Evidence:**
  - javap `Entity#isInvisibleTo(Player)`: spectator check, then `getTeam()` (offset 10), then `player.getTeam()` (offset 23), then `isInvisible()` (offset 40). The result is false whenever `isInvisible()` is false, but both scoreboard lookups run first.
  - Callers: `LivingEntityRenderer.shouldShowName` (wrapped) 1.45 µs/frame Hub, `LivingEntityRenderer.extractRenderState` 0.5, DC 1.68 in total.
- **Player-visible:** −1.5 to −2 µs/frame.
- **Gain:** The measured time on paths for visible entities.
- **End architecture:** Add a `@WrapOperation` on the `Entity.isInvisibleTo` calls in `LivingEntityRenderer.extractRenderState` and `shouldShowName`: `e.isInvisible() && original.call(e, p)`. Our own call at SpatialVisibilityCache.java:475 handles invisible stands only, and P11 covers it.
- **Contract:** Exact; `getTeam` has no side effects. **Default:** on.
- **Risks:** None. If P11 lands, this becomes nearly free anyway.
- **Cost:** S.

#### P11 — Per-entity team memo with a scoreboard team epoch
- **Evidence:**
  - `Entity.getTeam` costs 8.67 µs/frame Hub and 2.40 DC (`Scoreboard.getPlayersTeam` → `Object2ObjectOpenHashMap.get` by scoreboard name).
  - Callers: `SpatialVisibilityCache.tryFastVisibility` → `isInvisibleTo` 5.99 Hub (SpatialVisibilityCache.java:475, for invisible armor stands, about 300 per frame); `RenderStateCache.poseNameTagsDue` 0.89 (RenderStateCache.java:496); `shouldShowName` 0.34.
- **Player-visible:** Hub −7 µs/frame (+11 fps); DC −2 µs.
- **Gain:** The measured inclusive time minus two field reads.
- **End architecture:**
  1. A global `teamEpoch` is bumped by `Scoreboard.addPlayerToTeam`, `removePlayerFromTeam`, `addPlayerTeam` and `removePlayerTeam`, by team option changes (`onTeamChanged`), and by scoreboard replacement at world swap.
  2. `Entity.getTeam()` reads the (epoch, team) pair cached on the entity's CacheHolder.
  3. The planned "event-maintained never-drawn flags" use the same epoch as their team input.
- **Contract:** Exact. **Default:** on.
- **Risks:** Every mutation path of the client scoreboard must bump the epoch; add a shadow check (a real lookup every N frames, tunable).
- **Cost:** S–M.

#### P12 — Attribute version for name-tag ranges and scale
- **Evidence:**
  - `AttributeMap.getValue` costs 6.38 µs/frame Hub and 4.07 DC.
  - `poseNameTagsDue` reads `NAME_TAG_DISTANCE` and `BELOW_NAME_DISTANCE` for every entity every frame (RenderStateCache.java:490–491; also :740–741): 3.77 Hub / 1.93 DC.
  - `LivingEntity.getScale` in vanilla extract costs 1.37 Hub / 0.98 DC.
- **Player-visible:** Hub −5 µs/frame; DC −3 µs.
- **Gain:** The measured lookups minus cached reads.
- **End architecture:** Add a per-entity attribute version, bumped by `AttributeInstance.setDirty` and by `AttributeMap` instance creation (verify both targets with javap). Each Entry caches name range, score range and scale, keyed by that version.
- **Contract:** Exact. **Default:** on.
- **Risks:** An attribute changed without passing through `setDirty` (verify the dirty paths).
- **Cost:** S.

#### P13 — Equipment layer textures and render types precomputed at reload
- **Evidence:**
  - javap `EquipmentLayerRenderer.renderLayers` (11-argument overload): offset 167 allocates `new LayerTextureKey(layerType, layer)`, then `layerTextureLookup.apply` (a `Util.memoize` ConcurrentHashMap), then `RenderTypes.armorCutoutNoCull` or `armorCutoutNoCullGlint` (another memoized ConcurrentHashMap), for every layer of every armor piece every frame.
  - DC `ConcurrentHashMap.computeIfAbsent` from equipment: 1.15 + 1.01 µs/frame. `LayerTextureKey` allocation: 282 MB/180 s (1.6 MB/s). Hub `Util$10/$11.apply` total: 5.84 µs.
- **Player-visible:** DC −2.5 µs/frame, Hub about −3.5 µs; 1.6 MB/s less allocation.
- **Gain:** The measured lookups.
- **End architecture:**
  1. At the end of the equipment asset reload, build an identity table `EquipmentClientInfo.Layer` → {Identifier per LayerType, RenderType, glint RenderType}. Trim keys are handled the same way.
  2. Add `@WrapOperation` on the `Function.apply` and `RenderTypes.armorCutoutNoCull*` calls in `renderLayers` to read the table.
  3. Fall back to the original call on a miss, and count misses.
- **Contract:** Exact; these are pure memoized functions. **Default:** on.
- **Risks:** Dyeable layers use `usePlayerTexture` and dye color, and they stay on the original path. Fabric's armor render API.
- **Cost:** S.

#### P14 — Cache RenderType factory results by Identifier identity
- **Evidence:**
  - javap `Util$11` (memoize for a BiFunction): `Pair.of(a, b)` plus `computeIfAbsent` with a capturing lambda on every call.
  - DC `ConcurrentHashMap.computeIfAbsent` through `Util$11.apply` < `RenderTypes.entityTranslucent` 0.75 µs/frame, `entityCutoutZOffset` 0.12, `entitySolid` 0.10, `CustomHeadLayer` 0.33.
  - The Pair and lambda allocation rate is unmeasured: it is not in the top-40 sites.
- **Player-visible:** about −1.3 µs/frame in DC and about −2.3 µs in Hub.
- **End architecture:** A duck field on `Identifier` holds a small array of RenderTypes indexed by factory id (entityTranslucent with and without outline, entitySolid, and so on). It is filled on first call through the original memoized function and cleared at resource reload.
- **Contract:** Exact (same instance as the memoized function returns). **Default:** on.
- **Risks:** Identifiers built per call, which are not interned, still miss but stay correct. Count `identityMisses`.
- **Cost:** S.

#### P15 — Per-entity renderer memo
- **Evidence:**
  - `EntityRenderDispatcher.aeterna$getFastRenderer` costs 9.12 µs/frame in Hub and 3.88 in DC. `getSkin` is 3.13 of the Hub figure; the rest is the EntityType-holder checks across several call sites per entity.
  - Avatars bypass the per-type cache and call `avatar.getSkin().model()` on every call (EntityRenderDispatcherMixin.java:88).
  - `EntityCullPredicate.rendererOf` has 653 Hub samples in the first-mod-frame list.
- **Player-visible:** Hub −5 µs/frame; DC −1.5 µs.
- **End architecture:** Store {renderer, dispatcher epoch} on the entity's CacheHolder. For avatars the key also includes the skin model, which changes only when P16's skin memo changes. Every caller (`fastRendererAccess`, `rendererOf`, `remember`) reads the field.
- **Contract:** Exact. **Default:** on.
- **Risks:** Renderer epoch bumps at resource reload are already present.
- **Cost:** S.

#### P16 — Avatar skin memo per PlayerInfo
- **Evidence:**
  - `PlayerInfo.getSkin` costs 4.52 µs/frame in Hub (`aeterna$getFastRenderer` 3.13, `AvatarRenderer.extractRenderState` 0.69, `AbstractClientPlayer.bo$getRenderer` 0.69) and `SkinManager` 2.17 in DC.
  - Each call runs the `SkinManager.createLookup` supplier → `CompletableFuture.getNow` → `reportJoin`.
  - `RenderStateCache` also calls `avatar.getSkin()` per entity per frame to validate (RenderStateCache.java:103).
- **Player-visible:** Hub −4 µs/frame; DC −2 µs.
- **End architecture:** Cache the resolved `PlayerSkin` on the `PlayerInfo` once the lookup future is done. Before that, call through. The skin is final once the future completes; verify with javap that `PlayerInfo`'s skin lookup is never replaced after creation.
- **Contract:** Exact. **Default:** on.
- **Risks:** Mods that swap skins at runtime (none loaded), which would need an invalidation hook.
- **Cost:** S.

#### P17 — Debugify MC-197260 armor-stand light: compute once per light epoch
- **Evidence:**
  - Debugify accounts for 5.95 µs/frame in Hub and 2.76 in DC. `LightEngine.getLightValue` < `ArmorStandRenderer.debugify$modifyLightCoords` < `LivingEntityRenderer.handler$debugify$fixLightLevel` < `LivingEntityRenderer.submit` takes 3.63 µs in Hub.
  - `BlockPos @ BlockPos.offset < debugify$modifyLightCoords:549`: 217 MB/180 s (1.2 MB/s, DC).
  - The classes are `dev/isxander/debugify/client/mixins/basic/mc197260/{ArmorStandRendererMixin, LivingEntityRendererMixin}`. The handler bodies are not javap'd.
  - Our armor-stand light cache (R1) does not help: Debugify samples light again at submit.
- **Player-visible:** Hub −5 µs/frame; DC −2.4 µs; 1.2 MB/s less allocation.
- **End architecture:**
  1. First check whether vanilla 26.3 still has MC-197260. If it is fixed, turning the fix off in Debugify's config is the correct removal.
  2. Otherwise, compute Debugify's corrected light in our extract path, at its own position, and only when the B2 light epoch or the stand's block position changes. Store it on the render state.
  3. A `@WrapMethod` on the Debugify handler at higher priority returns the stored value.
- **Contract:** Exact (same function, same inputs). **Default:** on.
- **Risks:** Wrapping another mod's mixin handler breaks when Debugify updates. Detect by signature and skip cleanly.
- **Cost:** S–M.

#### P18 — Sodium's entity visibility answered from a published visible-section bitset
- **Evidence:**
  - `EntityRenderer.shouldRender` costs 9.59 µs/frame in Hub and 3.16 in DC. Sodium `wrapMethod$sodium$preShouldRender` is 8.45 of it: `SodiumWorldRenderer.isEntityVisible` 5.22 → `RenderSectionManager.isBoxVisible` 2.46 → `SectionTree.isBoxVisible` 1.63, plus `shouldEntityAppearGlowing` 1.17.
  - Allocation: Sodium's `@WrapMethod` Operation lambda `EntityRenderer$$Lambda @ shouldRender:-1` is 248 MB/120 s (2.1 MB/s) in Hub.
  - Our SpatialVisibilityCache has already classified each entity against the same Sodium graph that frame.
- **Player-visible:** Hub −5 µs/frame; DC −2 µs.
- **End architecture:**
  1. After Sodium's graph search, publish once per frame a bitset of visible sections, keyed by Sodium's render-list section ids.
  2. A mixin on `SodiumWorldRenderer.isEntityVisible` answers by iterating the sections the box overlaps against the bitset, which is the same predicate as `SectionTree.isBoxVisible`.
  3. Better still, SVC records its verdict and the vanilla `shouldRender` path reads it.
- **Contract:** Exact (same predicate, same graph). **Default:** on, after a shadow check.
- **Risks:** Sodium internals (`SectionTree`). Polydium's `Frustum.wrapOperation$polydium$plainBoxTest`.
- **Cost:** M.

#### P19 — Allocation-free model and item prepare hook
- **Evidence:**
  - `ModelFeatureRendererMixin` wraps `prepareModel` with `@WrapMethod` and calls `original.call(submit)` (ModelFeatureRendererMixin.java:13, :41); `ItemFeatureRendererMixin.java:38` does the same.
  - DC allocations: `Object[] @ aeterna$prepare:541 < wrapMethod$…$aeterna$replay:517` 498 MB (2.77 MB/s) and `ModelFeatureRenderer$$Lambda @ prepareModel:-1 < buildGroup:23` 349 MB (1.94 MB/s). Hub: 2.9 + 2.1 MB/s.
- **Player-visible:** 4.7–5 MB/s less allocation, plus about 1–2 µs/frame of Operation dispatch (estimated at 61 submits/frame).
- **End architecture:** One `@Redirect` of the `prepareModel` INVOKE inside `ModelFeatureRenderer.buildGroup` (the only caller, per the JFR stack `buildGroup:23`; verify with javap). The static handler does capture and replay, or calls `renderer.prepareModel(submit)` directly. The same applies to the item renderer: redirect its `prepareMainSubmit` call (ItemFeatureRendererMixin.java:13, :38). No Operation and no varargs, and try/finally stays in our method.
- **Contract:** Exact. **Default:** on.
- **Risks:** `@Redirect` conflicts if another mod redirects the same call (none found in the loaded mixin configs).
- **Cost:** S.

#### P20 — Arm-pose item tag tests precomputed per Item
- **Evidence:** `TypedInstance.is` < `HumanoidMobRenderer.usesSpearPose` costs 0.74 + 0.31 + 0.20 µs/frame in DC (player, skeleton and zombie extract): a tag membership test per entity per frame.
- **Player-visible:** about −1.2 µs/frame in DC.
- **End architecture:** Keep a per-`Item` bitset of the tag tests vanilla extract uses (spear pose and others), rebuilt on tag reload and `UpdateTags`. Add `@WrapOperation` on the `is(TagKey)` call in `usesSpearPose`.
- **Contract:** Exact; tags change only at those events. **Default:** on.
- **Risks:** None found. R1R2's input-gated extract would skip whole extracts, but this still helps on refresh frames.
- **Cost:** S.

#### P21 — Resident instance records with dirty-range upload
- **Evidence:**
  - Hub first-mod-frame samples: `RetainedInstanceStream.writeRecord` 648 (≈ 8.9 µs/frame), `FencedRing.upload` 279 (≈ 3.8 µs).
  - Every frame rewrites every instance record (DC 47.6 M records = 140/frame), including static armor stands and skulls whose pose, light and tint are byte-identical frame to frame. The share of static records is unmeasured.
- **Player-visible:** Hub up to −10 µs/frame, scaling with the static share.
- **End architecture:**
  1. Records keep a persistent slot in a resident GPU buffer, not a per-frame ring.
  2. Write a record only when its 64-byte payload hash changes (count `unchangedRecords`).
  3. Draw commands reference resident slots.
  - Combine with R1R2's int staging: the staging writes only dirty records. Verify that R1R2 phase 3 does not already plan resident records.
- **Contract:** Exact (the same bytes reach the GPU). **Default:** on.
- **Risks:** GPU and CPU synchronization of resident slots (fences); slot fragmentation.
- **Cost:** L.

#### P22 — `ModCompat.isSectionBuiltInSodium` as an event-maintained bitset
- **Evidence:** 189 Hub first-mod-frame samples (≈ 2.6 µs/frame), queried every frame through Sodium's section map.
- **Player-visible:** Hub −2 µs/frame.
- **End architecture:** Maintain a built-section bitset from Sodium build-completion and section-unload events (our Chunk Build hooks already observe them), and read the bit.
- **Contract:** Exact. **Default:** on.
- **Risks:** A missed event; shadow-check against Sodium every N frames (tunable).
- **Cost:** S.

#### P23 — GpuRegionBatchManager: one DynamicTransforms block per frame
- **Evidence:** `DynamicGpuData$Transform @ writeTransform:76 < GpuRegionBatchManager.executePhase:436`, 218 MB/180 s (1.2 MB/s, DC). There is one `writeTransform(cell.frameDefaultMatrix)` per cell per frame (GpuRegionBatchManager.java:354, :436).
- **Player-visible:** 1.2 MB/s less allocation; under 1 µs/frame.
- **End architecture:** If the cells' default matrices differ only by translation, put the translation in instance data and write one transform per frame (the model-view). Otherwise cache the GpuBufferSlice per distinct matrix per frame.
- **Contract:** Exact. **Default:** on.
- **Risks:** Shader twin changes.
- **Cost:** S–M.

#### P24 — TextLayoutCache expiry on a time wheel
- **Evidence:** `TextLayoutCache.sweepMap` uses `values().removeIf` over both maps every 32 frames (TextLayoutCache.java:60–63, :78–90): 0.47 µs/frame in DC and 0.54 in Hub.
- **Player-visible:** −0.5 µs/frame.
- **End architecture:** Bucket slots by `lastSeenNs` second (wheel size = TTL seconds) and sweep only the expired bucket. Keep the generation check.
- **Contract:** Exact (same TTL semantics). **Default:** on.
- **Risks:** None.
- **Cost:** S.

### 2.2 Block entities, world, GUI

#### P25 — Memoize the text-filtering flag
- **Evidence:**
  - javap `Minecraft#isTextFilteringEnabled` → `userProperties()` → `userPropertiesFuture.join()` (offset 4) → `flag(PROFANITY_FILTER_ENABLED)`. The field is written only in `<init>` (offset 446).
  - It is called for every sign every frame by OBE's `SpecialBlockEntityRenderingManager.isEmpty` (2.13 µs/frame Hub) and by `AbstractSignRenderer.extractRenderState`; 0.33 in DC.
- **Player-visible:** Hub −2 µs/frame.
- **End architecture:** An `@Inject(HEAD, cancellable)` on `isTextFilteringEnabled` returns a cached boolean once `userPropertiesFuture.isDone()`.
- **Contract:** Exact; UserProperties is immutable and the future is written once. **Default:** on.
- **Risks:** None.
- **Cost:** S.

#### P26 — MoreCulling sign-text emptiness memo per SignText
- **Evidence:**
  - `CullingUtils.isSignTextEmpty` builds strings with `Component.getString` for every sign every frame: 3.74 µs/frame in Hub.
  - Allocations: `byte[]` 323 MB, `StringBuilder` 249 MB, `ArrayList$Itr @ Component.visit:107` 264 MB over 120 s (≈ 7 MB/s).
- **Player-visible:** Hub −3.5 µs/frame; about 7 MB/s less allocation.
- **End architecture:** SignText is immutable and the sign block entity replaces the object on update. Use a duck field on `SignText` holding the emptiness answer (for filtered and unfiltered), and a compat mixin on `CullingUtils.isSignTextEmpty` that reads it. Also send the fix upstream to MoreCulling.
- **Contract:** Exact. **Default:** on.
- **Risks:** Cross-mod target, so check the signature at load. A CallbackInfoReturnable from a cancellable inject (24–32 B) replaces kilobytes of strings.
- **Cost:** S.

#### P27 — Block entity render state reuse with an input gate
- **Evidence:**
  - `StandingSignRenderState @ StandingSignRenderer.createRenderState:37 < BlockEntityRenderDispatcher.tryExtractRenderState:85`: 213 MB/120 s (1.77 MB/s, Hub). Vanilla creates a new state for every visible block entity every frame.
  - The Hub `blockEntities` bucket is 20.4 µs/frame.
  - Skulls already have cell batches (GpuRegionBatchManager); signs and chests do not.
- **Player-visible:** Hub 1.8 MB/s less allocation plus part of the 20.4 µs; the CPU share is unmeasured.
- **End architecture:** Keep one state per BlockEntity (a duck field). Run extract again only when the block entity data version (the existing `beData` bumps), the light epoch or the block state changes. Otherwise reuse the state and refresh the fields that depend on the camera.
- **Contract:** Exact. **Default:** on, after shadow comparison.
- **Risks:** Renderers that write only some fields; verify per renderer class.
- **Cost:** M.

#### P28 — GuiItemAtlas end-of-frame scan only when needed
- **Evidence:** javap `DynamicAtlasAllocator#endFrame` → `freeSlotIf(Slot.discardAfterFrame)` → `usedSlotByKey.entrySet().removeIf` on every frame. It costs 2.59 µs/frame in DC and 2.85–2.88 in Hub.
- **Player-visible:** −2.5 µs/frame (DC +9 fps).
- **End architecture:** Mixins count the slots created with `discardAfterFrame = true` and keep them in a small list. `endFrame` removes only those and returns at once when the count is 0.
- **Contract:** Exact. **Default:** on.
- **Risks:** Every write of `discardAfterFrame` must be covered (verify with javap on `DynamicAtlasAllocator$Slot`).
- **Cost:** S.

#### P29 — TextLayoutCache: measure slot chains, then hash long ones
- **Evidence:** `TextLayoutCache$Slot.match` costs 5.48 µs/frame in Hub (337 self samples) and 0.07 in DC. It scans the `extra` list linearly (TextLayoutCache.java:357–372). Chain lengths are not measured.
- **Player-visible:** Hub up to −4.5 µs/frame.
- **End architecture:** First add `slotChainMax` and `slotChainAvg` counters to the dump. If chains are long, use a per-slot open-addressing table keyed by a 64-bit hash of (x, y, color, background, shadow, outline) when `count > textSlotHashMin`, a new tunable shown on the overlay.
- **Contract:** Exact. **Default:** on.
- **Risks:** None.
- **Cost:** S.

#### P30 — Vanilla per-frame feature-dispatch sweeps become dirty lists
- **Evidence:** Each frame runs `Collection.removeIf` in `SimpleFeatureRenderPhase$FeatureSubmits.clear` (0.47 DC / 0.70 Hub), `FeatureRenderDispatcher$PreparedFrame.clearGroups` (0.57 / 0.84) and Sodium `BufferArena.tryUploads` (0.19 / 0.67), in µs/frame.
- **Player-visible:** −1.2 µs/frame in DC and −2.2 in Hub.
- **End architecture:** Track the non-empty groups and phases when they are added, and clear only those. Sodium's arena is an upstream note.
- **Contract:** Exact. **Default:** on.
- **Risks:** Polydium hooks on PreparedFrame.
- **Cost:** S–M.

#### P31 — Light engine: fast entry iteration
- **Evidence:** `Long2ObjectOpenHashMap$MapEntry @ EntryIterator.next < LayerLightSectionStorage.markNewInconsistencies:176`: 279 MB/120 s (2.3 MB/s, Hub). `runLightUpdates` on the render thread costs 2.75 µs/frame in Hub. The iterator type is unverified because the javap filter did not match the method.
- **Player-visible:** 2.3 MB/s less allocation; −0.5 µs/frame.
- **End architecture:** Add `@Redirect` on the entry-set iterator in `markNewInconsistencies` to use `Long2ObjectMaps.fastIterator`. Same entries, same order.
- **Contract:** Exact. **Default:** on.
- **Risks:** Lithium may already change this class; check for a mixin conflict.
- **Cost:** S.

#### P32 — Chunk packet sky-light sources with an empty-section skip
- **Evidence:**
  - `ChunkAccess.initializeLightSources` → `ChunkSkyLightSources.fillFrom` → `findLowestSourceY` costs 1.36 µs/frame-equivalent in Hub, about 53 µs of each 105 µs `LevelChunkWithLight` packet (4,231 packets/120 s).
  - Hub's top packet cost is 445 ms/120 s.
- **Player-visible:** About −50 µs on frames that load a chunk (Hub, about 35 chunks/s); the average is under 1 µs.
- **End architecture:** For each column, skip whole sections whose palette has one value that does not block light (all air), using `PalettedContainer` single-value data. Run the per-block scan only inside mixed sections.
- **Contract:** Exact (same lowest source Y). **Default:** on.
- **Risks:** Starlight-like mods (none loaded). Verify vanilla does not already skip.
- **Cost:** S.

#### P33 — HUD blits: cached texture views per Identifier
- **Evidence:** `TextureManager.getTexture` < `GuiGraphicsExtractor.innerBlit`: HashMap lookup, 0.52 µs/frame in DC.
- **Player-visible:** −0.5 µs/frame.
- **End architecture:** A texture epoch bumped on `TextureManager.register` and `release`. Cache the view per (Identifier identity, epoch) in the blit path.
- **Contract:** Exact. **Default:** on.
- **Risks:** None.
- **Cost:** S.

#### P34 — GuiGraphicsExtractor atlas lookup once per reload
- **Evidence:** `AtlasManager.getAtlasOrThrow` < `GuiGraphicsExtractor.<init>`: 0.33 µs/frame in DC.
- **End architecture:** Cache the atlas reference at resource reload; a duck field read at construction.
- **Contract:** Exact. **Default:** on.
- **Risks:** None.
- **Cost:** S.

#### P35 — Fabric armor-renderer registry lookups become a per-Item flag
- **Evidence:** `ArmorRendererRegistryImpl.get` is called twice per armor piece per frame (HashMap): 0.84 µs/frame in DC.
- **End architecture:** A per-Item flag "has custom armor renderer", built after client init (the registry is static after init). Wrap the vanilla-side call to read the flag first.
- **Contract:** Exact. **Default:** on.
- **Risks:** Mods that register late; rebuild on registry change.
- **Cost:** S.

#### P36 — RetainedItemEngine LRU with no relinking on each hit
- **Evidence:** `RetainedItemEngine.tryItem` uses an access-ordered `LinkedHashMap.get`, which relinks on every hit: 0.39 µs/frame in DC.
- **End architecture:** Store the entry's index on the item stack holder, and keep LRU order with a per-frame generation stamp instead of relinking.
- **Contract:** Exact. **Default:** on.
- **Risks:** None.
- **Cost:** S.

#### P37 — Pack Disabler decision baked per RenderType at reload
- **Evidence:** `PackDisabler.look` uses a HashMap lookup per draw: 0.24 µs/frame in DC.
- **End architecture:** Compute the decision at reload (and at Pack Disabler setting change) into a duck field on RenderType or the texture, then read the field.
- **Contract:** Exact. **Default:** on.
- **Risks:** Order with PD2's planned render-time switch; share the epoch.
- **Cost:** S.

### 2.3 Vanilla allocation churn

#### P38 — Frame-arena submits: pooled Submit records and pose copies
- **Evidence:**
  - Hub (MB/s): `Matrix4f @ submitTextPart:198` 7.15, `ModelFeatureRenderer$Submit @ submitModel:223` 4.07, `TextFeatureRenderer$Submit` 3.44, `Matrix4f`/`Matrix3f @ PoseStack$Pose.copy < submitItem:333` 2.76 + 1.61, `ItemFeatureRenderer$Submit @ submitItem:339` 2.17.
  - DC: equipment and living `ModelFeatureRenderer$Submit` 9.5, `ItemFeatureRenderer$Submit` 1.85, pose copies 2.9, `PoseStack.pushPose` copies 1.26.
- **Player-visible:** Hub about 21 MB/s less allocation; DC about 15 MB/s. CPU gain unmeasured (allocation plus zeroing, estimated 2–4 µs/frame).
- **End architecture:**
  1. `SubmitNodeCollection` takes Submit records and Pose copies from per-frame arenas, reset at `FeatureRenderDispatcher` frame end.
  2. Records retained across frames by our SubmitReplay or VertexReplay are copied out of the arena, or must be proven not to be retained.
- **Contract:** Exact (same data, same order). **Default:** on, after a shadow run.
- **Risks:** Anything holding a submit past the frame (our replay caches, Polydium's background vertex copy) would read reused memory. Audit every holder. Fabric's ItemStackRenderState redirect.
- **Cost:** L.

#### P39 — RenderType.prepare: persistent PreparedRenderType and pooled model-view copy
- **Evidence:** DC: `Matrix4f @ RenderSystem.getModelViewMatrixCopy:310 < RenderType.prepare:80` 490 MB (2.7 MB/s), `PreparedRenderType @ RenderType.prepare:76 < Group.getOrAddDraw:94 < …$memoDraw:559` 246 MB (1.36 MB/s), `DynamicGpuData$Transform @ writeTransform:86 < RenderType.writeDynamicTransforms` 247 MB. Hub: PreparedRenderType 2.88 MB/s.
- **Player-visible:** About 5.4 MB/s less allocation in DC; about 1–2 µs/frame.
- **End architecture:** One PreparedRenderType per RenderType per frame slot, reset rather than allocated. The model-view copy comes from `FrameMatrixPool`, which already serves text type transforms (R2).
- **Contract:** Exact. **Default:** on.
- **Risks:** Polydium's RenderType hooks.
- **Cost:** M.

#### P40 — StagedVertexBuffer: draw slots retained across frames
- **Evidence (DC, per 180 s):** `Object[] @ StagedVertexBuffer$Draw.append:363` 813 MB; `StagedVertexBuffer$Draw @ appendDraw:59` 302 + 184 MB; `BufferBuilder @ getVertexBuilder:73` 441 + 275 MB; `VertexFormatElement[] @ BufferBuilder.<init>:59` 485 + 317 MB; MeshData, ByteBufferBuilder$Result and DrawState about 930 MB; `ExecuteInfo` 224 + 204 MB. Together about 4.5 GB, or 25 MB/s (12.6 % of render-thread allocation).
- **Player-visible:** 25 MB/s less allocation; CPU estimated at 3–6 µs/frame, unverified.
- **End architecture:** Keep the Draw objects and BufferBuilders per (RenderType, phase) across frames and `reset()` them. Presize `Draw.append` arrays from the previous frame's count. Reuse the MeshData and DrawState holders.
- **Contract:** Exact (same bytes). **Default:** on.
- **Risks:** Polydium hooks `StagedVertexBuffer` heavily (`writeDirectly`, `queueCopies`, `Draw.append`), so this needs a coordinated design or an upstream change.
- **Cost:** L.

#### P41 — GpuBufferSlice and mapped-view reuse
- **Evidence (DC):** `GpuBufferSlice @ GpuBuffer.slice` (via the DynamicGpuDataStorageMapped bridge) 297 MB; `DirectByteBuffer @ VulkanGpuBuffer$Direct.map:140` 273 MB (3.2 MB/s together).
- **End architecture:** Slices are deterministic per ring slot (buffer, offset, length), so cache them per slot. Keep `map()` views persistent per buffer.
- **Contract:** Exact. **Default:** on.
- **Risks:** Vanilla Vulkan backend internals; Polydium's mapped storage.
- **Cost:** M.

### 2.4 Third-party code (compat mixins or upstream reports)

#### P42 — Polydium render-thread MemoryStack owner is not the render thread
- **Evidence:**
  - DC `ThreadLocal$ThreadLocalMap.getEntry` < `MemoryStack.stackGet$mixinextras$wrapped$200` costs 4.49 µs/frame; `MemoryStack.stack*` is 4.64 in DC and 7.43 in Hub.
  - The callers are mostly Sodium `EntityRenderer.renderCuboid` (per cuboid; 3.77 in DC).
  - javap: Polydium `MixinRenderThreadStack` `@WrapMethod stackGet` returns `RenderThreadStack.stack()` only when `isOwner()` (`currentThread == thread`). The owner is captured by `MixinRenderThreadStackCapture` at `Minecraft.<init>` RETURN.
  - Render-thread samples run the wrapped (ThreadLocal) original, so the owner is not the render thread. Unverified: our PolydiumProbe can log `RenderThreadStack.thread` against the render thread.
- **Player-visible:** DC −4.5 µs/frame; Hub −7 µs.
- **End architecture:** Verify with the probe, then report upstream (capture in `RenderSystem.initRenderThread`). P01 also removes most per-cuboid pushes.
- **Contract:** Exact. **Default:** n/a (upstream).
- **Risks:** None for us.
- **Cost:** S.

#### P43 — Polydium ZyxRotation: set matrices with known properties
- **Evidence:** `Matrix4f.determineProperties` < `Matrix4f.set` < Polydium `ZyxRotation.rotate` costs 6.73 µs/frame in Hub. javap: `rotate(Matrix4f, Matrix3f, float, float, float)` sets 16 floats through `set(...)`, although the class has a `ROTATED_PROPERTIES` constant.
- **Player-visible:** Hub −6.5 µs/frame (+10 fps).
- **End architecture:** Upstream: use `_m00(…)` setters and `_properties(ROTATED_PROPERTIES)` (JOML's raw API). Our engine's own pose math avoids `set(16 floats)` for the same reason.
- **Contract:** Exact (the same matrix; the properties are only flags). **Default:** n/a.
- **Risks:** Wrong property flags would break JOML fast paths, so assert in debug.
- **Cost:** S.

#### P44 — Polydium per-transform ByteBuffer views
- **Evidence:** `DirectByteBuffer @ DynamicGpuDataStorageMapped.wrapOperation$polydium$writeThroughPersistentView:1118 < writeData:74 < DynamicGpuData.writeTransform:95`: 780 MB/180 s (4.3 MB/s, DC).
- **End architecture:** Upstream: write with `MemoryUtil.memPutFloat` at the persistent mapped address, with no view object.
- **Contract:** Exact. **Cost:** S (upstream).

#### P45 — Polydium radix-sort scratch reuse
- **Evidence:** `int[] @ RadixSort.sortIndirect` and `VertexSorters$AbstractSorter.polydium$sortShared:556/560`: about 1.26 GB/180 s (about 7 MB/s, DC).
- **End architecture:** Upstream: grow-only scratch arrays per thread. P01 also removes most of these sorts.
- **Contract:** Exact. **Cost:** S (upstream).

#### P46 — Polydium submit-counter reads
- **Evidence:** `VulkanCommandEncoder.polydium$readSubmitCounter` costs 4.13 µs/frame inclusive in DC (2.88 self) and 3.94 in Hub, including `vkGetSemaphoreCounterValue` JNI. The call count per frame is unverified.
- **End architecture:** Read the timeline value once per frame, or once per wait decision, and cache it. A stale-low value only makes a later wait return at once, so results are unchanged.
- **Contract:** Exact. **Cost:** S (upstream, after confirming the call count).

#### P47 — Polydium binding lookups keyed by identity
- **Evidence:** `HashMap.getNode` < `FrontendRenderPass.polydium$reuseBoundTexture` 1.81 µs/frame and < `polydium$applyPipelineUniforms` 1.43 (DC).
- **End architecture:** Upstream: map uniform and texture names to slot ints once per pipeline, and keep arrays instead of HashMaps.
- **Contract:** Exact. **Cost:** S (upstream).

#### P48 — Polydium `RenderSetup.polydium$matches` on every draw
- **Evidence:** 266 Hub self samples (≈ 3.6 µs/frame).
- **End architecture:** Upstream: give each RenderSetup an interned id at creation and compare ids.
- **Contract:** Exact. **Cost:** S (upstream).

#### P49 — Polydium `Model.polydium$resetFromArray` only after the pose changes
- **Evidence:** Self time 3.65 µs/frame in DC and 5.46 in Hub.
- **End architecture:** Upstream: a dirty flag set by part pose writes; reset only dirty models. Coordinate with R1R2's pose-only refresh.
- **Contract:** Exact. **Cost:** S–M (upstream).

#### P50 — Polydium inline presents on the render thread
- **Evidence:** driverSync DC: 13,312 inline presents at about 100–108 µs each (3.9 µs/frame) against 325,552 worker presents; 132 present-thread switches. Hub: 1,664 inline.
- **Player-visible:** DC −3.9 µs/frame on average; −100 µs on each affected frame.
- **End architecture:** Upstream: a two-slot handoff, so the render thread never presents inline. Count the reason for each fallback first.
- **Contract:** Present timing stays the same or earlier. **Cost:** M (upstream).

#### P51 — Polydium `drainBeforeSuboptimal` parks
- **Evidence:** renderParks DC: `PresentThread.await:220 < drain:177 < VulkanGpuSurface.polydium$drainBeforeSuboptimal:1083 < isSuboptimal`, 10 events taking 20.7 ms (max 2.16 ms).
- **Player-visible:** Removes stalls of up to 2.2 ms.
- **End architecture:** Upstream: let the present worker report suboptimal and out-of-date results, instead of draining before the query.
- **Contract:** Exact. **Cost:** S (upstream).

#### P52 — Particle culling: one section-visibility authority
- **Evidence:** Polydium `QuadParticleGroup.polydium$cullHiddenSection` costs 1.79 µs/frame self in DC, while our particle culling also checks every particle (`particleRenderChecked` 6.97 M, culled 321 k in 180 s).
- **End architecture:** Both read the P18 visible-section bitset; disable whichever check is redundant.
- **Contract:** Exact. **Cost:** S–M.

#### P53 — MoreCulling per-face CallbackInfoReturnable on chunk builders
- **Evidence:**
  - Chunk Render Task Executor `CallbackInfoReturnable` 2.62 GB/180 s (14.6 MB/s, 35.8 % of off-thread allocation).
  - The stack is Sodium `AbstractBlockRenderContext.shouldDrawSide` < `isFaceCulled`; MoreCulling `AbstractBlockRenderContext_vulkanModMixin` does an `@Inject(cancellable)` into `faceNotOccluded` (javap).
- **Player-visible:** Less GC work (ZGC ran 7 concurrent cycles, 2.4 s of CPU per 180 s) and faster chunk builds.
- **End architecture:** Upstream: `@ModifyReturnValue` or `@WrapOperation`, which allocate nothing.
- **Contract:** Exact. **Cost:** S (upstream).

#### P54 — Sodium async-cull allocations
- **Evidence:** Sodium Async Cull Thread `long[]` 286 MB plus `CullTask$1` 60 MB per 180 s (1.9 MB/s). The thread runs at 18–22 % of a core (the CPU side is O7).
- **End architecture:** Upstream: reuse the bitsets per task.
- **Contract:** Exact. **Cost:** S (upstream).

#### P55 — OneConfig `prepareHud` with no OneConfig HUD
- **Evidence:** `OneConfig.prepareHud` runs every frame, 0.81 µs/frame in DC.
- **End architecture:** Upstream: return early when no OneConfig HUD element is enabled.
- **Contract:** Exact. **Cost:** S (upstream).

### 2.5 Ticks, packets, world swaps, reloads, off-thread

#### P56 — Key every chat listener
- **Evidence:**
  - `busChatNs` is 65.9 ms per 1,540 lines (42.8 µs/line). JFR: `EventBus$ChatInvoker` is 0.20 of the 0.29 µs/frame of `handleSystemChat`, spread thinly over many listeners (TickTimers, PuzzleSolvers, DungeonQueue, DungeonListener, ActivePet, ExtraStats, and others).
  - `SystemChat` costs 143 µs per packet (max 2.14 ms).
  - Unkeyed listeners run on every line (EventBus.kt:306–330).
- **Player-visible:** Fewer chat-line spikes (about −30 µs/line, estimated); the average effect is small.
- **End architecture:** Every chat listener declares its ChatKeys, so the matcher filters it; an unkeyed listener becomes a startup warning. Count unkeyed listeners in BusStats first.
- **Contract:** Exact; the same listeners fire on the same lines. **Default:** on.
- **Risks:** A wrong key silently drops a match. Keep the existing "Chat Shadow Verify" setting.
- **Cost:** M.

#### P57 — Client command tree: build once, merge cheaply
- **Evidence:**
  - DC `ClientboundCommandsPacket`: 86 packets × 459 µs (39.5 ms/180 s; max 0.92 ms).
  - JFR: `handler$fabric-command-api-v2$onOnCommandTree` → `ClientCommandInternals.addCommands` → `copyChildren` → `HashMap.put` with `CommandNode.hashCode` (recursive over subtrees).
  - Login also shows `onGameJoin` (about 1.7 ms of each login; the share is rough).
- **Player-visible:** −0.4 ms on about 86 frames per 3 minutes; about −1.7 ms per world join.
- **End architecture:** Build our client command nodes once at startup; they do not depend on the world. Merge with Fabric using an identity map, through a compat mixin or upstream, so no subtree hashing happens. Also check why Hypixel resends the tree so often: count with the SkyblockData recorder.
- **Contract:** The same dispatcher contents; no packets. **Default:** on.
- **Risks:** Fabric internals.
- **Cost:** M.

#### P58 — `UpdateTags` with an identical payload: skip the rebind
- **Evidence:** `ClientboundUpdateTagsPacket` costs 2.87–3.13 ms × 4 per session, on the frames right after world swaps (Hub 28144 9.3 ms, DC 238792 7.1 ms). JFR: `TagNetworkSerialization.deserializeTagsFromNetwork` and `MappedRegistry` binding.
- **Player-visible:** About −3 ms on each world-swap follow-up frame.
- **End architecture:** Hash the payload per registry. When every hash equals the last applied set, skip the registry rebind but still fire the tag-loaded events.
- **Contract:** Exact only if the payloads are identical; verify across about 500 recorder runs (script only, per §5) before enabling. **Default:** on only after that check.
- **Risks:** Mods that rely on fresh tag objects.
- **Cost:** M.

#### P59 — Fold the scramble check into the layout pass
- **Evidence:** `TextLayoutCache$ScrambleCheck.check` costs 1.71 µs/frame in Hub, run on every slot creation and reset (TextLayoutCache.java:243, :250). It is a separate full visit of the text before the layout visit.
- **Player-visible:** Hub −1 µs/frame.
- **End architecture:** The layout's glyph visitor records "obfuscated seen", so there is one visit per miss.
- **Contract:** Exact. **Default:** on.
- **Risks:** None.
- **Cost:** S.

#### P60 — Water Board backups: precompute offline
- **Evidence:** In the A/B run `ec-waterboard-backup` used 4.71 % of a core (7.06 s CPU in 150 s) and `ec-waterboard-planner` 1.32 %. `Backups.start` submits a randomized solve for each deviation tick, live (Backups.kt:19–24).
- **Player-visible:** Off the render thread. On a laptop it frees package power during the Water Board; the FPS effect is unmeasured.
- **End architecture:** Enumerate the Water Board variants offline. For each one, precompute the plan and the backup table for each (deviation tick, board state), ship it as data, and look it up at runtime. Keep the live solver as a fallback for states that are not in the table.
- **Contract:** No packets. The advice can differ from a randomized live solve, so precompute deterministic optimal plans and document the change. **Default:** on.
- **Risks:** Table size; puzzle variants changing.
- **Cost:** L.

#### P61 — Pack Disabler item-shader and enable toggles without a full reload
- **Evidence:** DC settingsChanges at t = 75 and 134 caused frames of 130.5/129.8 ms (`tasks` 129 ms, 16 VMA creates, 48.9 MB), then 73.8/70.4 ms, 16.8/15.9 ms, and about 6 × 27–32 ms. That is about 400 ms of hitching per toggle.
- **Player-visible:** Toggles become instant.
- **End architecture:** Extend the planned PD2 render-time switch (text only) to the item-shader and enable toggles. Precompile both pipeline variants at load, and have the toggle swap pipeline handles and model sources that are kept resident.
- **Contract:** Visual opt-in feature; no packets. **Default:** unchanged.
- **Risks:** Memory for resident variants.
- **Cost:** M–L.

#### P62 — Keep the HUD capture renderer through a bypass
- **Evidence:** A/B frames 6378 (extractGui 3.97 ms, 15 PiP-UBO VMA creates) and 95377 (2.66 ms) came after the harness toggled HUD Caching; after reloads too.
- **Player-visible:** Removes 2.7–4 ms spikes when caching resumes.
- **End architecture:** Keep the capture renderer and its UBOs alive through a bypass, and free them only on "Free HUD Memory When Off" or memory pressure. This extends AUDIT_HUD P1, which keeps layer contents.
- **Contract:** Exact. **Default:** on.
- **Risks:** VRAM held while bypassed.
- **Cost:** S.

#### P63 — ADR upload packer buffer reuse
- **Evidence:** The `engineerclient-adr-upload` thread used 2.19 % of a core in DC and 2.7 % in A/B. It allocated `int[]` 238 MB, `char[]` 128 MB, `byte[]` 111 MB, `String` 51 MB and regex `Matcher` 39 MB per 180 s. `UploadPacker$Stretch.column` is among the slow C2 compiles.
- **End architecture:** Reuse column buffers per upload, and replace regex parsing with precompiled matchers or byte parsing. This complements O1, which builds from the packet log.
- **Contract:** Same upload bytes. **Cost:** S–M.

### 2.6 GPU and latency

#### L01 — Composite straight into the swapchain image
- **Evidence:** SWAPCHAIN_BLIT takes 48.0–48.1 µs of GPU per frame (22 % of GPU) at 2561×1440, plus `FrontendGpuSurface.blitFromTexture` at 1.85 µs/frame of CPU in DC.
- **Player-visible:** 48 µs less frame-to-photon (the present waits for the blit); no FPS gain, because the run is CPU-bound.
- **End architecture:** The last pass, the GUI composite, renders into the acquired swapchain image when formats and sizes match. Keep the blit path for scaling and HDR.
- **Contract:** Exact pixels; less latency. **Default:** on when the formats match.
- **Risks:** Polydium's present worker owns acquire and present; this needs a coordinated design.
- **Cost:** L.

### 2.7 Tooling and observability

#### T01 — JfrAgg time base from the recording start
- **Evidence:** §1.7. 40.78 % of samples were unmapped in 085842, and the remaining 59 % were credited to contexts 75 s late.
- **End architecture:** Base seconds on the recording start (`jdk.ActiveRecording` `recordingStart`, or the first ExecutionSample), and write the session epoch in ms into `summary.json`. proflib maps by epoch and fails loudly when `unmappedPct` exceeds 2 % (tunable).
- **Cost:** S.

#### T02 — Window flush off the render thread
- **Evidence:** `flushWindowLine` (AeternaProfiler.java:987–1010) formats JSON with `String.format` on the render thread once per second: average 311–482 µs, max 4.26 ms (Hub `profilerSelf`). It is called from `onFrameStart` (:627), from `renderFrame` HEAD (MinecraftLatencyMixin.java:90–103).
- **End architecture:** Copy the primitive counters into a preallocated snapshot (a few µs) and let a background thread format and write.
- **Cost:** S.

#### T03 — Profiler per-frame bookkeeping cost
- **Evidence:** `AeternaProfiler` costs 3.80 µs/frame in DC and 4.38 in Hub, inclusive. `currentAlloc()` → `getCurrentThreadAllocatedBytes` runs on every phase begin and end (:476–489; 113 Hub samples ≈ 1.6 µs). Deoptimizations: `phaseBegin` (35) and `DriverStats.on` (25).
- **End architecture:** Measure the overhead (a profiler-on A/B factor). Read allocation only at phases that report it, and make the phase hooks monomorphic.
- **Cost:** S.

#### T04 — GPU timestamp query reset batching
- **Evidence:** `vkResetQueryPool` < `FrontendRenderPass.writeTimestamp` costs 0.53 µs/frame in DC.
- **End architecture:** Reset the pool's range once per frame.
- **Cost:** S.

#### T05 — ab_report must reproduce the in-game fit
- **Evidence:** In the in-game fit p = 125; in the refit p = 92 (dof 106 against 139). Effects differ by up to 3.2 SE, and the cross-check says MISMATCH.
- **End architecture:** Write the exact design-matrix column list (interactions, covariates, dropped columns) to `.ab.json` and refit from it, so every verdict can be checked offline.
- **Cost:** S.

#### T06 — Break down "unaccounted" frame time
- **Evidence:**
  - Six frames of 27–32 ms after each Pack Disabler reload, with 25–30 ms unaccounted and few Java samples.
  - World-swap follow-up frames with 5.8–8.2 ms unaccounted.
  - Spikes: rFeaturePrepare 26 ms (A/B 208442), rTerrainDraw 11.2 ms, present blit 17.7 ms.
  - Vanilla precompiles its pipelines at reload (javap `ShaderManager.lambda$compilePipelines$0` → `GpuDevice.compilePipeline`), and our twins are precompiled (RetainedPipelines.java:29–30, 326), so the cause is unknown.
- **End architecture:** Add per-frame counters and times for pipeline creation on the render thread, texture uploads, Polydium handoff waits, `vkQueueSubmit`/`vkWaitSemaphores` and JNI driver calls. Put them in `worstFrames`. Optionally a short native JFR at 1 ms during reloads.
- **Cost:** S–M.

#### T07 — Attribute screen-open and tick spikes
- **Evidence:** Opening chat or the inventory costs 3.5–5 ms of tick (A/B 112027 5.19 ms, Hub 2496 4.08 ms). `OpenScreen` costs 0.76–1.43 ms per packet; `ContainerClose` 0.72 ms. Hub InventoryScreen frame 3873 extract 9.35 ms has sub-phases that do not add up.
- **End architecture:** Time `Minecraft.setScreen` per screen class, with per-mod `ScreenEvents.AFTER_INIT` listener timings (`SlotPlan` registers there), and put them in `worstFrames`.
- **Cost:** S.

#### T08 — Focused A/B mode
- **Evidence:** 86 factors over 231 blocks give an SE of about 21–56 µs on frameUs, so most per-factor effects under 60 µs cannot be resolved.
- **End architecture:** A harness mode that tests 5–10 factors per run (round-robin over runs) with a longer duration, sized from a target SE, which becomes a tunable.
- **Cost:** S.

#### T09 — Check the Cached Tab List anomaly
- **Evidence:** In the A/B run hudKeys and hudCapture are 11.5 µs higher with Cached Tab List ON (t 3.75); the only reader runs while the tab list is visible (RetainedHudCache.java:1967).
- **End architecture:** Run a focused A/B (T08) and count `TAB_FRAMES` per block to confirm or reject the effect.
- **Cost:** S.

#### T10 — Precompute the profiler pass bucket per pipeline
- **Evidence:** `ProfPassBucket.classify` does a HashMap lookup per draw: 0.28 µs/frame in DC.
- **End architecture:** Store the bucket in a duck field on RenderPipeline at creation.
- **Cost:** S.

#### T11 — Attribute packet spikes
- **Evidence:** `TakeItemEntity` 3.75 ms (Hub 59309); `BlockEvent` 4.91 ms with 924 KB allocated (A/B 208431); `SectionBlocksUpdate` max 5.3 ms in DC; `Bundle` max 4.77 ms.
- **End architecture:** When a packet handler exceeds a threshold (tunable), record its sub-phase timings (our listeners and vanilla handling) in `worstFrames`.
- **Cost:** S.

## 3. Already-planned items, re-measured (not counted as ideas)

- O4 `animateTick`: 1.64 µs/frame in DC, about 155 µs per tick (the regression report had about 40 µs); `fastAnimateBlockState` is 0.69 of it.
- O1 ADR recorder: `RunRecorder.onTick` 1.76 µs/frame in DC; `adrOnTickNs` 629 ms/180 s (about 175 µs per tick).
- O2 world-render events: `busRenderNs` 4.016 s/180 s (11.85 µs/frame); Fabric `afterCollectSubmits` → collectSubmits 12.6–12.8 µs/frame.
- R3R4 HudSignal: the A/B run puts Per-Frame HUD Keys at +35.6 ± 2.4 µs/frame; `RetainedHudCache.beginMainHudFrame` is 20.0 µs in DC (computeFingerprint 10.7).
- R1R2 cull box cache: `EntityCullPredicate.box` self time is about 21 µs/frame in Hub; `computeBox` → `TypedInstance.is` is 4.34 µs in DC.
- Event-maintained never-drawn flags: the invisible-stand check costs `isInvisibleTo` 5.99 µs/frame in Hub (about 300 stands per frame); P11 supplies the team input.
- Reserved block-update lane: `ChunkBuildLatch` parks 14.9 ms/180 s; `latchWaitNanos` 129 ms over 531 armed latches (max 4.45 ms).
- Polydium low-latency present: semWait 37.5 µs/frame in DC.

## 4. Ranked list (player-visible gain per cost)

| # | id | gain (Hub / DC, µs/frame unless noted) | cost | one line |
|---|---|---|---|---|
| 1 | P05 | 13 / 3.5 | S | Memoize skull render info by profile identity |
| 2 | P01 | 15–42 / 8–20 | M | Instance sorted entity draws whose order cannot change pixels |
| 3 | P07 | 7 / 1 | S | Retained text: event-driven retirement and texture epoch |
| 4 | P11 | 7 / 2 | S–M | Per-entity team memo with a scoreboard epoch |
| 5 | P12 | 5 / 3 | S | Attribute version for name-tag ranges and scale |
| 6 | P03 | 12–15 + 9.7 MB/s / 0 | M | Display entities: retained render state |
| 7 | P06 | 10–14 + 12.8 MB/s / 0 | M | Text displays through RetainedTextEngine |
| 8 | P17 | 5 / 2.4 | S–M | Debugify armor-stand light once per light epoch |
| 9 | P15 | 5 / 1.5 | S | Per-entity renderer memo |
| 10 | P16 | 4 / 2 | S | Avatar skin memo per PlayerInfo |
| 11 | P13 | 3.5 / 2.5 | S | Equipment layer render types precomputed at reload |
| 12 | P42 | 7 / 4.5 | S | Polydium MemoryStack owner check (verify, upstream) |
| 13 | P43 | 6.5 / – | S | Polydium ZyxRotation known matrix properties (upstream) |
| 14 | P28 | 2.5 / 2.5 | S | GuiItemAtlas end-of-frame scan only when needed |
| 15 | P04 | ≤ 10 / 0.2 | S | ItemModelMemo for `updateForNonLiving` |
| 16 | P08 | 3.5 / 0.5 | S | Retained text: one ordering pass per frame |
| 17 | P26 | 3.5 + 7 MB/s / – | S | MoreCulling sign emptiness memo |
| 18 | P29 | ≤ 4.5 / – | S | TextLayoutCache slot chain hashing |
| 19 | P18 | 5 / 2 | M | Sodium entity visibility from a visible-section bitset |
| 20 | P25 | 2 / 0.3 | S | Text-filtering flag memo |
| 21 | P19 | 1–2 + 5 MB/s | S | Allocation-free prepare hook (`@Redirect`) |
| 22 | P09 | 2 + 6.9 MB/s / – | S | Bind the text instance stream once per pass |
| 23 | P10 | 1.9 / 1.5 | S | `isInvisibleTo`: test `isInvisible()` first |
| 24 | T01 | correctness of all JFR attribution | S | JfrAgg time base |
| 25 | T02 | up to 4.26 ms spikes while profiling | S | Window flush off the render thread |
| 26 | P22 | 2 / – | S | Built-section bitset |
| 27 | P50 | – / 3.9 | M | Polydium inline presents (upstream) |
| 28 | P46 | 3.5 / 3.5 | S | Polydium submit-counter reads (upstream, verify) |
| 29 | P47 | – / 3.2 | S | Polydium binding lookups (upstream) |
| 30 | P48 | 3.6 / – | S | Polydium RenderSetup ids (upstream) |
| 31 | P49 | 5.5 / 3.6 | S–M | Polydium pose reset only when dirty (upstream) |
| 32 | P14 | 2.3 / 1.3 | S | RenderType factories cached by Identifier identity |
| 33 | P30 | 2.2 / 1.2 | S–M | Dirty lists for per-frame sweeps |
| 34 | P20 | – / 1.2 | S | Arm-pose tag tests precomputed per Item |
| 35 | P59 | 1 / – | S | Scramble check folded into layout |
| 36 | P24 | 0.5 / 0.5 | S | TextLayoutCache expiry on a time wheel |
| 37 | P31 | 0.5 + 2.3 MB/s | S | Light engine fast iteration |
| 38 | P32 | about 50 µs per chunk load | S | Sky-light sources with an empty-section skip |
| 39 | P58 | 3 ms per swap | M | UpdateTags identical-payload skip (after data check) |
| 40 | P57 | 0.4 ms × 86 per 3 min; 1.7 ms per join | M | Client command tree built once |
| 41 | P62 | 2.7–4 ms spikes | S | Keep the HUD capture renderer through a bypass |
| 42 | P61 | about 400 ms per toggle | M–L | Pack Disabler toggles without a reload |
| 43 | P51 | up to 2.2 ms stalls | S | Polydium drainBeforeSuboptimal (upstream) |
| 44 | P21 | up to 10 / ? | L | Resident instance records |
| 45 | P02 | rest of P01 | L | Exact quad-order instancing (vertex pulling) |
| 46 | P27 | 1.8 MB/s + part of 20 µs | M | Block entity render state reuse |
| 47 | P38 | 21 MB/s / 15 MB/s | L | Frame-arena submits |
| 48 | P40 | – / 25 MB/s | L | StagedVertexBuffer retained draw slots |
| 49 | P39 | – / 5.4 MB/s | M | Persistent PreparedRenderType |
| 50 | P41 | – / 3.2 MB/s | M | GpuBufferSlice and view reuse |
| 51 | P44 | – / 4.3 MB/s | S | Polydium ByteBuffer views (upstream) |
| 52 | P45 | – / 7 MB/s | S | Polydium radix scratch (upstream) |
| 53 | P53 | 14.6 MB/s off-thread | S | MoreCulling per-face CallbackInfoReturnable (upstream) |
| 54 | P23 | – / 1.2 MB/s | S–M | One DynamicTransforms per frame |
| 55 | P52 | – / 1.8 | S–M | One particle-visibility authority |
| 56 | P56 | about −30 µs per chat line | M | Key every chat listener |
| 57 | P33 | – / 0.5 | S | Cached HUD blit texture views |
| 58 | P35 | – / 0.8 | S | Armor-renderer flag per Item |
| 59 | P36 | – / 0.4 | S | RetainedItemEngine LRU stamps |
| 60 | P34 | – / 0.3 | S | Atlas reference per reload |
| 61 | P37 | – / 0.24 | S | Pack Disabler decision per RenderType |
| 62 | P55 | – / 0.8 | S | OneConfig prepareHud early-out (upstream) |
| 63 | P54 | 1.9 MB/s off-thread | S | Sodium cull bitset reuse (upstream) |
| 64 | P63 | 2–2.7 % of a core off-thread | S–M | ADR upload buffer reuse |
| 65 | P60 | 4.7 % of a core during the Water Board | L | Water Board backups precomputed offline |
| 66 | L01 | 48 µs GPU and latency | L | Composite into the swapchain image |
| 67 | T06 | finds the 25–30 ms frames | S–M | Unaccounted-time counters |
| 68 | T07 | finds 3.5–5 ms tick spikes | S | Screen-open attribution |
| 69 | T11 | finds 3.7–5.3 ms packet spikes | S | Packet spike attribution |
| 70 | T05 | A/B verdicts checkable offline | S | ab_report reproduces the in-game fit |
| 71 | T08 | resolves effects under 20 µs | S | Focused A/B mode |
| 72 | T09 | settles a default | S | Cached Tab List check |
| 73 | T03 | 3.8–4.4 µs profiler overhead | S | Profiler bookkeeping cost |
| 74 | T04 | 0.5 | S | Query reset batching |
| 75 | T10 | 0.3 | S | Pass bucket per pipeline |
