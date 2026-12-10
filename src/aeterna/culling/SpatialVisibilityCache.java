package io.github.aeterna.culling;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.CacheHolder;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FastRendererAccess;
import io.github.aeterna.ModCompat;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gpu.ResidentEntry;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import io.github.aeterna.hologram.HologramFastPath;
import io.github.aeterna.mixin.EntityAccessor;
import io.github.aeterna.mixin.EntityRendererInvoker;
import io.github.aeterna.residency.EntityResident;
import io.github.aeterna.residency.EntityResident.Mode;
import io.github.aeterna.residency.SkullBlockResident;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Interaction;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

// 16^3 cell visibility/culling cache + per-frame overlay queue (live nametags, cached shadows of retained entities / invisible hologram stands).
public final class SpatialVisibilityCache {
   public static final int DECISION_FALLBACK = -1;
   public static final int DECISION_SKIP_VANILLA = 0;
   public static final int DECISION_SHOW_VANILLA = 1;

   private static final List<EntityResident> VISIBLE_DYNAMIC_PARTS = new ArrayList<>(128);


   private static int frameId = 1;
   private static long frameHideKey = -2L;
   // A/B (Entity Culling): EC hide answers kept per tick + packet + setting epoch (off = per frame); entities vanilla draws
   // nothing for skip the hide rules (off = rules first)
   public static boolean ecHidePerTick = true;
   public static boolean cullBeforeHide = true;
   private static double camX;
   private static double camY;
   private static double camZ;
   private static float partialTick = 1.0F;
   private static boolean frameShadows;
   private static boolean spectatorOutlines;
   private static @Nullable Entity frameCameraEntity;
   private static @Nullable Entity framePlayer;
   private static @Nullable EntityRenderDispatcher frameDispatcher;
   private static @Nullable Minecraft frameMc;
   private static @Nullable ClientLevel frameLevel;
   private static long frameTick;
   private static int worldGeometryEpoch = 1;
   private static double prevCamX = Double.NaN;
   private static double prevCamY = Double.NaN;
   private static double prevCamZ = Double.NaN;
   private static long levelLoadTick = Long.MIN_VALUE;
   private static boolean cameraJumpedThisFrame = true;
   private static boolean frameDisableGlowing;
   private static boolean frameHideEntityFire;
   private static boolean frameEntityHitboxes;
   private static int lastVisualConfigHash;

   public static long cellsCulled;
   public static long entitiesSkipped;
   public static long hologramsSkipped;
   // other mods' shouldRender asked for a hologram stand (session), and how many of those asks a handled packet caused mid-tick
   public static long hologramShouldRenderCalls;
   public static long hologramPacketRechecks;

   private SpatialVisibilityCache() {
   }

   public static int currentFrameId() {
      return frameId;
   }

   public static double camX() {
      return camX;
   }

   public static double camY() {
      return camY;
   }

   public static double camZ() {
      return camZ;
   }

   public static float partialTick() {
      return partialTick;
   }

   public static void resetStats() {
      cellsCulled = 0L;
      entitiesSkipped = 0L;
      hologramsSkipped = 0L;
   }


   private static int frameWallRayBudget = io.github.aeterna.Tunables.wallRayEntityBudget;

   private static boolean tryConsumeWallRayBudget() {
      if (frameWallRayBudget > 0) {
         frameWallRayBudget--;
         return true;
      }
      return false;
   }

   public static long frameTickKey() {
      return frameTick;
   }

   // Sodium's graph is still meshing right after a world load: its "hidden" is not trusted yet.
   public static boolean inLoadGrace() {
      return levelLoadTick == Long.MIN_VALUE || frameTick - levelLoadTick < io.github.aeterna.Tunables.loadGraceTicks;
   }

   public static boolean canSkipClientArmorStandTick(
      boolean invisibleOrMarker,
      boolean noGravity,
      int tickCount,
      boolean vehicleOrPassenger,
      boolean interpolating,
      double velSq,
      boolean posRotUnchanged,
      boolean noCombatOrEffects
   ) {
      return invisibleOrMarker
         && noGravity
         && tickCount > 2
         && !vehicleOrPassenger
         && !interpolating
         && velSq == 0.0
         && posRotUnchanged
         && noCombatOrEffects;
   }

   private static final it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap<net.minecraft.core.Holder<net.minecraft.world.level.biome.Biome>> BIOME_AMBIENT_CACHE =
      new it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap<>();
   private static net.minecraft.core.@Nullable Holder<net.minecraft.world.level.biome.Biome> lastSafeBiome;

   public static boolean hasBiomeAmbientParticles(net.minecraft.core.@Nullable Holder<net.minecraft.world.level.biome.Biome> holder) {
      if (holder == null || holder == lastSafeBiome || !holder.isBound()) {
         return false;
      }
      if (BIOME_AMBIENT_CACHE.containsKey(holder)) {
         boolean has = BIOME_AMBIENT_CACHE.getBoolean(holder);
         if (!has) {
            lastSafeBiome = holder;
         }
         return has;
      }
      boolean has = holder.value().getAttributes().keySet().contains(net.minecraft.world.attribute.EnvironmentAttributes.AMBIENT_PARTICLES);
      BIOME_AMBIENT_CACHE.put(holder, has);
      if (!has) {
         lastSafeBiome = holder;
      }
      return has;
   }

   public static void reset() {
      BIOME_AMBIENT_CACHE.clear();
      lastSafeBiome = null;
      VISIBLE_DYNAMIC_PARTS.clear();
      frameLevel = null;
      frameCameraEntity = null;
      framePlayer = null;
      frameDispatcher = null;
      frameMc = null;
      prevCamX = Double.NaN;
      prevCamY = Double.NaN;
      prevCamZ = Double.NaN;
      levelLoadTick = Long.MIN_VALUE;
      cameraJumpedThisFrame = true;
      frameWallRayBudget = io.github.aeterna.Tunables.wallRayEntityBudget;
      worldGeometryEpoch++;
      FRAME_SURVIVORS.clear();
      EntityCullPredicate.reset();
      VisWave.onWorldReset();
   }

