# R1/R2 plan: entity rendering and name tags

Source: Opus planning agent, 2026-12-10. Paths are relative to the repo root.

## Findings that change the design
- **Camera translation sits inside every part matrix.** `EntityRenderDispatcher.submit` starts each chain with `translate(entity − camera)`. The 3×3 linear parts never depend on the camera.
- **`setupAnim` runs twice:** once in `LivingEntityRenderer.submit` for the layers, and again in `prepareModel` before `renderToBuffer`.
- **`RetainedModelEngine.Record` is already pooled** (`obtainRecord`). The JFR `Record.<init>` cost comes from pool growth or an older build. This corrects report item R1.
- **`RetainedTextEngine` has three allocation/bind sources:**
  - `typeTransforms` caches only 16 render types and allocates past that;
  - TimSort allocates a merge buffer at 32 or more elements;
  - every draw rebinds the instance buffer and the slab slice.
- **Texel buffers work in RenderPearl** (`TerrainMdiPipelines` binds `UniformType.TEXEL_BUFFER`).
- **The analyzers already exist, but only in tests:** the partialTick/camera taint analysis (`perFrameFields`) and the submit read-set walker (`submitReads`) live in `test/aeterna/EntityEngineTest.kt`.
- **Tolerance:** `SubmitReplay` and `VertexReplay` accept camera-shifted replays under `POSITION_TOLERANCE = 1e-4`.

## 1. Entities

### 1a. Precomputed plans
`src/aeterna/EntityPlans.java` replaces SubmitProfile and StateKey.
- **How plans are produced and checked:**
  - The analyzers move into main code. A Gradle task writes `src/resources/aeterna/entity-plans.bin` from the 26.3 jar.
  - At load, each plan is checked by a bytecode hash plus the foreign-mixin scan.
  - If either check fails, the analysis reruns on the reload thread. If that fails too, the renderer is UNPROVEN: full extract every frame, with the reason shown on the HUD.
- **What each plan holds:**
  - **`readMask`** covers the fields read by `submit`, layer submits, every model's `setupAnim`, `getRenderType`, `getModelTint`, `getOverlayCoords` and `getWhiteOverlayProgress`. Layer guards come from a table pinned against the bytecode; an unknown guard means the field counts as always read.
  - **`ptFields`** lists:
    - lerp pairs: position/old, `yBodyRot`/O, walk speed/`speedOld`, `attackAnim`/O, swim, elytra;
    - counter + partialTick fields: `ageInTicks`, `deathTime`, `wiggle`, `ticksUsingItem`;
    - the camera field `distanceToCameraSq`.
  - **`sources`** maps every leaf read to a version (see 1b). An unmapped read makes the renderer UNPROVEN. Fabric extract callbacks and other mods' mixins count as foreign.

### 1b. Input versions
Each version is bumped where its input changes; none is polled.
- **Per entity:**
  - `tickVer`: at the RETURN of `LivingEntityTickMixin`, a generated reader copies the tick-input fields into a `long[]`. On any difference it bumps and recomputes `motionMask`.
  - `pktVer`: an observe-only `@ModifyExpressionValue` on `ClientPacketListener`'s `getEntity` calls. It changes no packet handling and is not toggle-dependent.
  - Appearance: `dataVer`, `equipVer`, `attrVer`, `effectVer`.
