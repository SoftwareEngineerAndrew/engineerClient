ENTITY APPEARANCE AND POSITION AUDIT (read-only, perf-waves @ f2b08a0b)
  
  Scope covered: Mob Smoothness, render-state caching, entity instancing, entity visibility and pacing remnants.
  - I checked items 1, 2 and 5 myself.
  - Items 3 (instancing) and 4 (visibility) went to two forks; their findings are summarised in sections 3 and 4.
  - Vanilla comparisons use the full 26.3 decompile at C:\Users\jonah\AppData\Local\Temp\claude\s\534947033468\scratchpad\dec\net\minecraft (VAN below).
  
  ==================================================
  ## 1. Mob Smoothness: does it do what it claims? NO
  
  Setting: src/performance/AeternaModule.kt:38-42 (Smooth=3, Balanced=2, Snappy=1) and :68. The value lands in Aeterna.entityInterpolationSteps (src/aeterna/Aeterna.java:71, :363), which is pushed every tick at AeternaModule.kt:466.
  
  Its only consumer is src/aeterna/mixin/LinearInterpolationHandlerMixin.java. It does two things, only when the steps value is below 3:
  - a ModifyArg on the `create(entity, 3)` call inside `LinearInterpolationHandler.create(Entity)` (:12-25);
  - a clamp on `setInterpolationLength` for values of 2 or more (:27-33).
  
  **Key fact: in 26.3, living entities do not use LinearInterpolationHandler.**
  - VAN world/entity/LivingEntity.java:3319 returns `SteppedInterpolationHandler.create(this)`.
  - Its step count is `entity.getType().updateInterval()` (VAN SteppedInterpolationHandler.java:15), not 3.
  - It also has an adaptive catch-up speed: `targetSpeed = max(remainingTicks/steps, 1)`, at :73-83.
  
  So the setting does nothing for any mob, boss, player, armor stand or NPC.
  
  Who calls LinearInterpolationHandler (VAN):
  - `create(this)` (affected): ExperienceOrb:385, FishingHook:113, AbstractMinecart:360 (old movement only).
  - `create(this, 3)` (two-argument overload, not hit by the ModifyArg): AbstractBoat:202.
  - Display:190 uses `create(this, 0)` and Display:130 calls `setInterpolationLength(posRotInterpolationDuration)` (hit by the clamp).
  
  Per-entity-type steps, vanilla vs each mode (1 tick = 50 ms):
  
  | Entity | Vanilla | Smooth | Balanced | Snappy |
  |---|---|---|---|---|
  | Most mobs, bosses (Wither, Dragon, Giant, Ghast, Vex, Bat), ArmorStand holograms (Stepped, updateInterval default 3, VAN EntityType.java:479) | 3 (150 ms) + adaptive | 3 | 3 | 3 |
  | Players, Mannequin, Allay (updateInterval 2, VAN EntityTypes.java:1173/672/168) | 2 (100 ms) | 2 | 2 | 2 |
  | Head yaw, all living (`lerpHeadTo(yHeadRot, 3)` hard-coded, VAN ClientPacketListener.java:770) | 3 | 3 | 3 | 3 |
  | Body yaw (computed each tick, not interpolated) | – | unchanged | unchanged | unchanged |
  | Shulker (NO_OP) | snaps | snaps | snaps | snaps |
  | XP orb, fishing hook, old minecart (Linear) | 3 | 3 | 2 | 1 |
  | Boat (Linear, explicit 3) | 3 | 3 | 3 | 3 |
  | Display entities (server duration d, default 0) | d | d | min(d,2) if d≥2 | 1 if d≥2 |
  | Items, arrows and other projectiles, falling blocks, frames, interaction, crystals (NO_OP) | snap | unaffected | unaffected | unaffected |
  
  Notes on the table:
  - Passengers follow their vehicle (positionRider).
  - Teleports use the same handler (VAN ClientPacketListener:647-700). A position sync over 64 blocks snaps.
  
  Verdict:
  - **Smooth is bit-for-bit vanilla.** The mixin is a no-op when steps is 3 or Aeterna is disabled.
  - **The description is false for its stated subject:** "Balanced 100 ms, Snappy 50 ms for mobs and bosses". On Hypixel it only changes XP orbs, bobbers and minecarts.
  - **Balanced and Snappy cut server-set Display teleport durations**, which the description doesn't mention (the rule 2 concern is opt-in only).
  - **Runtime toggles only affect newly spawned entities**, because the handler's step count is fixed at construction.
  - No rotation-specific handling exists. Passengers and teleports simply inherit their vehicle's handler.
  - No packet impact.
  
  Severity:
  - HIGH as tech debt or misleading UI: a dead feature with a false description. No default-on contract break.
  - LOW: Display clamp.
  
  Fix (architecture):
  - Retarget the setting at the base class's `interpolationSteps` for SteppedInterpolationHandler.
  - **Derive the per-type step count from measured packet intervals**, not a guessed 1/2/3. Script the dungeon-recorder captures for the inter-packet interval of move packets per entity type.
  - Why it must be measured: with steps below the real packet interval, the Stepped handler reaches each target early and then waits, giving stop-go stutter; that is why vanilla ties steps to updateInterval.
  - The only packet-free latency gain without extrapolation is steps = actual packet interval where Hypixel's 1.8 tracker sends more often than 26.3's updateInterval assumes.
  - Default stays vanilla. The ms labels should be shown per type on the overlay.
  - Drop the Display clamp, or make it a separate labelled option.
  
  ==================================================
  ## 2. Render-state caching (RenderStateCache and related)
  
  ### CONTRACT VIOLATIONS
  
  **C1. HIGH, rule 2, default on: still entities freeze every ageInTicks-driven animation.**
  - In the static (non-live) path, ageInTicks is only updated when the entry is not static-pose (`if (!entry.staticPose)`, RenderStateCache.java:611-616).
  - Zombies, skeletons and players are static-pose, because `isStaticPoseEntity` (:804-817) only excludes Bat, Squid, Wither, Blaze, Guardian, Phantom, Ghast, Breeze, Allay, Vex and items/orbs.
  - `remember()` makes a still mob a static entry (:727-741, :870-913), and SubmitReplay replays last frame's vertices for static-pose states (SubmitReplay.java:171), or the state is promoted to a baked GPU mesh.
  - Vanilla HumanoidModel bobs both arms from ageInTicks every frame (VAN client/model/HumanoidModel.java:276-282, AnimationUtils.java:60-67), and zombie and skeleton arm animations do the same.
  - **Effect: every still humanoid (Hypixel NPCs, idle dungeon zombies, skeletons, Lost Adventurers) has frozen idle arm sway** for up to `stateExpiryTicks` + spread, 1200-1400 ticks (60-70 s, Tunables.java:90-91), then snaps.
  - Same mechanism hits:
    - sheep "jeb_" rainbow;
    - the shake from freezing or converting (setupRotations uses ageInTicks);
    - warden, bee and parrot idle animations.
  
  **C2. HIGH, rule 2/3, default on: client-side tick animations outside the six tracked values freeze on still entities.**
  - Static validity only checks walk position/speed, swim and elytra x/y/z (`fillAnimation`/`matchesAnimation`, :829-854) plus `isSettled` (:953-980).
  - Not covered, all frozen at the frame the entry was stored:
    - slime and magma cube squish decay after landing (VAN AbstractCubeMob.java:121-122, :149-150; the mob is still between jumps, so it stays squashed);
    - creeper swell and flash (`getSwelling`, a client counter; VAN CreeperRenderer.java:49);
    - sheep eat-grass head (`eatAnimationTick`, VAN Sheep.java:102-133; entity event 10 only invalidates once, ClientPacketListenerMixin.java:69-73);
    - wolf shake, iron-golem attack, and anything else driven by an entity-event counter;
    - enderman "creepy" random render offset, computed at submit time and then replayed.
  
  **Root cause of C1 and C2:** staticness is decided by a hand-written allowlist of inputs. The real invariant is "the extracted state is unchanged".
  
  **Fix for C1 and C2:**
  - Always re-extract. The live path already does this cheaply with appearance gating.
  - Replay or retain geometry only when this frame's extracted state equals last frame's: a field-wise compare or a zero-alloc hash of the vanilla output, which is the same comparison the pose shadow does.
  - This is lossless, and removes `isStaticPoseEntity`, `fillAnimation` and the ageInTicks special case.
  - The static path also has no A/B switch of its own: "Reuse Entity States" off still leaves static caching, SubmitReplay and GPU retention on (:514-679; the toggle only gates the live path at :108). Add one.
  
  **C3. MEDIUM, rule 3, default on: static path shows several fields up to 5 ticks (250 ms) late.**
  - The static path only revalidates these fields on `slowCheck` (:590-608, :634-639), every `entityStateRecheckTicks` (default 5):
    - name tag and below-name score after team prefix/suffix or score packets (Hypixel player tags use team prefixes);
    - light after a block or light change (torch placed or broken);
    - outline colour after a team colour change;
    - `isInvisibleToPlayer` after team see-invisibles changes;
    - player skin or cape finishing download (Hypixel NPC skins pop in late);
    - spectator state;
    - `isInWater`;
    - F1 hiding name tags.
  - StateVerifier legalises exactly these as "late" through SLOW_FIELDS (StateVerifier.java:21-23) plus a blanket `.nameTag*` exemption (:105).
  - The setting text "no change signal" (AeternaModule.kt:53) is false. The live path already keys on them: HudVersions.tab for team/score/objective packets (TabListVersionMixin.java:24-62), the light epoch (LightEpochMixin), and the synced-data version (:398-410).
  - Fix:
    - Compare the cheap fields every frame (isInWater, isSpectator, skin identity, outline colour, `gui.hud.isHidden()`).
    - Key name, score and light on tab version and light epoch, exactly like `poseNameTagsDue` and `lightDue`.
    - Turn the slow check into a shadow-only verifier.
    - Delete SLOW_FIELDS, so any late field counts as "wrong".
  - Rigid moving armor stands (:545-560) hit the same light lateness while moving.
  
  **C4. HIGH, rule 2, default on: live mobs and players holding player-head items keep the default (Steve/Alex) skin.**
  - `ItemAppearanceCache.classify` whitelists SpecialModelWrapper as stack-only (ItemAppearanceCache.java:155).
  - But `PlayerHeadSpecialRenderer.extractArgument` reads the async skin cache via `getOrDefault`, which returns the default until the download finishes (VAN client/renderer/special/PlayerHeadSpecialRenderer.java:50-52, PlayerSkinRenderCache.java:61-63).
  - The live path then reuses the default-skin resolution while the stack instance is unchanged (`tryReuse`, :38-55). Live entries survive synced-data changes (SynchedEntityDataMixin.java:73-76), so this can last indefinitely.
  - Applies to held items through ArmedItemModelCacheMixin and to the non-skull worn-head path through LivingItemModelCacheMixin. Worn skulls are fine because they resolve at submit time (VAN CustomHeadLayer.java:76-78).
  - The static path does guard this (`isSteady` profile `isDone`, RenderStateCache.java:982-993). The comment at :868-869 claiming live states don't need it is wrong.
  - ItemModelMemo uses the same classify for leaves (ItemModelMemo.java header).
  - Fix: classify SpecialModelWrapper per renderer class. Treat PlayerHeadSpecialRenderer as stack-only only once `lookup(profile).isDone()`; otherwise resolve live. Pin it with a test.
  
  ### BUGS
  - **MEDIUM:** `isSteady` (:982-993) treats only CLOCK, COMPASS and RECOVERY_COMPASS as time-dependent. Static held items whose model tree reads `local_time`, `time`, `cooldown` and similar properties (custom resource packs) freeze. Fix: reuse `ItemAppearanceCache.classify`, one source of truth.
  - **LOW:** the static path doesn't see attribute changes (SCALE, NAME_TAG_DISTANCE via UpdateAttributes, which is not synced data), so `state.scale` and name range stay stale until the slow check or expiry. No impact on Hypixel 1.8.
  - **LOW:** a sleeping local player in first person is extracted twice per frame (VAN LevelExtractor.java:284 and :431). Both go through the Redirect and receive the same cached state instance, so the world list and the player state alias one object, where vanilla has two.
  - **LOW:** PROMOTED (:87) is never cleared, so a type promoted by one mismatch stays on full evaluation for the session. Defensible, but nothing on the HUD says it can't reset.
  - **LOW:** `onNameDataChanged` in DYNAMIC mode drops live entries too (EntityResident.java:146-153), which the SynchedEntityDataMixin comment says it avoids. Perf only: an extra allocation on name change.
  - **LOW:** StateVerifier skips any vanilla field whose name starts with "cached" (StateVerifier.java:249), a silent blind spot.
  
  ### Checked OK
  - **Live path** (:104-170) re-runs the full vanilla extract every frame.
    - Name gating re-evaluates `shouldShowName` and both distance ranges every frame and rebuilds on identity, flags, synced data, tab version or show bits; the attachment is recomputed every frame (:359-395).
    - Light keys on probe block (same as vanilla `getLightProbePosition` = eye position, VAN Entity.java:2058), synced data, tick and light epoch.
    - Equipment checks identity and count, then `matches` (:446-469).
    - The canCache memo is per (tick, data version), with per-frame inputs checked separately.
  - Hurt, death, swing, item use and fire all drop or refresh the same frame.
  - World swap: epoch bump.
  - Thread: everything is guarded by `isSameThread`.
  
  ==================================================
  ## 3. Entity instancing (forked audit, summarised)
  
  What the fork verified as correct:
  - The vanilla walk is replicated exactly: overlay, light, tint, fog and normals.
  - Draws happen at vanilla's own slot inside `executeGroup`.
  - No conflicts with Sodium (only `translateAndRotate` and `Cube.compile` are touched, and both are reused), Polydium or ModernFix.
  - The hot path allocates nothing, frees are fenced, and drawing is same-frame (no rule 3 issue).
  
  Findings:
  - **MEDIUM, rule 2, default on:** resource packs that override `core/entity.vsh`, `rendertype_outline.vsh` or their includes are silently bypassed. The twin pipeline swaps in our vertex shader (RetainedPipelines.java:172-231); varying changes can also break linking. Fix: build the twin from the live vsh source on reload, as TerrainMdiPipelines does, or detect pack overrides and disable with a reason shown on the HUD.
  - **MEDIUM bug:** `evictIfOverCap` (RetainedModelEngine.java:628-655) can't evict when every mesh is used within 2 frames. It still allocates, sorts more than 4096 entries and logs every frame. Fix: proper LRU, evict only on growth, rate-limited log, cap-pressure counter on the HUD.
  - **MEDIUM-LOW crash risk:** parts added after the model is constructed are missing from `Model.allParts`, so they have no mesh and hit an NPE in `RECORD_SINK` (:357, :383, :883-886). Fix: ensure and validate through the same walk, and treat a null mesh as a rollback.
  - **LOW:**
    - EQUAL-depth armor-trim decals can flicker because positions differ by about one ulp and the shaders lack `invariant gl_Position`.
    - Temporary failures (mesh failure, not compiled) are cached as permanent denies (:337-357, :683-713).
    - The slab bump allocator fragments.
    - Opaque slots re-sorted by mesh id change the winner on exactly coplanar fragments.
    - A failed upload drops one frame of entities.
    - The "bit-identical" doc overclaims.
    - The ring grow closes the old buffer without the fenced retire.
    - Unexposed constants: `max(64, ...)`, `cap - cap/4`, `frameId - 2` (whose comment says one frame).
  - **Perf:** bake all part meshes at resource reload instead of on first sight (`buildMesh` :318-363). Add a per-model "meshes live" generation counter. Bucket records at record time instead of sorting every frame.
  - **Cross-scope, likely rule 2, default on:** RenderTypeGroupReorderMixin.java:8-11 forces `canReorder=true` even for strictly ordered translucent groups (vanilla passes `!strictlyOrdered`). Its only gate is ImmediatelyFast being installed (AeternaMixinPlugin.java:60), and ImmediatelyFast is disabled in this pack. Whoever owns render-type batching should check it.
  
  ==================================================
  ## 4. Entity visibility (forked audit, summarised)
  
  Facts the findings rest on:
  - Packets apply every frame (VAN Minecraft.java:1206).
  - Sodium keeps named and glowing entities (`SodiumWorldRenderer.isEntityVisible`).
  - Vanilla name tags draw through walls (`seeThrough = !isDiscrete`, VAN EntityRenderer.java:131/136).
  - Wall culling is on by default (EntityCulling.kt:23/33/65-67).
  
  Contract violations:
  - **V1, CRITICAL, rule 3, default on: a mob coming round a corner appears late.** "Hidden" line-of-sight results are reused:
    - for the rest of the tick (`losFastSameTick`, SVC = SpatialVisibilityCache.java:659-661; camera moves under 2 blocks per axis are ignored, and so is entity position) – up to about 11 frames at 240 FPS;
    - on every tick frame, where the ray budget is forced to 0 (SVC:260) and results under 4 ticks old are deferred (SVC:138-141, 666-675) – +1 frame, and up to 200 ms all the time at 20 FPS or below;
    - for "still" entities for up to 7 ticks with moves under 0.25 blocks (SVC:640-648) – walking about 2 ticks, a slow drift up to 400 ms;
    - for far mobs for 1-2 ticks;
    - when the budget is spent, for up to 3 ticks while skipping the geometry epoch (SVC:672).
    
    The same staleness applies to tags in Hide mode (NameTagVisibility.java:93-109). Fix: never reuse a "hidden" answer; recheck hidden, in-frustum entities every frame at the drawn (lerped) position.
  - **V2, HIGH, rule 2, default on: the wall cull is not conservative.**
    - It casts 4 rays at 50/65/90% height and 0.45 width (NameTagVisibility.java:161-189), so legs, arms and weapons sticking out are ignored and the whole mob disappears.
    - It aims at the tick position, not the lerped position (SVC:662-664, 700-702).
    - Unmeshed chunks count as walls.
    
    Fix: Sodium section visibility as the only default cull; make the voxel rays opt-in and labelled.
  - **V3, CRITICAL, rule 2: "Wall Nametags" defaults to Hide** (AeternaModule.kt:63, Aeterna.java:46/:342, fallback AeternaModule.kt:496). That hides teammate, player, NPC, named-mob and hologram tags that vanilla and vanilla+Sodium show through walls (EntityRendererNameDisplayMixin.java:30-38, SVC:548-553, 582-590, 840-841, 870). **Answer to your question: yes, this is a perceivable default change, a violation.** Fix: default to Vanilla, after fixing V4.
  - **V4, HIGH: the "Vanilla" nametag mode isn't vanilla.**
    - Named or hologram residents in sections Sodium considers hidden are skipped, tag included (SVC:838-861, 1040-1057).
    - Named retained mobs that fail the ray check lose their tag (SVC:843-847).
    
    Fix: one shared predicate that reproduces Sodium's `isEntityVisible` order (keep named/glowing first).
  - **V5, HIGH, default on: "Hide Unseen Rooms" culls named non-starred tag stands** (EntityCulling.kt:95-118). It tests only the centre column (EntityVisState.java:94-95), so a mob straddling a doorway can vanish while partly visible.
  - **V6, MEDIUM:** the prefilter's frustum box is smaller than vanilla's `getBoundingBoxForCulling().inflate(0.5)` for dragon-head wearers, Illusioner, thrown trident, Sniffer and display-block minecarts (EntityVisState.java:79-92).
  - **V7, MEDIUM:** Sodium visibility is reused while the camera is still (SVC:300-309), so a door opening shows the entity up to 1 tick late.
  - **V8, MEDIUM:** the hide-prefilter decision is cached per tick (SVC:430-439, 409-412) while hide inputs change per frame.
  
  Bugs:
  - **B1, MEDIUM:** per-tick caches are keyed on `level.getGameTime()`, which server time packets rewind (VAN ClientLevel.java:446-448), so stale entries look fresh. Fix: a monotonic client tick counter.
  - **B2, MEDIUM:** load grace is bypassed by direct Sodium queries (SVC:551, 839-841, 1044).
  - **B3, MEDIUM, unverified:** the starred flag is locked at the first name seen (NameTagVisibility.java:56-69). Check against the recorder data.
  - **B4-B7, LOW:**
    - armor-stand skip edge cases;
    - partialTick ignores tick freeze (SVC:250);
    - `FRAME_SURVIVORS` (SVC:396) keeps the old world alive after a swap until the next extract;
    - guessed constants not surfaced: tick-frame budget 0, armor-stand width 0.5, hologram boxes.
  - **Hide features:** Early Pickup, own arrows and Hide Players (default false, Visibility.kt:155) are gameplay features with their own toggles.
  
  Perf: replace the voxel rays with Sodium's graph (zero rays; also removes V1 and V2); add per-reason skip counters first; merge the nametag and body ray caches; decide the vanilla fallback before building EntityVisState.
  
  ==================================================
  ## 5. Monitor-refresh-rate pacing remnants
  - RefreshRatePacer (the monitor-Hz entity pose pacing) was deleted in 7c1ab3e1. Nothing in src still references it (grep for RefreshRatePacer, detectedHz, pacer: no hits).
  - **LOW remnant:** ConfigMigration.kt:414 still renames "Monitor-Hz Animations" to "Monitor-Hz Mobs", a setting that no longer exists. It writes an orphan key into migrated configs; remove it.
  - **LOW:** the comment at RenderStateCache.java:610 ("no paced staleness") refers to the removed system.
  - The only refresh-rate use left is ChunkBuildEngine/ChunkBuildState, which is chunk-build scope, not entities.
  
  ==================================================
  ## RANKED LIST
  1. CRITICAL, V3: Wall Nametags defaults to Hide (rule 2).
  2. CRITICAL, V1: reused "hidden" results make mobs coming round corners appear 1-8 ticks late (rule 3).
  3. HIGH, C1: still humanoids' arm sway and other ageInTicks animations frozen for up to 60-70 s (rule 2).
  4. HIGH, C2: slime squish, creeper swell, sheep eating and similar animations freeze on still entities (rule 2/3).
  5. HIGH, C4: held player-head items on live entities stuck on the default skin (rule 2).
  6. HIGH, V2: 4-ray, tick-position wall cull is not conservative (rule 2).
  7. HIGH, V4: "Vanilla" nametag mode isn't vanilla.
  8. HIGH, V5: unseen-room cull removes named tags.
  9. HIGH (tech debt / misleading UI), item 1: Mob Smoothness does nothing for living entities and its description is false; needs retargeting at SteppedInterpolationHandler with steps measured from data.
  10. MEDIUM, C3: static-path slow-check fields 250 ms late. The change signals already exist; delete SLOW_FIELDS.
  11. MEDIUM: instancing twin bypasses core-shader resource packs (rule 2).
  12. MEDIUM: B1 (rewindable gameTime keys), V6, V7, V8, B2, B3; eviction thrash; `isSteady` vs `classify` mismatch.
  13. MEDIUM-LOW: allParts NPE crash risk.
  14. MEDIUM: static path has no A/B switch of its own.
  15. LOW: Display clamp in Mob Smoothness, attribute staleness, aliasing of the double-extracted local player, PROMOTED never cleared, verifier "cached" field blind spot, instancing LOW items (trim invariant, permanent temporary denies, fragmentation, coplanar sort, upload frame drop), ConfigMigration Monitor-Hz remnant.
  
  Biggest single architectural fix: **always re-extract, and retain or replay geometry only when the extracted state is identical to last frame's.** That fixes C1-C3 at once and removes the hand-maintained allowlists.