   public static void noteBlockGeometryChange() {
      worldGeometryEpoch++;
   }

   public static void beginExtract(ClientLevel level, Camera camera, Frustum frustum) {
      Minecraft mc = Minecraft.getInstance();
      // level game time is rewound by server time packets: per-tick keys use the client's own tick count
      long tickKey = io.github.aeterna.ClientTickClock.now();
      // Must be first: clearing caches resets what the rest sets this frame.
      com.engineerclient.culling.EntityVisibilityBridge.beginFrame(level, mc.player, mc.getCameraEntity(), tickKey, mc.gui.screen() != null);
      frameDisableGlowing = com.engineerclient.culling.EntityVisibilityBridge.isDisableGlowing();
      frameHideEntityFire = com.engineerclient.culling.EntityVisibilityBridge.isHideEntityFire();
      int visualHash = com.engineerclient.culling.EntityVisibilityBridge.visualConfigHash();
      if (lastVisualConfigHash != 0 && visualHash != lastVisualConfigHash) {
         Aeterna.clearAllCaches();
      }
      lastVisualConfigHash = visualHash;
      GpuRegionBatchManager.syncLevel(level);
      RigidGpuBatchManager.syncLevel(level);
      io.github.aeterna.gpu.HologramGpuBatchManager.syncLevel(level);
      io.github.aeterna.gpu.ItemGpuBatchManager.syncLevel(level);
      Vec3 pos = camera.position();
      camX = pos.x;
      camY = pos.y;
      camZ = pos.z;
      double jump = io.github.aeterna.Tunables.cameraJump;
      cameraJumpedThisFrame = !(Math.abs(camX - prevCamX) < jump
         && Math.abs(camY - prevCamY) < jump
         && Math.abs(camZ - prevCamZ) < jump);
      prevCamX = camX;
      prevCamY = camY;
      prevCamZ = camZ;
      frameMc = mc;
      partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
      frameShadows = mc.options.entityShadows().get();
      frameEntityHitboxes = mc.debugEntries != null
         && mc.debugEntries.isCurrentlyEnabled(net.minecraft.client.gui.components.debug.DebugScreenEntries.ENTITY_HITBOXES);
      frameCameraEntity = mc.getCameraEntity();
      framePlayer = mc.player;
      frameDispatcher = mc.getEntityRenderDispatcher();
      frameLevel = level;
      frameTick = tickKey;
      if (levelLoadTick == Long.MIN_VALUE) {
         levelLoadTick = frameTick;
      }
      frameWallRayBudget = io.github.aeterna.Tunables.wallRayEntityBudget;
      spectatorOutlines = mc.player != null && mc.player.isSpectator() && mc.options.keySpectatorOutlines.isDown();
      frameId++;
      frameHideKey = hideKey(ecHidePerTick, tickKey, io.github.aeterna.gui.HudVersions.packets + io.github.aeterna.gui.HudVersions.settings, frameId);
      VISIBLE_DYNAMIC_PARTS.clear();
      ModCompat.beginVisibilityFrame();
      EntityCullPredicate.beginFrame(mc, level, frameId);
      VisWave.inc(VisWave.FRAMES);
      GpuRegionBatchManager.beginFrame(camX, camY, camZ);
      RigidGpuBatchManager.beginFrame(camX, camY, camZ, partialTick);
      io.github.aeterna.gpu.HologramGpuBatchManager.beginFrame();
      io.github.aeterna.gpu.ItemGpuBatchManager.beginFrame();
      com.engineerclient.culling.DungeonCullEngine.updateFromCamera(level, camera);

      if (!Aeterna.enabled || !Aeterna.spatialCulling) {
         return;
      }

      // per frame: Sodium's graph (a door opening) and the frustum (zoom, FOV) change while the camera holds still
      FrustumAccessor frustumAccess = (FrustumAccessor)frustum;
      List<RegionCell> activeCells = GpuRegionBatchManager.activeCells();
      for (int ci = 0, cn = activeCells.size(); ci < cn; ci++) {
         RegionCell cell = activeCells.get(ci);
         if (cell.residents().isEmpty()) {
            continue;
         }
         cell.ensureBounds();
         if (Double.isInfinite(cell.minX)) {
            continue;
         }
         VisWave.inc(VisWave.CELLS_TESTED);
         // a frustum miss of the union of the residents' frustum boxes is every resident's miss; the room cull and Sodium are
         // decided per resident, so a named resident never goes with its cell
         if (!frustumAccess.aeterna$testAab(cell.minX, cell.minY, cell.minZ, cell.maxX, cell.maxY, cell.maxZ) && cellFrustumCullable(cell)) {
            cell.frustumVisible = false;
            cell.sodiumVisible = false;
            cell.visibleFrame = -1;
            cellsCulled++;
            VisWave.inc(VisWave.CELLS_FRUSTUM_CULLED);
            continue;
         }
         cell.frustumVisible = true;
         cell.sodiumVisible = EntityCullPredicate.sodiumBoxVisible(cell.minX, cell.minY, cell.minZ, cell.maxX, cell.maxY, cell.maxZ);
         cell.visibleFrame = frameId;
         GpuRegionBatchManager.markCellVisible(cell);
      }
   }

   private static boolean isCellVisible(RegionCell cell) {
      return cell.visibleFrame == frameId;
   }