- **Global:**
  - `lightEpoch`;
  - `blockEpoch` (new, from the ClientLevel block, section and chunk entry points);
  - `HudVersions.tab`;
  - `skinEpoch`;
  - options, reload and own-visual-config epochs (a test fails if one of our extract mixins doesn't register an epoch);
  - camera-entity and crosshair-pick identity (a change marks both the old and the new entity dirty).

### 1c. Per frame (`RenderStateCache.reuse`, when every version is unchanged)
- **STATIC** (`motionMask ∩ ptFields ∩ readMask` is empty): no extract. It writes only `distanceToCameraSq` and reruns vanilla's `distSq < range²` name and score tests; a flip reruns `extractNameTags`.
- **AGE** (only `ageInTicks` is active, e.g. humanoid bob): writes `ageInTicks = tickCount + partialTick`, pinned by bytecode, and bumps `stateVer`.
- **FULL** (anything else): today's `refreshLive` at this frame's partialTick.

**Why this is exact.** Every input except partialTick has a version, and a lerp between equal ends gives the same value at any partialTick. So the reused state equals vanilla's on every field that is read, with zero latency.

**Proof.** "Shadow Input Gate" runs `StateVerifier.fresh` every `Tunables.inputShadowEveryFrames`, staggered by entity id, and diffs over `readMask`. A difference logs `[EntityInput][Miss]` and promotes that type to FULL for the session.

### 1d. Memoized part chain with no allocation (`RetainedModelEngine`)
- Each model tree is flattened at bake time into a preorder array: parent index plus mesh per format.
- One block per (entry, model, renderType, submit ordinal). Per node it stores the inputs, the 3×3 pose and normal, the trusted flag and the JOML properties, plus the root pose.
- `ModelInstancingMixin` wraps the prepare-time `setupAnim` and skips it while `stateVer` is unchanged.
- **The walk:**
  - root bitwise equal and `stateVer` unchanged → `arraycopy` last frame's records;
  - otherwise, nodes with unchanged inputs recompute only their translation, using JOML's `translate`;
  - changed nodes use vanilla's `translateAndRotate`.
- Records are 28 ints in a double-buffered `int[]` staging array (`RetainedInstanceStream`), written with one `MemorySegment.copy` into the fenced ring.
- **Proof:** a property test (random trees, ±0, zero and negative scale) checks the memoized walk equals the full walk bitwise. In-game, "Shadow Part Blocks" compares the bytes.

### 1e. One draw per slot, in submission order (vertex pulling)
A mesh sort would reorder coplanar fragments across entities, which breaks "Exact Submission Order". Instead:
- the arenas get the texel-buffer usage flag;
- `TwinShaders` fetches `meshFirst + gl_VertexIndex`, with the mesh offset in instance bytes 76/92 (currently padding);
- padded quads go outside the clip volume;
- each slot range is one `drawIndexed`.

About 106 sub-draws per frame drop to about 3 in dungeons. A persistent GPU arena per block is only worth it if upload time shows up in measurements.

## 2. Name tags
- **Direct path:** every entity name tag goes through `EntityRendererNameDisplayMixin` → `HologramNameTags.submitDirect`, using vanilla's `applyNameTagPose`.
  - Layouts are keyed by Component identity, its mutation version, and the font and background-opacity epochs.
  - This removes `getVisualOrderText` and the per-frame `Text`/`Submit` objects.
- **One arena:** one `ModelMeshArena`-style buffer per vertex format, instead of `GpuVertexSlabPool` slabs.
- **`prepareFrame`:**
  - one instance (pose, light, tint) per tag and display mode;
  - per-render-type transforms written once per frame into a preallocated `Matrix4f` pool;
  - an allocation-free stable index sort by (phase, pipeline, renderType) in GROUP_ORDER, back to front.
- **`executePhase`:**
  - one set of binds and one `drawIndexedIndirect` per group, split at the device limit, executed in order;
  - blending, backgrounds before glyphs, and the see-through and normal passes stay exactly as today;
  - without MDI, fall back to one `drawIndexed` per command.
- **Expected (estimate):** 107 draws → 4–8 calls, binds 208 → about 15, allocation 2.5 MB/s → 0.

## 3. Delete or keep (owner picks each)
1. Delete:
   - `src/aeterna/StateKey.java`
   - `src/aeterna/ReaderGen.java`
   - `src/aeterna/StateOwnership.java`
   - `test/aeterna/StateOwnershipTest.kt`
   - `test/aeterna/StateOwnershipScan.java`
2. Delete:
   - `src/aeterna/ReplayRoute.java`
   - `test/aeterna/ReplayRouteTest.java`
   - `test/aeterna/ReplayGateCostTest.java`
   - the cost-slot hooks in `ModelSubmitMixin`, `ModelFeatureRendererMixin`, `ItemSubmitMixin`, `ItemFeatureRendererMixin`, `BlockModelSubmitMixin` and `BlockModelFeatureRendererMixin`
   - `aeterna$costSlot` in `src/aeterna/HintHolder.java`
3. Fold `src/aeterna/SubmitProfile.java` into EntityPlans, keeping its mixin scan.
4. In `src/aeterna/RenderStateCache.java`, delete:
   - `replayGate`, `gateCompare`, `submitVanilla`, `replayShadowDue`;
   - the Entry fields `key`, `keyValid`, `profile`, `route`;
   - the flags `replayUnchanged`, `replayShadow`, `submitStaticKey`.
   - Optional: also delete the pre-pose-only branch (`nextSlowCheck`, `nameRefreshDue`, `lightRefreshDue`) and "Appearance Recheck".
5. Delete the entity record/replay in `src/aeterna/SubmitReplay.java` (`setShifted` with its tolerance, `tryPromoteToGpu`) and the timing in `EntityRenderDispatcherSubmitMixin.java`.
6. `src/aeterna/SubmitHolder.java`: keep `poseVersion`/`staticPose` (VertexReplay); drop `submitRecord`/`submitStatic`.
7. Delete the dormant living-entity GPU modes in `src/aeterna/residency/EntityResident.java` and `src/aeterna/gpu/RigidGpuBatchManager.java`. Keep `GpuRegionBatchManager` (skulls and items).
8. Remove these settings and tunables:
   - "Replay Unchanged Entities", "Replay Through Idle Animation", "Route Replay By Cost", and the replay cost settings;
   - `Tunables.replayRoute*` and `replayShadowEveryFrames`;
   - the replay counters in `LiveStateStats`.
9. Keep:
   - the FULL tier and appearance wraps;
   - StateVerifier and HologramFastPath;
   - the meshes, twins, fallback and shadow in RetainedModelEngine;
   - `NameTagReplay` as the "Retained Name Tags off" A/B, or delete it together with `nametagGpuSettleNs`.
10. VertexReplay: restrict it to bitwise-equal poses (drop `POSITION_TOLERANCE`).

## 4. Instrumentation, tests, A/B
- **Summary `entityFrame` section, `ef` window object, and an Entity Engine HUD line:**
  - STATIC/AGE/FULL per frame, with FULL causes by field and source;
  - UNPROVEN renderers by class and reason;
  - plan sources;
  - FULL timing and sampled allocation;
  - prepare: memcpy hits, nodes reused vs recomputed, `setupAnim` skips, walk time, record bytes, upload time;
  - slots, draws, padding waste;
  - shadow checks and misses;
  - cull boxes cached vs computed;
  - tags: tags, calls, commands, binds, transform writes, allocation, prepare and execute µs.
- **Guessed tunables:** `inputShadowEveryFrames` and `blockShadowEveryFrames`, both on the HUD.
- **Tests:**
  - `EntityPlansTest`
  - `AgeShapeTest`
  - `PartChainMemoTest`
  - `InstanceStagingTest`
  - `VertexPullEmulationTest`
  - `NameTagMdiOrderTest`, plus a zero-allocation test
  - MixinTargetsTest entries for the bump sites
  - `RetainedArchitectureTest`: no `new` in per-frame methods; deleted classes are gone
- **A/B factors**, as plain BooleanSettings (picked up by `/aeterna prof auto` automatically; shadows go in AbFactors.EXCLUDED):
  - Input-Gated Extract
  - Age-Only Refresh
  - Memoized Part Chain
  - Skip Unchanged setupAnim
  - Vertex-Pulled Draws
  - Name Tag Multi-Draw
  - Direct Name Tags
  - Cached Cull Boxes

## 5. Phases (µs/frame; E = estimate)
- **0. Dry run:** classifier, counters and input shadow, with no skipping. No risk. It measures the real STATIC/AGE share.
- **1. Input-gated extract.**
  - Risk: medium. Foreign LivingEntityRenderer mixins (OneConfig/PolyCompose) may leave plans UNPROVEN.
  - Dungeon: up to 28.5, E 12–20. Hub: E 60–100.
- **2. Delete the replay-gate machinery.** Low risk. E 1–3.
- **3. Memoized chain and int staging.**
  - Risk: medium.
  - Hub walk 23.3: rotations 14.5 → E 3–5; bounds-checked writes 2.6 → about 0.3.
  - E 12–15 saved.
- **4. Vertex pulling.** Risk medium-high. Prepare plus execute 10.1 → E 3–4.
- **5. Name tags.** Risk low-medium. Hub E 15–35.
- **6. Cull box and room cache** on EntityResident, keyed by bounding-box identity, position/old and `equipVer`. Low risk.
- **7. Optional:** exact record replay for STATIC entities, and a persistent GPU arena, decided by data.
