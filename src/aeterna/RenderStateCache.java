package io.github.aeterna;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.hologram.HologramFastPath;
import io.github.aeterna.mixin.EntityRendererInvoker;
import io.github.aeterna.residency.EntityResident;
import java.util.Objects;
import net.minecraft.client.Minecraft;
import net.minecraft.client.entity.ClientAvatarEntity;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.squid.Squid;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

// Living entities keep one render state re-extracted in place every frame (appearance inputs change-gated, verified by the pose
// shadow). Recorded submits are replayed only when the extracted state equals last frame's field for field (StateKey).
public final class RenderStateCache {
   private static int epoch;
   public static long hits;
   public static long rebuilt;
   public static long stored;
   private static boolean frameShadows;
   private static boolean frameFirstPerson;
   // Non-null only while a live entry is being re-extracted in place (render thread); gates the appearance wraps.
   private static @Nullable Entry refreshing;
   private static boolean refreshingRecheck;
   private static float refreshingPartialTick;
   private static boolean refreshingEquipPromoted;
   // Project J pose-only refresh. A/B: off = the pre-J wrap keys (name: identity/flags/distance crossings, light: probe block,
   // canCache's tick-only checks every frame, plus the periodic Appearance Recheck those keys need). On = keys also cover synced
   // data, team/score packets, light engine changes and vanilla's own shouldShowName, nameTagAttachment follows yRot(partialTick)
   // every frame, canCache's tick-only part is memoized per entity tick. Shadow: every Tunables.poseShadowEveryFrames frames an
   // entity's gated state is diffed against a fresh vanilla extract.
   public static volatile boolean poseOnlyRefresh = true;
   public static volatile boolean poseShadow = false;
   // Replay gate (Render Engine > Visuals > Replay Unchanged Entities). Off = never replay an entity state (every frame submitted
   // the vanilla way). Shadow: every Tunables.replayShadowEveryFrames frames a replayable state is submitted the vanilla way and
   // compared with the record (SubmitReplay.endRecord counts a mismatch).
   public static volatile boolean replayUnchanged = true;
   public static volatile boolean replayShadow = false;
   // Submit-static key (Replay Through Idle Animation): for renderers SubmitProfile proves never read ageInTicks / walk / wiggle at
   // submit, a state differing only there replays last frame's submits; the model is still posed live at prepare. Off = full key.
   public static volatile boolean submitStaticKey = true;
   // bumped where the client light storages publish new data (LightSectionSwapMixin, swapSectionMap RETURN): any block/sky light
   // change can change an entity's packed light this frame, and a refresh after the bump reads the published data
   private static volatile int lightEpoch;
   // steps a pose shadow mismatch promoted back to full per-frame evaluation, per entity type (bit STEP_*). Sticky for the session
   // (cleared when Pose-Only Refresh is switched): a type that once differed stays exact.
   public static final int STEP_NAME = 1;
   public static final int STEP_LIGHT = 2;
   public static final int STEP_EQUIPMENT = 4;
   public static final int STEP_CAN_CACHE = 8;
   private static final java.util.IdentityHashMap<net.minecraft.world.entity.EntityType<?>, int[]> PROMOTED = new java.util.IdentityHashMap<>();
   // true while the pose shadow's reference extract runs: every wrap passes through (= vanilla)
   private static boolean shadowFull;

   private RenderStateCache() {
   }

   public static void newFrame() {
      Minecraft mc = Minecraft.getInstance();
      frameShadows = mc.options.entityShadows().get();
      frameFirstPerson = mc.options.getCameraType().isFirstPerson();
      LiveStateStats.frames++;
      LiveStateStats.timed = LiveStateStats.hudTimed || io.github.aeterna.prof.AeternaProfiler.active;
      ReplayRoute.newFrame(LiveStateStats.frames);
   }