   // Resident bounds are a still entity's captured vanilla frustum box; exempt: not affected by culling, leashed.
   private static boolean cellFrustumCullable(RegionCell cell) {
      List<ResidentEntry> residents = cell.residents();
      for (int i = 0, n = residents.size(); i < n; i++) {
         if (residents.get(i) instanceof EntityResident er
            && (!er.affectedByCulling || er.entity instanceof net.minecraft.world.entity.Leashable l && l.getLeashHolder() != null)) {
            return false;
         }
      }
      return true;
   }

   private static final int RES_DRAWN = 0;
   private static final int RES_CULLED = 1;
   // culled for occlusion (Sodium graph, unbuilt section, opt-in rays): the only cull a keep-name-tag mode overrides
   private static final int RES_OCCLUDED = 2;

   // An engine-drawn resident (vanilla never sees it): the shared predicate, plus the opt-in rays.
   private static int exactResidentCull(EntityResident resident, Entity entity, Frustum frustum, boolean raysAllowed) {
      RegionCell cell = resident.cell;
      if (cell != null && Aeterna.spatialCulling && !isCellVisible(cell)) {
         VisWave.inc(VisWave.SKIP_CELL);
         return RES_CULLED;
      }
      int r = EntityCullPredicate.evaluateResident(entity, frustum, camX, camY, camZ);
      VisWave.countResult(r);
      if (EntityCullPredicate.isHidden(r)) {
         if (VisWave.shadow) {
            EntityCullPredicate.shadowVerifyHidden(entity, frustum, camX, camY, camZ, r, "resident");
         }
         return EntityCullPredicate.isOcclusionHidden(r) ? RES_OCCLUDED : RES_CULLED;
      }
      if (raysAllowed && !resident.cachedGlowing && entity instanceof CacheHolder ch && wallRayEligible(entity) && wallRaysHide(entity, ch)) {
         VisWave.inc(VisWave.SKIP_RAYS);
         return RES_OCCLUDED;
      }
      return RES_DRAWN;
   }

   public static void invalidateSection(int secX, int secY, int secZ) {
      long key = SectionPos.asLong(secX, secY, secZ);
      RegionCell cell = GpuRegionBatchManager.cells().get(key);
      if (cell == null) {
         return;
      }
      List<ResidentEntry> residents = cell.residents();
      for (int i = 0, n = residents.size(); i < n; i++) {
         ResidentEntry entry = residents.get(i);
         if (entry instanceof EntityResident er) {
            er.dirtyName = true;
            er.needsLightRecheck = true;
            er.nextNameOrLightCheckTick = 0L;
         } else if (entry instanceof SkullBlockResident sr) {
            sr.nextLightCheckTick = 0L;
         }
      }
   }

   // Survivors of the per-frame fast visibility pass (reused, render thread only; cleared on world reset).
   private static final java.util.ArrayList<Entity> FRAME_SURVIVORS = new java.util.ArrayList<>(512);
   public static long filterFrames;
   public static long filterInput;
   public static long filterSurvivors;

   // One pass per frame over LevelExtractor's entity list (ModifyExpressionValue on entitiesForRendering): entities our
   // decisions skip are removed up front, so vanilla / OBE / Sodium visibility runs only on the survivors and nothing is
   // hooked per entity (the old per-entity WrapOperation boxed 3 doubles + float + long into an Object[] per fallback).
   // EC hide decided by this frame's prefilter (tryFastVisibility) for this entity: shouldRender's EC hide hook skips its
   // re-check (it only runs as the fallback when the prefilter did not decide: engine off, verifier, cache bypass).
   public static long ecHideRechecksSkipped;
   public static long ecHideFallbacks;

   public static boolean ecHideDecidedThisFrame(Entity entity) {
      return Aeterna.enabled && !StateVerifier.active && entity instanceof CacheHolder holder && hideCached(holder)
         && !bypassesHideCache(entity);
   }

   private static boolean hideCached(CacheHolder holder) {
      return holder.aeterna$ecHideTick() == frameHideKey && holder.aeterna$ecHideConfigHash() == lastVisualConfigHash;
   }

   // Every EC hide rule reads tick-, packet- or setting-driven state (EntityVisibilityTest pins the list), so its answer holds
   // until the next tick, handled packet or setting change. Per frame (negative, never a tick key): the old A/B path.
   public static long hideKey(boolean perTick, long tick, int epoch, int frame) {
      return perTick ? tick << 32 | (epoch & 0xFFFFFFFFL) : -(long)frame - 1L;
   }

   // the rules that read frame-time state (camera distance and leap timer of Hide Players, Early Pickup's send time) run every frame
   public static boolean bypassesHideCache(Entity entity) {
      return entity instanceof Player && com.engineerclient.culling.EntityVisibilityBridge.isHidePlayersActive()
         || entity instanceof net.minecraft.world.entity.item.ItemEntity && com.engineerclient.secretping.EarlyPickup.hasTaken();
   }

   private static boolean ecHidden(Entity entity, CacheHolder holder, boolean cached, boolean bypass) {
      if (cached) {
         return holder.aeterna$ecHidden();
      }
      VisWave.inc(VisWave.EC_HIDE_EVALS);
      boolean hidden = com.engineerclient.culling.EntityVisibilityBridge.shouldHideByEngineerClient(entity);
      if (!bypass) {
         holder.aeterna$setEcHide(frameHideKey, lastVisualConfigHash, hidden);
      }
      return hidden;
   }

   // Entity.isInvisibleTo reads the player's game mode, both teams and the invisible flag: packet-driven, so the answer holds
   // for the hide epoch (per-frame keys in the A/B mode). The player itself only changes with a packet.
   static boolean invisibleToPlayer(Entity entity, CacheHolder holder, Player player) {
      long key = frameHideKey;
      if (holder.aeterna$invisibleToKey() == key) {
         return holder.aeterna$invisibleTo();
      }
      boolean invisible = entity.isInvisibleTo(player);
      holder.aeterna$setInvisibleTo(key, invisible);
      return invisible;
   }

   private static int skipEcHidden(CacheHolder holder) {
      VisWave.inc(VisWave.SKIP_EC_HIDE);
      markResidentCulled(holder);
      return DECISION_SKIP_VANILLA;
   }

   // An entity skipped before its resident handler (Engineer hide, room cull) must not be drawn by its retained GPU cell.
   private static void markResidentCulled(CacheHolder holder) {
      EntityResident resident = holder.aeterna$resident();
      if (resident != null) {
         resident.setCulledForFrame(frameId, true);
         RegionCell cell = resident.cell;
         if (cell != null) {
            cell.anyCulledFrame = frameId;
         }
      }
   }

   // Engine off and no room cull: vanilla's own list, no pass at all.
   public static boolean prefilterActive() {
      return Aeterna.enabled || com.engineerclient.culling.EntityCulling.dungeonCullActive;
   }

   public static Iterable<Entity> filterEntities(Iterable<Entity> all, Frustum frustum, double cx, double cy, double cz) {
      java.util.ArrayList<Entity> out = FRAME_SURVIVORS;
      out.clear();
      int in = 0;
      for (Entity entity : all) {
         in++;
         VisWave.inc(VisWave.ENTITIES);
         if (com.engineerclient.culling.EntityCulling.cullsEntity(entity)) {
            VisWave.inc(VisWave.SKIP_ROOM);
            if (entity instanceof CacheHolder holder) {
               markResidentCulled(holder);
            }
            continue;
         }
         if (tryFastVisibility(entity, frustum, cx, cy, cz) == DECISION_SKIP_VANILLA) {
            continue;
         }
         out.add(entity);
      }
      filterFrames++;
      filterInput += in;
      filterSurvivors += out.size();
      return out;
   }

   // Runs right before LevelExtractor.isEntityVisible. SKIP_VANILLA: cell-culled or owned by GPU/Hologram residency this frame; FALLBACK: run vanilla.
   public static int tryFastVisibility(Entity entity, Frustum frustum, double cx, double cy, double cz) {
      if (!Aeterna.enabled || StateVerifier.active || !(entity instanceof CacheHolder holder)) {
         return DECISION_FALLBACK;
      }
      boolean bypass = bypassesHideCache(entity);
      boolean cached = !bypass && hideCached(holder);
      // rules not run yet this epoch: first skip what vanilla draws nothing for (each skip below is final whatever they say)
      boolean deferHide = !cached && cullBeforeHide && Aeterna.spatialCulling;
      if (!deferHide && ecHidden(entity, holder, cached, bypass)) {
         return skipEcHidden(holder);
      }

      if (Aeterna.spatialCulling
         && !frameEntityHitboxes
         && entity instanceof ArmorStand stand) {
         byte flags = holder.aeterna$sharedFlags();
         // ArmorStandRenderer.shouldShowName = isCustomNameVisible() alone (no custom name draws "Armor Stand"); an invisible
         // stand is drawn translucent to players who can see invisibles (spectators, teammates)
         if ((flags & 32) != 0
            && !holder.aeterna$customNameVisible()
            && !isGlowingFlagFast(flags)
            && !isDisplayFireFast(stand)
            && !stand.isVehicle()
            && !stand.isPassenger()
            && HologramFastPath.hasEmptyEquipment(stand)
            && (framePlayer == null || invisibleToPlayer(stand, holder, (Player)framePlayer))) {
            entitiesSkipped++;
            VisWave.inc(VisWave.SKIP_INVISIBLE_STAND);
            markResidentCulled(holder);
            return DECISION_SKIP_VANILLA;
         }
      }

      if (deferHide) {
         int view = EntityCullPredicate.viewTest(entity, frustum, camX, camY, camZ);
         if (EntityCullPredicate.isHidden(view)) {
            VisWave.countResult(view);
            VisWave.inc(VisWave.HIDE_DEFERRED);
            entitiesSkipped++;
            markResidentCulled(holder);
            return DECISION_SKIP_VANILLA;
         }
         if (ecHidden(entity, holder, false, bypass)) {
            return skipEcHidden(holder);
         }
      }

      Minecraft mc = frameMc != null ? frameMc : Minecraft.getInstance();
      EntityResident resident = holder.aeterna$resident();
      if (resident == null) {
         if (Aeterna.hologramFastPath
            && entity instanceof ArmorStand
            && (holder.aeterna$sharedFlags() & 32) != 0
            && holder.aeterna$customNameVisible()
            && HologramFastPath.isEligible(entity, true)) {
            resident = new EntityResident(entity);
            holder.aeterna$setResident(resident);
            promoteHologram(resident, (ArmorStand)entity, mc);
         } else {
            return checkDynamicEarlyCull(entity, holder, frustum);
         }
      }

      Mode mode = resident.mode;
      if (mode == Mode.HOLOGRAM_ONLY) {
         if (!stillHologram(resident, entity, mc)) {
            resident.invalidateAll();
            return DECISION_FALLBACK;
         }
         return handleRetainedOrHologramVisibility(resident, entity, mc, frustum, cx, cy, cz, true);
      }

      if (mode == Mode.RIGID_INSTANCE_GPU) {
         String rigidFail = stillRigidReason(resident, entity, mc);
         if (rigidFail != null) {
            io.github.aeterna.Diagnostics.noteInvalidation(rigidFail);
            resident.invalidateGeometry();
            return DECISION_FALLBACK;
         }
         long curSec = SectionPos.asLong(entity.blockPosition());
         long now = frameTick;
         if (curSec != resident.sectionKey || now >= resident.nextNameOrLightCheckTick) {
            resident.sectionKey = curSec;
            resident.needsLightRecheck = true;
            resident.nextNameOrLightCheckTick = now + io.github.aeterna.Tunables.rigidLightRecheck;
         }
         if (needsLightInvalidate(resident, entity, mc)) {
            io.github.aeterna.Diagnostics.noteInvalidation("lightChanged");
            resident.invalidateGeometry();
            return DECISION_FALLBACK;
         }
         return handleRigidVisibility(resident, entity, mc, frustum, cx, cy, cz);
      }

      if (mode == Mode.RETAINED_GPU) {
         RegionCell cell = resident.cell;
         if (!stillRetained(resident, entity, mc)) {
            io.github.aeterna.Diagnostics.noteInvalidation("notStillRetained");
            resident.invalidateGeometry();
            return DECISION_FALLBACK;
         }
         if (needsLightInvalidate(resident, entity, mc)) {
            io.github.aeterna.Diagnostics.noteInvalidation("lightChanged");
            resident.invalidateGeometry();
            return DECISION_FALLBACK;
         }
         if (cell == null || !cell.holds(resident)) {
            return DECISION_FALLBACK;
         }
         return handleRetainedOrHologramVisibility(resident, entity, mc, frustum, cx, cy, cz, false);
      }

      if (Aeterna.hologramFastPath
         && (!resident.hologramDenied
            || HologramFastPath.mayRecheckDenied(HologramFastPath.denyRecheck, frameTick, resident.hologramDeniedTick, io.github.aeterna.Tunables.hologramRecheckTicks))
         && entity instanceof ArmorStand
         && mode == Mode.DYNAMIC
         && (holder.aeterna$sharedFlags() & 32) != 0
         && holder.aeterna$customNameVisible()) {
         boolean wasDenied = resident.hologramDenied;
         if (wasDenied) {
            HologramFastPath.denyRechecks++;
         }
         int deny = HologramFastPath.denyReason(entity, true);
         if (deny < 0) {
            if (wasDenied) {
               HologramFastPath.denyRecovered++;
               resident.hologramDenied = false;
            }
            promoteHologram(resident, (ArmorStand)entity, mc);
            return handleRetainedOrHologramVisibility(resident, entity, mc, frustum, cx, cy, cz, true);
         }
         HologramFastPath.DENIES[deny]++;
         resident.hologramDenied = true;
         resident.hologramDeniedTick = frameTick;
      }

      return checkDynamicEarlyCull(entity, holder, frustum);
   }