   // Live entries re-run vanilla extract IN PLACE every frame on the cached state object: pose, limbs, shadow and
   // position are all sampled at this frame's partialTick (a pose older than its position reads as jitter), with no
   // new state allocations. Appearance inputs (items, light, name tag) are change-cached by the wraps below.
   private static @Nullable EntityRenderState refreshLive(
      Entity entity, CacheHolder holder, Entry entry, EntityRenderState state, Minecraft mc, EntityRenderDispatcher dispatcher, float partialTick
   ) {
      int fallback = -1;
      if (!Aeterna.reuseEntityStates) {
         fallback = LiveStateStats.FB_DISABLED;
      } else if (entity == dispatcher.crosshairPickEntity) {
         fallback = LiveStateStats.FB_PICK;
      } else if (entity == mc.getCameraEntity() && !(entity instanceof LocalPlayer && frameFirstPerson)) {
         fallback = LiveStateStats.FB_CAMERA;
      } else if (entry.renderer == null
         || !liveStateType(entity, state)
         || (entity instanceof ClientAvatarEntity avatar && state instanceof AvatarRenderState avatarState && !avatarState.skin.equals(avatar.getSkin()))) {
         // skin model change can swap the renderer (wide/slim)
         fallback = LiveStateStats.FB_RENDERER;
      }
      if (fallback >= 0) {
         LiveStateStats.fallback(fallback);
         holder.aeterna$setEntry(null);
         return null;
      }

      // The old (pre pose-only) keys have no signal for team formatting or in-place light changes: only that A/B path rechecks.
      boolean recheck = false;
      if (!poseOnlyRefresh) {
         int tick = entity.tickCount;
         recheck = tick >= entry.nextSlowCheck || tick < entry.nextSlowCheck - Aeterna.entityStateRecheckTicks;
         if (recheck) {
            entry.nextSlowCheck = tick + Aeterna.entityStateRecheckTicks;
            readNameRanges(entity, entry);
         }
      }
      boolean timed = LiveStateStats.timed;
      long startNs = timed ? System.nanoTime() : 0L;
      // allocation probe = a JNI ThreadMXBean call: sampled 1 of N refreshes (scaled up in LiveStateStats), not 2 per refresh
      boolean allocSample = timed && LiveStateStats.allocSampleDue();
      long startBytes = allocSample ? LiveStateStats.allocBytes() : 0L;
      // a cached light frame serves the state's field as it is now: differing from what the last refresh left = written in between
      entry.lightMutated = state.lightCoords != entry.lightValue;
      refreshing = entry;
      refreshingRecheck = recheck;
      refreshingPartialTick = partialTick;
      refreshingEquipPromoted = promoted(entity, STEP_EQUIPMENT);
      try {
         ((EntityRendererInvoker)entry.renderer).aeterna$extractRenderState(entity, state, partialTick);
         ((EntityRendererInvoker)entry.renderer).aeterna$finalizeRenderState(entity, state);
         FreshStateMark.markRefreshed(entity, state);
         entry.lightValue = state.lightCoords;
      } finally {
         refreshing = null;
      }
      // other mods' per-state bookkeeping (counter mods, SubtleEffects) reset as on a freshly constructed state
      ModCompat.startFrame(entity, state, partialTick);
      LiveStateStats.refreshes++;
      if (timed) {
         LiveStateStats.noteRefresh(System.nanoTime() - startNs, allocSample ? LiveStateStats.allocBytes() - startBytes : -1L);
      }
      if (poseShadow && poseOnlyRefresh && Aeterna.entityAppearanceCache && shadowDue(entity)) {
         poseShadowCheck(entity, entry, state, dispatcher, partialTick);
      }

      if (!liveCacheable(entity, entry, state, mc)) {
         LiveStateStats.fallback(LiveStateStats.FB_CAN_CACHE);
         holder.aeterna$setEntry(null);
         return null;
      }
      if (state instanceof SubmitHolder stateHolder) {
         stateHolder.aeterna$setLiveRefresh(true);
         applyNametagVisibility(entity, state, stateHolder);
         replayGate(entry, state, stateHolder);
      }
      entry.lastRefreshFrame = LiveStateStats.frames;
      hits++;
      PolydiumProbe.onHit(entity, state);
      if (StateVerifier.active) {
         EntityRenderState fresh = StateVerifier.fresh(dispatcher, entity, partialTick);
         PolydiumProbe.onVerify(state, fresh);
         StateVerifier.check(entity, state, fresh);
         if (state.lightCoords != fresh.lightCoords) {
            lightVerifyMismatch(entity, entry, state, fresh, partialTick);
         }
      }
      return state;
   }

   // staticPose = this frame's state equals last frame's (fixed vertices); submitStatic = every field the submit reads does (replay
   // the submits). Anything else bumps the pose version, dropping older records.
   static void replayGate(Entry entry, EntityRenderState state, SubmitHolder holder) {
      ReplayRoute route = entry.route;
      if (!replayUnchanged || route == null) {
         submitVanilla(entry, holder);
         LiveStateStats.replayOff++;
         return;
      }
      if (!route.gateRuns) {
         // ReplayRoute: the gate costs this class more than it saves
         submitVanilla(entry, holder);
         LiveStateStats.replayRouted++;
         return;
      }
      boolean timed = LiveStateStats.timed;
      boolean measured = route.rateMeasured;
      long t0 = timed || measured ? System.nanoTime() : 0L;
      int first = gateCompare(entry, state, holder, entry.keyValid);
      if (timed || measured) {
         long ns = System.nanoTime() - t0;
         if (timed) {
            LiveStateStats.noteReplayGate(ns);
            StateKey.noteGate(state, ns);
         }
         if (measured) {
            route.gated(ns);
         }
      }
      boolean submitSame = StateKey.submitSame;
      holder.aeterna$setStaticPose(first == -1);
      holder.aeterna$setSubmitStatic(submitSame);
      if (first == -1) {
         LiveStateStats.replaySame++;
      } else if (submitSame) {
         LiveStateStats.replaySubmitSame++;
      } else {
         holder.aeterna$bumpPoseVersion();
         if (first == -2) {
            LiveStateStats.replayUnkeyable++;
         } else if (first == StateKey.AGE_CHANGED) {
            LiveStateStats.replayAgeChanged++;
         } else if (entry.keyValid) {
            LiveStateStats.replayChanged++;
         }
      }
      entry.keyValid = first != -2 && first != StateKey.AGE_CHANGED;
   }

   // the gate-off path: nothing compared or recorded, the submit runs the vanilla way
   static void submitVanilla(Entry entry, SubmitHolder holder) {
      holder.aeterna$setStaticPose(false);
      holder.aeterna$setSubmitStatic(false);
      holder.aeterna$bumpPoseVersion();
      entry.keyValid = false;
   }

   private static int gateCompare(Entry entry, EntityRenderState state, SubmitHolder holder, boolean valid) {
      long extra = (holder.aeterna$nametagVisible() ? 1L : 0L) | (holder.aeterna$nametagPartial() ? 2L : 0L);
      SubmitProfile profile = entry.profile;
      if (!submitStaticKey || profile == null || !(state instanceof LivingEntityRenderState living)) {
         return StateKey.compareAndStore(state, entry.key, valid, extra);
      }
      int ex = profile.exclusions(living);
      if (ex == 0) {
         return StateKey.compareAndStore(state, entry.key, valid, extra);
      }
      return StateKey.compareAndStore(state, entry.key, valid, extra, ex,
         SubmitProfile.shakeTerm((net.minecraft.client.renderer.entity.LivingEntityRenderer<?, ?, ?>)entry.renderer, living),
         SubmitProfile.spinTerm(living), SubmitProfile.wiggleTerm(living));
   }

   /** SubmitReplay.tryReplay: this replayable state is submitted the vanilla way this frame and compared with its record. */
   public static boolean replayShadowDue(Object state) {
      if (!replayShadow) {
         return false;
      }
      int every = Math.max(1, Tunables.replayShadowEveryFrames);
      int id = state instanceof FastHashHolder h ? h.aeterna$idHash() : System.identityHashCode(state);
      return Math.floorMod(LiveStateStats.frames + id, (long)every) == 0L;
   }