   private static int checkDynamicEarlyCull(Entity entity, CacheHolder holder, Frustum frustum) {
      if (!Aeterna.spatialCulling) {
         return DECISION_FALLBACK;
      }
      return exactDynamicCull(entity, holder, frustum);
   }

   // Skip only what vanilla + Sodium would not draw this frame; the opt-in wall rays may also skip an untagged, unglowing body
   // every ray proves hidden this frame.
   private static int exactDynamicCull(Entity entity, CacheHolder holder, Frustum frustum) {
      int r = EntityCullPredicate.evaluate(entity, frustum, camX, camY, camZ);
      VisWave.countResult(r);
      if (EntityCullPredicate.isHidden(r)) {
         if (VisWave.shadow) {
            EntityCullPredicate.shadowVerifyHidden(entity, frustum, camX, camY, camZ, r, "dynamic");
         }
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }
      if (r == EntityCullPredicate.VISIBLE && wallRayEligible(entity) && wallRaysHide(entity, holder)) {
         VisWave.inc(VisWave.SKIP_RAYS);
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }
      if (r == EntityCullPredicate.VISIBLE && stampable(entity, holder)) {
         holder.aeterna$setVisibleStamp(frameId);
      }
      return DECISION_FALLBACK;
   }

   // VISIBLE is vanilla's own isEntityVisible answer: exact predicate, and every EC hook on shouldRender already decided
   // (hide cached this epoch; P3 Sim bots are re-checked by OwnArrowsHideMixin every frame)
   private static boolean stampable(Entity entity, CacheHolder holder) {
      return EntityCullPredicate.lastVisibleExact() && !(entity instanceof net.minecraft.world.entity.decoration.Mannequin)
         && !bypassesHideCache(entity) && hideCached(holder) && VisibleStampGate.allowed();
   }

   // LevelExtractor.extractVisibleEntities' isEntityVisible: true for an entity the prefilter found visible this frame
   public static boolean visibleStamped(Entity entity) {
      return Aeterna.enabled && !StateVerifier.active && entity instanceof CacheHolder holder && holder.aeterna$visibleStamp() == frameId;
   }

   // Opt-in rays never touch: glowing bodies, entities whose name tag vanilla would draw, real players, player's vehicle.
   private static boolean wallRayEligible(Entity entity) {
      if (!Aeterna.wallRayCulling || frameLevel == null) {
         return false;
      }
      if (EntityCullPredicate.appearsGlowing(entity) || entity.shouldShowName()) {
         return false;
      }
      if (entity instanceof Player && entity.getUUID().version() != 2) {
         return false;
      }
      if (framePlayer != null && entity.hasIndirectPassenger(framePlayer)) {
         return false;
      }
      EntityRenderer<?, ?> renderer = EntityCullPredicate.rendererOf(entity);
      if (renderer == null) {
         return false;
      }
      double dx = entity.getX() - camX;
      double dy = entity.getY() - camY;
      double dz = entity.getZ() - camZ;
      return !((EntityRendererInvoker)renderer).aeterna$shouldShowName(entity, dx * dx + dy * dy + dz * dz);
   }

   // true = every ray to the drawn body is blocked this frame. A hidden answer is never reused, a visible one lives for its
   // tick, a spent budget means visible.
   private static boolean wallRaysHide(Entity entity, CacheHolder holder) {
      if (!cameraJumpedThisFrame && holder.aeterna$losFastSameTick(frameTick, worldGeometryEpoch) && holder.aeterna$losVisible()) {
         VisWave.inc(VisWave.RAY_VISIBLE_REUSE);
         return false;
      }
      if (!tryConsumeWallRayBudget()) {
         VisWave.inc(VisWave.RAY_BUDGET_VISIBLE);
         return false;
      }
      VisWave.inc(VisWave.RAY_ENTITIES);
      float pt = EntityCullPredicate.entityPartialTick(entity);
      boolean visible = NameTagVisibility.hasConservativeBodyLineOfSight(frameLevel, entity, pt);
      if (visible) {
         holder.aeterna$setLos(frameTick, worldGeometryEpoch, true, entity.getX(), entity.getY(), entity.getZ(), camX, camY, camZ);
      }
      return !visible;
   }

   private static boolean needsLightInvalidate(EntityResident resident, Entity entity, Minecraft mc) {
      if (!resident.needsLightRecheck || com.engineerclient.render.Visibility.INSTANCE.fullbright()) {
         return false;
      }
      resident.needsLightRecheck = false;
      EntityRenderer<?, ?> renderer = fastRenderer(resident, entity, mc.getEntityRenderDispatcher());
      if (renderer == null) {
         return false;
      }
      @SuppressWarnings("unchecked")
      int light = ((EntityRenderer<Entity, ?>)renderer).getPackedLightCoords(entity, partialTick);
      return light != resident.cachedLightCoords;
   }

   private static int handleRetainedOrHologramVisibility(
      EntityResident resident,
      Entity entity,
      Minecraft mc,
      Frustum frustum,
      double cx,
      double cy,
      double cz,
      boolean hologram
   ) {
      RegionCell cell = resident.cell;
      int code = exactResidentCull(resident, entity, frustum, !hologram);
      boolean bodyCulled = code != RES_DRAWN;
      boolean keepAllowed = code == RES_OCCLUDED;
      resident.setCulledForFrame(frameId, bodyCulled);
      if (bodyCulled && cell != null) {
         cell.anyCulledFrame = frameId;
      }

      net.minecraft.network.chat.Component starName = entity.getCustomName() != null ? entity.getCustomName() : resident.cachedNameTag;
      boolean starredNametag = Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, starName);
      boolean keepNametagThroughWalls = (Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_ALWAYS && (resident.hasNameTag || hologram))
         || starredNametag;
      if (bodyCulled && !(keepAllowed && keepNametagThroughWalls)) {
         entitiesSkipped++;
         if (hologram) {
            hologramsSkipped++;
         }
         return DECISION_SKIP_VANILLA;
      }
      VisWave.inc(bodyCulled ? VisWave.TAG_KEPT_OCCLUDED : VisWave.RESIDENT_DRAWN);

      boolean showNametag = resident.hasNameTag;
      boolean emitDynamic = showNametag || (!hologram && !bodyCulled && resident.hasShadow && frameShadows);
      if (emitDynamic) {
         long now = frameTick;
         if (hologram) {
            boolean nameWasDirty = resident.nameStale();
            EntityRenderer<?, ?> renderer = fastRenderer(resident, entity, frameDispatcher);
            if (nameWasDirty && renderer != null) {
               HologramFastPath.refreshHologramMetadata(resident, (ArmorStand)entity, renderer, partialTick);
            }
            // Keep other mods' EntityRenderer.shouldRender hooks (hide 0HP tags, dying stands, mob dialogue, damage numbers) on HOLOGRAM_ONLY stands.
            // A "true" is reused until the next tick or the next handled packet: those hooks read entity state that packets set
            // (health, death, name), so a tag one hides goes in the frame its packet is handled, not up to a tick later.
            int packets = io.github.aeterna.gui.HudVersions.packets;
            boolean packetRecheck = resident.cachedShouldRender && !nameWasDirty && now == resident.lastShouldRenderTick && packets != resident.lastShouldRenderPackets;
            if (renderer != null && (nameWasDirty || now != resident.lastShouldRenderTick || !resident.cachedShouldRender || packetRecheck)) {
               hologramShouldRenderCalls++;
               if (packetRecheck) {
                  hologramPacketRechecks++;
               }
               @SuppressWarnings("unchecked")
               boolean allow = ((EntityRenderer<Entity, ?>)renderer).shouldRender(entity, frustum, cx, cy, cz, partialTick);
               if (allow) {
                  resident.cachedShouldRender = true;
                  resident.lastShouldRenderTick = now;
                  resident.lastShouldRenderPackets = packets;
               } else {
                  AABB bb = entity.getBoundingBox();
                  if (((FrustumAccessor)frustum).aeterna$testAab(bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ)) {
                     resident.cachedShouldRender = false;
                     resident.lastShouldRenderTick = now;
                  }
                  entitiesSkipped++;
                  hologramsSkipped++;
                  return DECISION_SKIP_VANILLA;
               }
            }
            if (!resident.cachedShouldRender) {
               entitiesSkipped++;
               hologramsSkipped++;
               return DECISION_SKIP_VANILLA;
            }
         } else if (entity instanceof ArmorStand ? resident.nameStale() : resident.dirtyName) {
            if (entity instanceof ArmorStand) {
               EntityRenderer<?, ?> renderer = frameDispatcher != null ? fastRenderer(resident, entity, frameDispatcher) : null;
               if (renderer != null) {
                  EntityRendererInvoker invoker = (EntityRendererInvoker)renderer;
                  boolean show = invoker.aeterna$shouldShowName(entity, 0.0)
                     && !com.engineerclient.render.ScoreboardNametags.dinnerbone(entity);
                  resident.cachedNameTag = show ? invoker.aeterna$getNameTag(entity) : null;
               } else {
                  resident.cachedNameTag = entity.shouldShowName() ? entity.getDisplayName() : null;
               }
               resident.hasNameTag = resident.cachedNameTag != null;
               resident.markNameBuilt();
            } else {
               resident.invalidateGeometry();
               return DECISION_FALLBACK;
            }
         }
         VISIBLE_DYNAMIC_PARTS.add(resident);
      }