   /** True only while a cached live state is being re-extracted: every appearance wrap is a pass-through otherwise. */
   public static boolean refreshingLive() {
      return refreshing != null;
   }

   public static boolean appearanceCaching() {
      // item model wraps (ItemAppearanceCache / ItemModelMemo): off for a type the pose shadow promoted (equipment/items differed)
      return refreshing != null && Aeterna.entityAppearanceCache && !shadowFull && !refreshingEquipPromoted;
   }

   static boolean shadowDue(Entity entity) {
      int every = Math.max(1, Tunables.poseShadowEveryFrames);
      return Math.floorMod(LiveStateStats.frames + entity.getId(), (long)every) == 0L;
   }

   static boolean promoted(Entity entity, int step) {
      if (PROMOTED.isEmpty()) {
         return false;
      }
      int[] mask = PROMOTED.get(entity.getType());
      return mask != null && (mask[0] & step) != 0;
   }

   /** EntityEngine: Pose-Only Refresh switched (either way) = every type gets a fresh evaluation. */
   public static void clearPromotions() {
      if (!PROMOTED.isEmpty()) {
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[EntityState][PoseShadow] promotions cleared ({})", promotedSummary());
         }
         PROMOTED.clear();
      }
   }

   public static void bumpLightEpoch() {
      lightEpoch++;
   }

   public static int lightEpoch() {
      return lightEpoch;
   }

   // SynchedEntityDataMixin: a synced value of an entity with a cached entry changed (any frame: packets run between ticks).
   public static void onDataChanged(Entry entry) {
      entry.dataVersion++;
   }

   public static long ecTagInputChanges;

   /**
    * EngineerClient's per-entity inputs to this entity's name tag (EntityRendererMixin.getNameTag -> Visibility.damageName,
    * HighlightLook.tagName) and to its EC hide decision changed (a tag claimed / unclaimed): the live name, the hologram name and
    * bounds, and the EC hide verdict all rebuild. The single entry point (replay audit A1): callers never set
    * EntityResident.dirtyName or clear the EC hide cache themselves. Their settings need nothing here: they bump
    * HudVersions.settings, which both name caches key on. Client thread.
    */
   public static void onEcTagInputsChanged(Entity entity) {
      if (!(entity instanceof CacheHolder holder)) {
         return;
      }
      ecTagInputChanges++;
      Entry entry = holder.aeterna$entry();
      if (entry != null) {
         entry.nameInputs++;
      }
      EntityResident resident = holder.aeterna$resident();
      if (resident != null) {
         resident.onNameDataChanged();
      }
      holder.aeterna$clearEcHide();
   }

   static long nameEcKey(int entityInputs, int settings) {
      return ((long)entityInputs << 32) | (settings & 0xFFFFFFFFL);
   }

   /** Promotions so far, "type:steps" (HUD / prof). */
   public static String promotedSummary() {
      if (PROMOTED.isEmpty()) {
         return "-";
      }
      StringBuilder sb = new StringBuilder();
      for (java.util.Map.Entry<net.minecraft.world.entity.EntityType<?>, int[]> e : PROMOTED.entrySet()) {
         if (sb.length() > 0) {
            sb.append(' ');
         }
         sb.append(e.getKey().toShortString()).append(':').append(stepNames(e.getValue()[0]));
      }
      return sb.toString();
   }

   public static String stepNames(int mask) {
      StringBuilder sb = new StringBuilder();
      if ((mask & STEP_NAME) != 0) sb.append("name,");
      if ((mask & STEP_LIGHT) != 0) sb.append("light,");
      if ((mask & STEP_EQUIPMENT) != 0) sb.append("equipment,");
      if ((mask & STEP_CAN_CACHE) != 0) sb.append("canCache,");
      return sb.length() == 0 ? "-" : sb.substring(0, sb.length() - 1);
   }

   // The state fields each gated step writes, derived from the 26.3 bytecode and pinned by StepFieldsBytecodeTest: name = every
   // EntityRenderState field stored by EntityRenderer / LivingEntityRenderer.extractNameTags and the renderer methods it calls
   // (transitively, every override in the jar); light = the field EntityRenderer.extractRenderState stores the result of
   // getPackedLightCoords into. A game update that adds a write fails the test instead of silently mis-attributing a diff.
   public static final java.util.Set<String> NAME_STEP_FIELDS = java.util.Set.of("distanceToCameraSq", "nameTag", "nameTagAttachment", "scoreText");
   public static final java.util.Set<String> LIGHT_STEP_FIELDS = java.util.Set.of("lightCoords");

   /**
    * Which gated step owns a differing state field path (StateVerifier.diffPaths form, e.g. ".nameTag", ".headEquipment.count").
    * Name: NAME_STEP_FIELDS; light: LIGHT_STEP_FIELDS; any other field is written by vanilla every frame, so a diff there can only
    * come from the item model wraps.
    */
   public static int stepOfField(String path) {
      String top = path.startsWith(".") ? path.substring(1) : path;
      int dot = top.indexOf('.');
      if (dot >= 0) {
         top = top.substring(0, dot);
      }
      int bracket = top.indexOf('[');
      if (bracket >= 0) {
         top = top.substring(0, bracket);
      }
      if (top.indexOf('$') >= 0) {
         // another mod's mixin bookkeeping on the state (owner$field): not a vanilla output, counted and logged only
         return 0;
      }
      if (NAME_STEP_FIELDS.contains(top)) {
         return STEP_NAME;
      }
      return LIGHT_STEP_FIELDS.contains(top) ? STEP_LIGHT : STEP_EQUIPMENT;
   }

   // Every N frames per entity: the gated state vs a fresh vanilla extract (every wrap passing through). A differing field promotes
   // its step to full per-frame evaluation for the entity type (logged) and the fresh values are taken for this frame.
   private static void poseShadowCheck(Entity entity, Entry entry, EntityRenderState state, EntityRenderDispatcher dispatcher, float partialTick) {
      LiveStateStats.poseShadowChecks++;
      EntityRenderState fresh;
      shadowFull = true;
      try {
         fresh = StateVerifier.fresh(dispatcher, entity, partialTick);
      } finally {
         shadowFull = false;
      }
      java.util.List<String> diffs = StateVerifier.diffPaths(state, fresh);
      if (diffs.isEmpty()) {
         return;
      }
      LiveStateStats.poseShadowMismatches++;
      int[] mask = PROMOTED.computeIfAbsent(entity.getType(), t -> new int[1]);
      int before = mask[0];
      for (int i = 0; i < diffs.size(); i++) {
         mask[0] |= stepOfField(diffs.get(i));
         LiveStateStats.notePoseShadowField(entity.getType().toShortString() + "." + diffs.get(i).substring(1));
      }
      if (mask[0] != before) {
         Aeterna.LOG.warn("[EntityState][PoseShadow] type={} fields={} promoted={} (now full per-frame for this type)",
            entity.getType().toShortString(), diffs, stepNames(mask[0] & ~before));
      }
      // this frame shows vanilla's values: re-extract in place with every wrap passing through
      shadowFull = true;
      try {
         ((EntityRendererInvoker)entry.renderer).aeterna$extractRenderState(entity, state, partialTick);
         ((EntityRendererInvoker)entry.renderer).aeterna$finalizeRenderState(entity, state);
      } finally {
         shadowFull = false;
      }
      entry.nameShow = -1;
      entry.lightKey = Long.MIN_VALUE;
   }

   // canCache(live) split: the per-frame inputs (fresh state fields, pick/camera handled by refreshLive's fallbacks, removal) every
   // frame; the rest reads tick-updated entity data only (vehicle, type), memoized per (entity tick, synced-data version). Either
   // answer keeps the visible result vanilla's: a live entry is fully re-extracted every frame and a non-cacheable one falls back to
   // vanilla. Keyed on the entity's own tickCount (monotonic on the client), not level game time (server time packets rewind it).
   private static boolean liveCacheable(Entity entity, Entry entry, EntityRenderState state, Minecraft mc) {
      if (!poseOnlyRefresh || promoted(entity, STEP_CAN_CACHE)) {
         return canCacheLive(entity, state, mc);
      }
      if (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation || entity.isRemoved()) {
         return false;
      }
      int tick = entity.tickCount;
      if (entry.canCacheTick == tick && entry.canCacheData == entry.dataVersion) {
         LiveStateStats.canCacheMemoHits++;
         boolean ok = entry.canCacheOk;
         if (poseShadow && shadowDue(entity)) {
            boolean full = canCacheLive(entity, state, mc);
            if (full != ok) {
               LiveStateStats.canCacheMemoMismatches++;
               PROMOTED.computeIfAbsent(entity.getType(), t -> new int[1])[0] |= STEP_CAN_CACHE;
               Aeterna.LOG.warn("[EntityState][PoseShadow] type={} canCache memo={} full={} -> promoted canCache", entity.getType().toShortString(), ok, full);
               return full;
            }
         }
         return ok;
      }
      boolean ok = canCacheLive(entity, state, mc);
      entry.canCacheTick = tick;
      entry.canCacheData = entry.dataVersion;
      entry.canCacheOk = ok;
      LiveStateStats.canCacheMemoMisses++;
      return ok;
   }

   // extractNameTags wrap: false = keep the cached name tag / score text; distance and attachment are refreshed for this frame.
   public static boolean nameTagsDue(Entity entity, EntityRenderer<?, ?> renderer, EntityRenderState state) {
      Entry e = refreshing;
      if (e == null || !Aeterna.entityAppearanceCache || shadowFull) {
         return true;
      }
      if (poseOnlyRefresh) {
         return poseNameTagsDue(entity, renderer, state, e);
      }
      EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
      if (dispatcher.camera == null) {
         return true;
      }
      double distSq = dispatcher.distanceToSqr(entity);
      Component custom = entity.getCustomName();
      readNameInputs(entity, e);
      Object team = e.teamNow;
      int flags = nameFlags(entity);
      if (nameRefreshDue(refreshingRecheck, custom != e.nameCustom || team != e.nameTeam, flags, e.nameFlags, e.nameBuiltAtSq, distSq, e.nameRangeSq, e.scoreRangeSq)) {
         e.nameCustom = custom;
         e.nameTeam = team;
         e.nameFlags = flags;
         e.nameBuiltAtSq = distSq;
         LiveStateStats.nameMisses++;
         return true;
      }
      state.distanceToCameraSq = distSq;
      LiveStateStats.nameHits++;
      return false;
   }

   // Pose-only name tags: vanilla's own show decision (shouldShowName + both distance ranges, attributes read live) every frame; the
   // Components (display name, below-name score) are rebuilt when any of their inputs changed: custom name / team identity, synced
   // data, team / score / objective packets (HudVersions.tab), or the show decision itself. The attachment depends on
   // yRot(partialTick) and is recomputed every frame exactly as vanilla does.
   private static boolean poseNameTagsDue(Entity entity, EntityRenderer<?, ?> renderer, EntityRenderState state, Entry e) {
      EntityRenderDispatcher dispatcher = Minecraft.getInstance().getEntityRenderDispatcher();
      if (dispatcher.camera == null || promoted(entity, STEP_NAME)) {
         return true;
      }
      double distSq = dispatcher.distanceToSqr(entity);
      readNameInputs(entity, e);
      double nameRange = e.nameRangeNow;
      double scoreRange = e.scoreRangeNow;
      boolean show = distSq < Mth.square(nameRange) && ((EntityRendererInvoker)renderer).aeterna$shouldShowName(entity, distSq);
      boolean scoreShow = distSq < Mth.square(scoreRange);
      Component custom = entity.getCustomName();
      Object team = e.teamNow;
      int flags = nameFlags(entity);
      int tab = io.github.aeterna.gui.HudVersions.tab;
      int showBits = (show ? 1 : 0) | (scoreShow ? 2 : 0);
      long ec = nameEcKey(e.nameInputs, io.github.aeterna.gui.HudVersions.settings);
      if (poseNameRefreshDue(refreshingRecheck, custom != e.nameCustom || team != e.nameTeam, flags, e.nameFlags, e.dataVersion, e.nameData, tab, e.nameTab, showBits, e.nameShow, ec, e.nameEc)) {
         if (ec != e.nameEc && e.nameEc != Long.MIN_VALUE) {
            LiveStateStats.nameEcRefreshes++;
         }
         e.nameCustom = custom;
         e.nameTeam = team;
         e.nameFlags = flags;
         e.nameData = e.dataVersion;
         e.nameTab = tab;
         e.nameShow = showBits;
         e.nameEc = ec;
         e.nameBuiltAtSq = distSq;
         LiveStateStats.nameMisses++;
         return true;
      }
      state.distanceToCameraSq = distSq;
      if (show) {
         state.nameTagAttachment = entity.getAttachments().getNullable(net.minecraft.world.entity.EntityAttachment.NAME_TAG, 0, entity.getYRot(refreshingPartialTick));
      }
      LiveStateStats.nameHits++;
      return false;
   }

   // Pure decision, pinned by EntityEngineTest. showBits = name shown (1) | score in range (2), -1 = never built. ec = EngineerClient's
   // own name inputs (nameEcKey: per-entity claim version, HudVersions.settings).
   public static boolean poseNameRefreshDue(
      boolean recheck, boolean identityChanged, int flags, int prevFlags, int dataVersion, int builtDataVersion, int tab, int builtTab, int showBits, int builtShowBits,
      long ec, long builtEc
   ) {
      return recheck || identityChanged || flags != prevFlags || dataVersion != builtDataVersion || tab != builtTab || showBits != builtShowBits
         || ec != builtEc;
   }

   // Pure decision, pinned by EntityEngineTest: light probe block, synced data (fire), tick (renderers' tick-driven block light
   // overrides) and light engine mutations.
   public static boolean poseLightRefreshDue(
      boolean recheck, long probeKey, long prevProbeKey, int dataVersion, int builtData, int tick, int builtTick, int epoch, int builtEpoch
   ) {
      return recheck || probeKey != prevProbeKey || dataVersion != builtData || tick != builtTick || epoch != builtEpoch;
   }

   // getPackedLightCoords wrap: false = keep state.lightCoords. Key = vanilla's own probe inputs (LightProbeKey, derived from the
   // bytecode): the eye block lerped from xo/yo/zo at this partial tick (not the render position, which lerps from xOld), or for a
   // marker armor stand (ArmorStand.getLightProbePosition: the brightest block of its standing box at position(), no partial tick)
   // that position object itself, which Entity.setPosRaw replaces on every move (same object = same box; light changes = the
   // epoch). Entities / renderers whose probe or light levels the derivation does not cover are computed every frame.
   public static boolean lightDue(Entity entity, EntityRenderState state) {
      Entry e = refreshing;
      if (e == null || !Aeterna.entityAppearanceCache || shadowFull || !(entity instanceof LivingEntity)) {
         return lightComputed(e);
      }
      if (!e.lightKeyable) {
         // probe or renderer light levels outside the derivation (LightProbeKey.keyable, decided once per entry): every frame
         e.lightKey = Long.MIN_VALUE;
         e.lightProbe = null;
         LiveStateStats.lightMisses++;
         return lightComputed(e);
      }
      if (poseOnlyRefresh) {
         Object probe = LightProbeKey.probeObject(entity);
         long key = LightProbeKey.probeKey(entity, refreshingPartialTick);
         int epoch = lightEpoch;
         if (promoted(entity, STEP_LIGHT)
            || poseLightRefreshDue(refreshingRecheck, key, e.lightKey, e.dataVersion, e.lightData, entity.tickCount, e.lightTick, epoch, e.lightEpoch)
            || probe != e.lightProbe) {
            e.lightKey = key;
            e.lightProbe = probe;
            e.lightData = e.dataVersion;
            e.lightTick = entity.tickCount;
            e.lightEpoch = epoch;
            LiveStateStats.lightMisses++;
            return lightComputed(e);
         }
         LiveStateStats.lightHits++;
         return false;
      }
      if (entity instanceof ArmorStand) {
         return lightComputed(e); // the pre pose-only keys never covered the marker probe
      }
      long key = LightProbeKey.eyeBlock(entity, refreshingPartialTick);
      if (lightRefreshDue(refreshingRecheck, key, e.lightKey)) {
         e.lightKey = key;
         LiveStateStats.lightMisses++;
         return lightComputed(e);
      }
      LiveStateStats.lightHits++;
      return false;
   }

   // getTeam (scoreboard lookup) and the two name-distance attributes change only on a tick or a handled packet: read once per
   // (client tick, packets handled)
   static void readNameInputs(Entity entity, Entry e) {
      // P11: exact change signals (NameInputEpochs), not (tick, packets)
      long team = NameInputEpochs.team;
      long attrs = NameInputEpochs.ATTRIBUTES.get();
      boolean scoreboardTeam = NameInputEpochs.teamIsScoreboardOnly(entity.getClass());
      if (e.nameTeamEpoch == team && e.nameAttrEpoch == attrs) {
         if (!scoreboardTeam) {
            // audit 4: an overriding getTeam (TamableAnimal: the root owner's team, which follows the owner being loaded) reads more
            // than the scoreboard, so the team epoch cannot key it
            e.teamNow = entity.getTeam();
            NameInputEpochs.liveTeamReads++;
         }
         return;
      }
      e.nameTeamEpoch = team;
      e.nameAttrEpoch = attrs;
      e.teamNow = entity.getTeam();
      if (entity instanceof LivingEntity living) {
         e.nameRangeNow = living.getAttributeValue(Attributes.NAME_TAG_DISTANCE);
         e.scoreRangeNow = living.getAttributeValue(Attributes.BELOW_NAME_DISTANCE);
      } else {
         e.nameRangeNow = 64.0;
         e.scoreRangeNow = 10.0;
      }
   }

   // forensics (lightVerifyMismatch): the frame the live entry's light was last computed by vanilla's call
   private static boolean lightComputed(@Nullable Entry e) {
      if (e != null) {
         e.lightFrame = LiveStateStats.frames;
      }
      return true;
   }

   // Light verify causes (LiveStateStats.LIGHT_VERIFY, /aeterna status, prof "lightVerify"). Pure classification, pinned by
   // LightProbeKeyTest: computed = vanilla's call ran in this frame's in-place extract; mutatedBetweenFrames = the state's lightCoords
   // at this refresh's start differed from what the last refresh left (a cached frame serves that field: someone wrote it).
   public static final int LV_COMPUTED_DIFFERS = 0;
   public static final int LV_MUTATED_BETWEEN_FRAMES = 1;
   public static final int LV_PROBE_MOVED = 2;
   public static final int LV_UNPUBLISHED_CHANGE = 3;
   public static final int LV_INPUTS_CHANGED_BUT_CACHED = 4;
   public static final int LV_OLD_KEYS = 5;
   public static final String[] LV_NAMES = {"computedDiffers", "mutatedBetweenFrames", "probeMoved", "unpublishedChange", "inputsChangedButCached", "oldKeys"};

   public static int lightVerifyCause(
      boolean computed, boolean poseOnly, boolean mutatedBetweenFrames, boolean probeSame, boolean tickSame, boolean dataSame, boolean epochSame
   ) {
      if (computed) {
         return LV_COMPUTED_DIFFERS;
      }
      if (mutatedBetweenFrames) {
         return LV_MUTATED_BETWEEN_FRAMES;
      }
      if (!probeSame) {
         return LV_PROBE_MOVED;
      }
      if (!poseOnly) {
         return LV_OLD_KEYS;
      }
      return tickSame && dataSame && epochSame ? LV_UNPUBLISHED_CHANGE : LV_INPUTS_CHANGED_BUT_CACHED;
   }

   // Verifier found this frame's lightCoords different from a fresh vanilla extract: classify with everything the key saw and log
   // once per (type, cause). Verify-only (allocates).
   private static void lightVerifyMismatch(Entity entity, Entry e, EntityRenderState state, EntityRenderState fresh, float pt) {
      boolean computed = e.lightFrame == LiveStateStats.frames;
      long probeKey = LightProbeKey.probeKey(entity, pt);
      Object probe = LightProbeKey.probeObject(entity);
      int cause = lightVerifyCause(computed, poseOnlyRefresh, e.lightMutated, probeKey == e.lightKey && probe == e.lightProbe,
         entity.tickCount == e.lightTick, e.dataVersion == e.lightData, lightEpoch == e.lightEpoch);
      LiveStateStats.LIGHT_VERIFY[cause]++;
      String type = entity.getType().toShortString();
      if (StateVerifier.lightCauses.merge(type + " " + LV_NAMES[cause], 1, Integer::sum) == 1) {
         long renderKey = LightProbeKey.renderPositionBlock(entity, state.x, state.y, state.z);
         Aeterna.LOG.warn(
            "[EntityState][LightVerify] type={} cause={} cached={} fresh={} refreshEnd={} key={} probe={} renderKey={} keyable={} marker={} "
               + "xo={} xOld={} x={} yo={} yOld={} y={} pt={} tick={} lightTick={} data={} lightData={} epoch={} lightEpoch={} frame={} lightFrame={} onFire={} promoted={}",
            type, LV_NAMES[cause], Integer.toHexString(state.lightCoords), Integer.toHexString(fresh.lightCoords), Integer.toHexString(e.lightValue),
            BlockPos.of(e.lightKey).toShortString(), BlockPos.of(probeKey).toShortString(), BlockPos.of(renderKey).toShortString(), e.lightKeyable,
            probe != null, entity.xo, entity.xOld, entity.getX(), entity.yo, entity.yOld, entity.getY(), pt, entity.tickCount, e.lightTick,
            e.dataVersion, e.lightData, lightEpoch, e.lightEpoch, LiveStateStats.frames, e.lightFrame, entity.isOnFire(), promoted(entity, STEP_LIGHT));
      }
   }

   static int nameFlags(Entity entity) {
      return (entity.isDiscrete() ? 1 : 0) | (entity.isInvisible() ? 2 : 0) | (entity.isCustomNameVisible() ? 4 : 0);
   }

   // Pure decisions of the pre-pose-only (A/B off) keys, pinned by RetainedArchitectureTest.
   public static boolean nameRefreshDue(
      boolean recheck, boolean identityChanged, int flags, int prevFlags, double builtAtSq, double distSq, double nameRangeSq, double scoreRangeSq
   ) {
      return recheck || identityChanged || flags != prevFlags || crosses(builtAtSq, distSq, nameRangeSq) || crosses(builtAtSq, distSq, scoreRangeSq);
   }

   public static boolean lightRefreshDue(boolean recheck, long probeKey, long prevProbeKey) {
      return recheck || probeKey != prevProbeKey;
   }

   public static void invalidateAll() {
      epoch++;
   }

   public static int currentEpoch() {
      return epoch;
   }

   public static void invalidate(@Nullable Object entity) {
      if (entity instanceof CacheHolder holder) {
         holder.aeterna$setEntry(null);
      }
   }

   public static boolean sameValue(@Nullable Object a, @Nullable Object b) {
      return a instanceof ItemStack first && b instanceof ItemStack second ? ItemStack.matches(first, second) : Objects.equals(a, b);
   }

   public static @Nullable EntityRenderState reuse(Entity entity, float partialTick) {
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder)) {
         return null;
      }

      RenderStateCache.Entry entry = holder.aeterna$entry();
      if (entry == null) {
         return null;
      }
      if (entry.lastRefreshFrame == LiveStateStats.frames) {
         // extracted twice this frame (vanilla extracts a sleeping first-person local player for the world and again for the
         // camera): the second call gets vanilla's own fresh state, so the two lists never alias one object
         LiveStateStats.secondExtracts++;
         return null;
      }

      Level level = entity.level();
      EntityRenderState state = entry.state;
      if (entry.epoch != epoch
         || entry.shadows != frameShadows
         || entry.level != level
         || entity.getVehicle() != entry.vehicle
         || entity.isVehicle()
         || entity.isRemoved()) {
         holder.aeterna$setEntry(null);
         return null;
      }

      Minecraft mc = Minecraft.getInstance();
      if (entity instanceof ArmorStand && hologramPromotable(entity, state, mc) && HologramFastPath.isEligible(entity)) {
         // a name-only armor stand came to rest: this frame goes the vanilla way, remember() hands it to the hologram path
         LiveStateStats.hologramHandoffs++;
         holder.aeterna$setEntry(null);
         return null;
      }
      return refreshLive(entity, holder, entry, state, mc, mc.getEntityRenderDispatcher(), partialTick);
   }

   public static void remember(Entity entity, EntityRenderState state, float partialTick) {
      PolydiumProbe.onMiss(entity, state);
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder) || !isCachedType(entity)) {
         return;
      }
      Entry existing = holder.aeterna$entry();
      if (existing != null && existing.lastRefreshFrame == LiveStateStats.frames) {
         // the second extract of the same frame (see reuse): keep the entry the first one refreshed
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      Level level = entity.level();
      EntityRenderer<?, ?> renderer = ((FastRendererAccess)mc.getEntityRenderDispatcher()).aeterna$fastRendererAccess(entity);
      if (entity instanceof net.minecraft.world.entity.Interaction
         && hologramPromotable(entity, state, mc)
         && state.nameTag == null
         && state.shadowRadius <= 0.0F
         && state.outlineColor == 0) {
         EntityResident resident = holder.aeterna$resident();
         if (resident == null) {
            resident = new EntityResident(entity);
            holder.aeterna$setResident(resident);
         }
         resident.cachedRenderer = renderer;
         AABB box = ((EntityRendererInvoker)renderer).aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5);
         boolean affected = ((EntityRendererInvoker)renderer).aeterna$affectedByCulling(entity);
         resident.promoteToEmptyHologram(SectionPos.asLong(entity.blockPosition()), box, affected);
         return;
      }
      if (entity instanceof ArmorStand stand && HologramFastPath.isEligible(entity) && hologramPromotable(entity, state, mc)) {
         EntityResident resident = holder.aeterna$resident();
         if (resident == null) {
            resident = new EntityResident(entity);
            holder.aeterna$setResident(resident);
         }
         resident.cachedRenderer = renderer;
         resident.cachedGlowing = SpatialVisibilityCache.isGlowingFast(entity);
         resident.lastRawGlowing = entity.isCurrentlyGlowing();
         HologramFastPath.refreshHologramMetadata(resident, stand, renderer, partialTick);
         AABB box = ((EntityRendererInvoker)renderer).aeterna$getBoundingBoxForCulling(entity, partialTick).inflate(0.5);
         boolean affected = ((EntityRendererInvoker)renderer).aeterna$affectedByCulling(entity);
         resident.promoteToHologram(SectionPos.asLong(entity.blockPosition()), box, affected);
         return;
      }
      if (!Aeterna.reuseEntityStates || !liveStateType(entity, state) || !canCacheLive(entity, state, mc)) {
         holder.aeterna$setEntry(null);
         return;
      }
      rebuilt++;
      if (state instanceof SubmitHolder stateHolder) {
         stateHolder.aeterna$setStaticPose(false);
         stateHolder.aeterna$setSubmitStatic(false);
         stateHolder.aeterna$setLiveRefresh(true);
         stateHolder.aeterna$bumpPoseVersion();
      }
      RenderStateCache.Entry entry = new RenderStateCache.Entry(entity, state, renderer, epoch, frameShadows, level);
      if (state instanceof SubmitHolder stateHolder && entry.key != null) {
         // first frame: the key is filled (never replayable: nothing recorded from an equal state yet)
         int first = gateCompare(entry, state, stateHolder, false);
         entry.keyValid = first != -2 && first != StateKey.AGE_CHANGED;
      }
      entry.lastRefreshFrame = LiveStateStats.frames;
      holder.aeterna$setEntry(entry);
      stored++;
   }

   private static void applyNametagVisibility(Entity entity, EntityRenderState state, SubmitHolder stateHolder) {
      int vis = state.nameTag == null || state.outlineColor != 0
         ? io.github.aeterna.culling.NameTagVisibility.NAMETAG_VISIBLE
         : io.github.aeterna.culling.NameTagVisibility.nametagState(
            entity,
            state.nameTag,
            Aeterna.alwaysShowStarredThroughWalls && io.github.aeterna.culling.NameTagVisibility.isStarredEntity(entity, state.nameTag)
         );
      stateHolder.aeterna$setNametagVisible(vis != io.github.aeterna.culling.NameTagVisibility.NAMETAG_HIDDEN);
      boolean partial = vis == io.github.aeterna.culling.NameTagVisibility.NAMETAG_PARTIAL;
      stateHolder.aeterna$setNametagPartial(partial);
      state.isDiscrete = partial || stateHolder.aeterna$baseIsDiscrete();
   }

   private static void readNameRanges(Entity entity, RenderStateCache.Entry entry) {
      double name = 64.0;
      double score = 10.0;
      if (entity instanceof LivingEntity living) {
         name = living.getAttributeValue(Attributes.NAME_TAG_DISTANCE);
         score = living.getAttributeValue(Attributes.BELOW_NAME_DISTANCE);
      }

      entry.nameRangeSq = name * name;
      entry.scoreRangeSq = score * score;
   }

   private static boolean crosses(double fromSq, double toSq, double rangeSq) {
      return fromSq < rangeSq != toSq < rangeSq;
   }

   // Kinds whose state is refreshed in place: living entities, and (P03) Display entities: DisplayRenderer and its Item / Block / Text
   // subclasses rewrite every state field on every extract (renderState, interpolation, rotations, camera angles; text state +
   // cached info; item / block sub-state updated or cleared), pinned by DisplayStateReuseTest.
   static boolean liveStateType(Entity entity, EntityRenderState state) {
      return entity instanceof LivingEntity && state instanceof LivingEntityRenderState
         || Aeterna.reuseDisplayStates && entity instanceof Display && state instanceof net.minecraft.client.renderer.entity.state.DisplayEntityRenderState;
   }

   private static boolean isCachedType(Entity entity) {
      return (!(entity instanceof LocalPlayer) || (Aeterna.reuseEntityStates && frameFirstPerson))
         && (!(entity instanceof Bat || entity instanceof Squid) || Aeterna.reuseEntityStates)
         && !(entity instanceof EndCrystal)
         && !(entity instanceof EnderDragon);
   }

   // A living entity may keep one state object re-extracted in place: not a passenger of / vehicle for a living entity (their
   // poses depend on each other's extract order), no leash / passenger offset / fire (extra per-frame state), not the crosshair
   // pick or the camera entity (outline / first-person paths).
   private static boolean canCacheLive(Entity entity, EntityRenderState state, Minecraft mc) {
      if (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation) {
         return false;
      }
      boolean localFirstPerson = entity instanceof LocalPlayer && frameFirstPerson;
      return !(entity.getVehicle() instanceof LivingEntity)
         && !entity.isVehicle()
         && entity != mc.getEntityRenderDispatcher().crosshairPickEntity
         && (entity != mc.getCameraEntity() || localFirstPerson)
         && !entity.isRemoved();
   }

   // Hologram path entry (name-only armor stands, empty interaction entities): the hologram resident draws a cached name tag and
   // skips extraction, so it only takes entities that are at rest and not mid-animation (HologramFastPath re-checks every frame).
   private static boolean hologramPromotable(Entity entity, EntityRenderState state, Minecraft mc) {
      if (state.leashStates != null || state.passengerOffset != null || state.displayFireAnimation) {
         return false;
      }
      if (entity.getVehicle() != null || entity.isVehicle() || entity.isRemoved()
         || entity == mc.getEntityRenderDispatcher().crosshairPickEntity || entity == mc.getCameraEntity()) {
         return false;
      }
      if (entity.getX() != entity.xOld || entity.getY() != entity.yOld || entity.getZ() != entity.zOld
         || entity.getYRot() != entity.yRotO || entity.getXRot() != entity.xRotO) {
         return false;
      }
      if (entity instanceof ArmorStand stand) {
         return stand.yBodyRot == stand.yBodyRotO && stand.yHeadRot == stand.yHeadRotO
            && stand.hurtTime <= 0 && stand.deathTime <= 0 && entity.level().getGameTime() - stand.lastHit >= 5L;
      }
      return !(entity instanceof Display);
   }

   public static final class Entry {
      final EntityRenderState state;
      final EntityRenderer<?, ?> renderer;
      final int epoch;
      final boolean shadows;
      final Level level;
      final @Nullable Entity vehicle;
      // pre-pose-only A/B path only: next entity tick of its periodic appearance recheck
      int nextSlowCheck;
      double nameRangeSq;
      double scoreRangeSq;
      double nameBuiltAtSq;
      // Appearance-cache keys for live entries: the inputs the cached name tag / light were built from.
      @Nullable Component nameCustom;
      @Nullable Object nameTeam;
      int nameFlags;
      long lightKey = Long.MIN_VALUE;
      // Project J pose-only keys: synced-data version (SynchedEntityDataMixin) and what the cached name / light were built from
      int dataVersion;
      int nameData = -1;
      int nameTab = Integer.MIN_VALUE;
      int nameShow = -1;
      // EngineerClient's own name inputs (onEcTagInputsChanged: claim / unclaim) and what the cached name was built from: that
      // version in the high half, HudVersions.settings (every EC setting / module toggle) in the low half
      int nameInputs;
      long nameEc = Long.MIN_VALUE;
      int lightData = -1;
      // marker armor stands: the position object their light was probed at (lightDue)
      @Nullable Object lightProbe;
      int lightTick = Integer.MIN_VALUE;
      int lightEpoch = Integer.MIN_VALUE;
      // LightProbeKey.keyable(entity, renderer), decided once: false = light computed every frame
      final boolean lightKeyable;
      // forensics: frame of the last computed light (lightDue true) and state.lightCoords when the last refresh ended
      long lightFrame = -1L;
      int lightValue;
      boolean lightMutated;
      int canCacheTick = Integer.MIN_VALUE;
      // readNameInputs' epoch and values
      long nameTeamEpoch = Long.MIN_VALUE;
      long nameAttrEpoch = Long.MIN_VALUE;
      @Nullable Object teamNow;
      double nameRangeNow;
      double scoreRangeNow;
      int canCacheData = -1;
      boolean canCacheOk;
      // replay gate: last frame's state, slot per field (StateKey); null = this state class can't be keyed (never replayed)
      final long @Nullable [] key;
      boolean keyValid;
      // null = full key (SubmitProfile.of)
      final @Nullable SubmitProfile profile;
      // the key's class route (null with the key)
      final @Nullable ReplayRoute route;
      long lastRefreshFrame = -1L;

      Entry(Entity entity, EntityRenderState state, EntityRenderer<?, ?> renderer, int epoch, boolean shadows, Level level) {
         this.state = state;
         this.renderer = renderer;
         this.epoch = epoch;
         this.shadows = shadows;
         this.level = level;
         this.vehicle = entity.getVehicle();
         this.lightKeyable = LightProbeKey.keyable(entity, renderer);
         this.lightValue = state.lightCoords;
         int slots = StateKey.slots(state.getClass());
         this.key = slots < 0 ? null : new long[slots];
         this.profile = this.key == null ? null : SubmitProfile.of(renderer);
         this.route = this.key == null ? null : StateKey.routeOf(state.getClass());
         this.nextSlowCheck = entity.tickCount + Aeterna.entityStateRecheckTicks;
         this.nameBuiltAtSq = state.distanceToCameraSq;
         this.nameCustom = entity.getCustomName();
         this.nameTeam = entity.getTeam();
         this.nameFlags = RenderStateCache.nameFlags(entity);
         RenderStateCache.readNameRanges(entity, this);
      }
   }
}