      entitiesSkipped++;
      if (hologram) {
         hologramsSkipped++;
      }
      return DECISION_SKIP_VANILLA;
   }

   private static void promoteHologram(EntityResident resident, ArmorStand stand, Minecraft mc) {
      EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
      EntityRenderer<?, ?> renderer = fastRenderer(resident, stand, dispatcher);
      if (renderer == null) {
         return;
      }
      HologramFastPath.refreshHologramMetadata(resident, stand, renderer, partialTick);
      resident.cachedGlowing = isGlowingFast(stand);
      resident.lastRawGlowing = stand.isCurrentlyGlowing();
      if (stand.getVehicle() == null && isStationary(stand)) {
         AABB box = stand.getBoundingBox().inflate(0.5);
         long secKey = SectionPos.asLong(stand.blockPosition());
         resident.promoteToHologram(secKey, box, true);
      } else {
         resident.promoteToMovingHologram();
      }
   }

   private static @Nullable EntityRenderer<?, ?> fastRenderer(EntityResident resident, Entity entity, EntityRenderDispatcher dispatcher) {
      FastRendererAccess access = (FastRendererAccess)dispatcher;
      int epoch = access.aeterna$rendererEpoch();
      EntityRenderer<?, ?> r = resident.cachedRenderer;
      if (r == null || resident.rendererEpoch != epoch) {
         r = access.aeterna$fastRendererAccess(entity);
         resident.cachedRenderer = r;
         resident.rendererEpoch = epoch;
      }
      return r;
   }

   private static boolean isStationary(Entity e) {
      return e.getX() == e.xOld
         && e.getY() == e.yOld
         && e.getZ() == e.zOld
         && e.getYRot() == e.yRotO
         && e.getXRot() == e.xRotO;
   }

   private static boolean stillHologram(EntityResident resident, Entity entity, Minecraft mc) {
      if (entity instanceof Interaction) {
         return isStationary(entity)
            && !entity.isRemoved()
            && resident.hasFreshBounds()
            && !resident.hasNameTag
            && SectionPos.asLong(entity.blockPosition()) == resident.sectionKey
            && mc.getEntityRenderDispatcher().crosshairPickEntity != entity;
      }
      if (!(entity instanceof ArmorStand stand)) {
         return false;
      }
      if (mc.getEntityRenderDispatcher().crosshairPickEntity == entity || mc.getCameraEntity() == entity) {
         return false;
      }
      // Equipment invalidated in ClientPacketListenerMixin.handleSetEquipment, flags/customName in SynchedEntityDataMixin; only fast flags per frame.
      if (!HologramFastPath.isEligibleFlags(stand, true)) {
         return false;
      }
      if (resident.cell != null
         && (!isStationary(entity) || !resident.hasFreshBounds() || SectionPos.asLong(entity.blockPosition()) != resident.sectionKey)) {
         GpuRegionBatchManager.unregisterResident(resident, resident.cell);
         resident.cell = null;
      }
      return true;
   }

   public static boolean isDisplayFireFast(Entity entity) {
      if (frameHideEntityFire) {
         return false;
      }
      boolean onFire = entity.getRemainingFireTicks() > 0
         || (entity instanceof CacheHolder h ? (h.aeterna$sharedFlags() & 1) != 0 : ((EntityAccessor)entity).aeterna$getSharedFlag(0));
      return onFire && entity.displayFireAnimation();
   }

   public static boolean hasAmbientInNeighborhood(boolean[] grid7x7, int dx, int dz) {
      int cx = dx + 3;
      int cz = dz + 3;
      for (int ox = -1; ox <= 1; ox++) {
         int row = (cx + ox) * 7;
         for (int oz = -1; oz <= 1; oz++) {
            if (grid7x7[row + cz + oz]) {
               return true;
            }
         }
      }
      return false;
   }

   private static int handleRigidVisibility(
      EntityResident resident, Entity entity, Minecraft mc, Frustum frustum, double cx, double cy, double cz
   ) {
      if (resident.rigidMesh == null) {
         resident.invalidateGeometry();
         return DECISION_FALLBACK;
      }
      int code = exactResidentCull(resident, entity, frustum, true);
      boolean bodyCulled = code != RES_DRAWN;
      boolean keepAllowed = code == RES_OCCLUDED;
      net.minecraft.network.chat.Component starName = entity.getCustomName() != null ? entity.getCustomName() : resident.cachedNameTag;
      boolean starredNametag = Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, starName);
      boolean keepNametagThroughWalls = (Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_ALWAYS && resident.hasNameTag)
         || starredNametag;
      if (bodyCulled && !(keepAllowed && keepNametagThroughWalls)) {
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }
      VisWave.inc(bodyCulled ? VisWave.TAG_KEPT_OCCLUDED : VisWave.RESIDENT_DRAWN);

      if (!bodyCulled) {
         RigidGpuBatchManager.markVisible(resident);
      }
      if (resident.hasNameTag || (!bodyCulled && resident.hasShadow && frameShadows)) {
         if (entity instanceof ArmorStand && resident.nameStale()) {
            EntityRenderer<?, ?> renderer = frameDispatcher != null ? fastRenderer(resident, entity, frameDispatcher) : null;
            if (renderer != null) {
               EntityRendererInvoker invoker = (EntityRendererInvoker)renderer;
               boolean show = invoker.aeterna$shouldShowName(entity, 0.0)
                  && !com.engineerclient.render.ScoreboardNametags.dinnerbone(entity);
               resident.cachedNameTag = show ? invoker.aeterna$getNameTag(entity) : null;
            } else {
               resident.cachedNameTag = entity.shouldShowName() ? entity.getDisplayName() : null;
            }
            resident.hasNameTag = resident.cachedNameTag != null;
            resident.markNameBuilt();
         }
         VISIBLE_DYNAMIC_PARTS.add(resident);
      }
      entitiesSkipped++;
      return DECISION_SKIP_VANILLA;
   }

   private static @Nullable String stillRigidReason(EntityResident resident, Entity entity, Minecraft mc) {
      if (entity.isRemoved()) {
         return "notStillRigid:removed";
      }
      if (entity.isVehicle() || entity.getVehicle() != null) {
         return "notStillRigid:vehicle";
      }
      if (isDisplayFireFast(entity)) {
         return "notStillRigid:fire";
      }
      if (isGlowingFast(entity) != resident.cachedGlowing) {
         return "notStillRigid:glow";
      }
      EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
      if (dispatcher.crosshairPickEntity == entity || mc.getCameraEntity() == entity) {
         return "notStillRigid:pick";
      }
      if (entity.getXRot() != resident.rigidCaptureXRot) {
         return "notStillRigid:xRot";
      }
      if (entity instanceof LivingEntity living) {
         if (living.hurtTime > 0 || living.deathTime > 0) {
            return "notStillRigid:hurt";
         }
         if (!resident.rigidAllowYaw && living.yBodyRot != resident.rigidCaptureYaw) {
            return "notStillRigid:yaw";
         }
         if (!(entity instanceof ArmorStand) && Math.abs((living.yHeadRot - living.yBodyRot) - resident.rigidCaptureHeadDelta) > 1.0E-3F) {
            return "notStillRigid:headDelta";
         }
         if (entity instanceof ArmorStand stand) {
            long now = entity.level().getGameTime();
            if (now - stand.lastHit < 5L) {
               return "notStillRigid:hit";
            }
            if (!stand.isInvisible()) {
               return "notStillRigid:visible";
            }
         }
      } else if (!resident.rigidAllowYaw && entity.getYRot() != resident.rigidCaptureYaw) {
         return "notStillRigid:yaw";
      }
      return null;
   }

   private static boolean stillRetained(EntityResident resident, Entity entity, Minecraft mc) {
      if (!isStationary(entity) || !resident.hasFreshBounds()) {
         return false;
      }
      if (entity.isRemoved() || entity.isVehicle() || entity.getVehicle() != null || isDisplayFireFast(entity)) {
         return false;
      }
      if (SectionPos.asLong(entity.blockPosition()) != resident.sectionKey) {
         return false;
      }
      if (isGlowingFast(entity) != resident.cachedGlowing) {
         return false;
      }
      EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
      if (dispatcher.crosshairPickEntity == entity || mc.getCameraEntity() == entity) {
         return false;
      }
      if (entity instanceof LivingEntity living) {
         if (living.yBodyRot != living.yBodyRotO || living.yHeadRot != living.yHeadRotO) {
            return false;
         }
         if (living.hurtTime > 0 || living.deathTime > 0) {
            return false;
         }
         if (entity instanceof ArmorStand stand) {
            long now = entity.level().getGameTime();
            if (now - stand.lastHit < 5L) {
               return false;
            }
         } else if (living.getFallFlyingTicks() > 0 || living.isSwinging() || living.getTicksSinceLastKineticHitFeedback(0.0F) != 0.0F) {
            return false;
         }
      }
      return true;
   }

   public static boolean isGlowingFlagFast(byte flags) {
      return !frameDisableGlowing && (flags & 64) != 0;
   }

   public static boolean isGlowingFast(Entity entity) {
      if (!frameDisableGlowing && (entity instanceof CacheHolder h ? (h.aeterna$sharedFlags() & 64) != 0 : entity.isCurrentlyGlowing())) {
         return true;
      }
      return spectatorOutlines && entity.getType() == EntityTypes.PLAYER;
   }

   // Called inside LevelRenderer.submitEntities.
   public static void submitRetainedDynamicParts(PoseStack poseStack, CameraRenderState camera, SubmitNodeCollector collector) {
      if (!Aeterna.enabled || VISIBLE_DYNAMIC_PARTS.isEmpty()) {
         return;
      }
      Vec3 cpos = camera.pos;
      double cx = cpos.x;
      double cy = cpos.y;
      double cz = cpos.z;
      for (int i = 0, n = VISIBLE_DYNAMIC_PARTS.size(); i < n; i++) {
         EntityResident r = VISIBLE_DYNAMIC_PARTS.get(i);
         Entity e = r.entity;
         double dx = e.getX() - cx;
         double dy = e.getY() - cy;
         double dz = e.getZ() - cz;
         double distSq = dx * dx + dy * dy + dz * dz;
         if (r.mode == Mode.HOLOGRAM_ONLY) {
            HologramFastPath.submitHologramNameTag(r, poseStack, collector, camera, cx, cy, cz, distSq);
         } else if (r.mode == Mode.RETAINED_GPU || r.mode == Mode.RIGID_INSTANCE_GPU) {
            if (r.hasShadow && frameShadows && !r.cachedShadows.isEmpty()) {
               poseStack.pushPose();
               poseStack.translate(dx, dy, dz);
               collector.submitShadow(poseStack, r.cachedShadowRadius, r.cachedShadows);
               poseStack.popPose();
            }
            if (r.hasNameTag) {
               HologramFastPath.submitHologramNameTag(r, poseStack, collector, camera, cx, cy, cz, distSq);
            }
         }
      }
   }
}
