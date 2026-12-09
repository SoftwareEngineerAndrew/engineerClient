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
   private static boolean tickRanSinceLastExtract;
   private static boolean extractIsTickFrame;
   private static int frameRaycastBudget = io.github.aeterna.Tunables.raycastBudget;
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
   private static float prevCamYaw = Float.NaN;
   private static float prevCamPitch = Float.NaN;
   private static boolean cameraStationary;
   private static long levelLoadTick = Long.MIN_VALUE;
   private static boolean cameraJumpedThisFrame = true;
   private static boolean frameDisableGlowing;
   private static boolean frameHideEntityFire;
   private static boolean frameEntityHitboxes;
   private static int lastVisualConfigHash;

   public static long cellsCulled;
   public static long entitiesSkipped;
   public static long hologramsSkipped;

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

   public static void noteTickRan() {
      tickRanSinceLastExtract = true;
   }

   public static boolean isTickFrame() {
      return extractIsTickFrame;
   }

   public static boolean cameraJumpedThisFrame() {
      return cameraJumpedThisFrame;
   }

   public static int remainingRaycastBudget() {
      return frameRaycastBudget;
   }

   public static boolean tryConsumeRaycastBudget() {
      if (frameRaycastBudget > 0) {
         frameRaycastBudget--;
         return true;
      }
      return false;
   }

   public static boolean canDeferRoutineRaycast(
      boolean isTickFrame, int budgetRemaining, long ageTicks, boolean sameGeoEpoch, boolean cameraJumped
   ) {
      return sameGeoEpoch && !cameraJumped && ageTicks < io.github.aeterna.Tunables.losDeferAge && (isTickFrame || budgetRemaining <= 0);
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
      prevCamYaw = Float.NaN;
      prevCamPitch = Float.NaN;
      levelLoadTick = Long.MIN_VALUE;
      cameraJumpedThisFrame = true;
      tickRanSinceLastExtract = false;
      extractIsTickFrame = false;
      frameRaycastBudget = io.github.aeterna.Tunables.raycastBudget;
      worldGeometryEpoch++;
   }

   public static void noteBlockGeometryChange() {
      worldGeometryEpoch++;
   }

   public static void beginExtract(ClientLevel level, Camera camera, Frustum frustum) {
      Minecraft mc = Minecraft.getInstance();
      // Must be first: clearing caches resets what the rest sets this frame.
      com.engineerclient.culling.EntityVisibilityBridge.beginFrame(level, mc.player, mc.getCameraEntity(), level.getGameTime(), mc.gui.screen() != null);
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
      float camYaw = camera.yRot();
      float camPitch = camera.xRot();
      cameraStationary = camX == prevCamX && camY == prevCamY && camZ == prevCamZ
         && camYaw == prevCamYaw && camPitch == prevCamPitch;
      double jump = io.github.aeterna.Tunables.cameraJump;
      cameraJumpedThisFrame = !(Math.abs(camX - prevCamX) < jump
         && Math.abs(camY - prevCamY) < jump
         && Math.abs(camZ - prevCamZ) < jump);
      prevCamX = camX;
      prevCamY = camY;
      prevCamZ = camZ;
      prevCamYaw = camYaw;
      prevCamPitch = camPitch;
      frameMc = mc;
      partialTick = mc.getDeltaTracker().getGameTimeDeltaPartialTick(false);
      frameShadows = mc.options.entityShadows().get();
      frameEntityHitboxes = mc.debugEntries != null
         && mc.debugEntries.isCurrentlyEnabled(net.minecraft.client.gui.components.debug.DebugScreenEntries.ENTITY_HITBOXES);
      frameCameraEntity = mc.getCameraEntity();
      framePlayer = mc.player;
      frameDispatcher = mc.getEntityRenderDispatcher();
      frameLevel = level;
      frameTick = level.getGameTime();
      if (levelLoadTick == Long.MIN_VALUE) {
         levelLoadTick = frameTick;
      }
      extractIsTickFrame = tickRanSinceLastExtract;
      tickRanSinceLastExtract = false;
      frameRaycastBudget = extractIsTickFrame ? 0 : io.github.aeterna.Tunables.raycastBudget;
      spectatorOutlines = mc.player != null && mc.player.isSpectator() && mc.options.keySpectatorOutlines.isDown();
      frameId++;
      VISIBLE_DYNAMIC_PARTS.clear();
      ModCompat.beginVisibilityFrame();
      GpuRegionBatchManager.beginFrame(camX, camY, camZ);
      RigidGpuBatchManager.beginFrame(camX, camY, camZ, partialTick);
      io.github.aeterna.gpu.HologramGpuBatchManager.beginFrame();
      io.github.aeterna.gpu.ItemGpuBatchManager.beginFrame();
      com.engineerclient.culling.DungeonCullEngine.updateFromCamera(level, camera);

      if (!Aeterna.enabled || !Aeterna.spatialCulling) {
         return;
      }

      FrustumAccessor frustumAccess = (FrustumAccessor)frustum;
      boolean reuseCellVis = cameraStationary && !extractIsTickFrame;
      List<RegionCell> activeCells = GpuRegionBatchManager.activeCells();
      for (int ci = 0, cn = activeCells.size(); ci < cn; ci++) {
         RegionCell cell = activeCells.get(ci);
         if (cell.residents().isEmpty()) {
            continue;
         }
         boolean hadCleanBounds = !cell.boundsDirty;
         cell.ensureBounds();
         if (Double.isInfinite(cell.minX)) {
            continue;
         }
         if (reuseCellVis && hadCleanBounds) {
            if (!cell.frustumVisible || (!cell.sodiumVisible && !cell.hasNamedOrGlowing)) {
               cell.visibleFrame = -1;
               cellsCulled++;
               continue;
            }
            cell.visibleFrame = frameId;
            GpuRegionBatchManager.markCellVisible(cell);
            continue;
         }
         if (com.engineerclient.culling.EntityCulling.cullsCell(cell.sectionKey, cell.hasNamedOrGlowing)) {
            cell.frustumVisible = false;
            cell.sodiumVisible = false;
            cell.visibleFrame = -1;
            cellsCulled++;
            continue;
         }
         if (!frustumAccess.aeterna$testAab(cell.minX, cell.minY, cell.minZ, cell.maxX, cell.maxY, cell.maxZ)) {
            cell.frustumVisible = false;
            cell.sodiumVisible = false;
            cell.visibleFrame = -1;
            cellsCulled++;
            continue;
         }
         boolean sodiumVisible = isSodiumBoxVisible(cell.minX, cell.minY, cell.minZ, cell.maxX, cell.maxY, cell.maxZ);
         cell.frustumVisible = true;
         cell.sodiumVisible = sodiumVisible;
         if (!sodiumVisible && !cell.hasNamedOrGlowing) {
            cell.visibleFrame = -1;
            cellsCulled++;
            continue;
         }
         cell.visibleFrame = frameId;
         GpuRegionBatchManager.markCellVisible(cell);
      }
   }

   private static boolean isCellVisible(RegionCell cell) {
      return cell.visibleFrame == frameId;
   }

   // During the first ~1s after a lobby/world swap, Sodium's chunk occlusion graph is still meshing,
   // causing isBoxVisibleInSodium() to return false for NPCs whose nametags already loaded.
   private static boolean isSodiumBoxVisible(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
      if (levelLoadTick == Long.MIN_VALUE || frameTick - levelLoadTick < io.github.aeterna.Tunables.loadGraceTicks) {
         return true;
      }
      return ModCompat.isBoxVisibleInSodium(minX, minY, minZ, maxX, maxY, maxZ);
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

   // Survivors of the per-frame fast visibility pass (reused, render thread only).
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
      return Aeterna.enabled && !StateVerifier.active && entity instanceof CacheHolder holder
         && holder.aeterna$ecHideTick() == frameTick && holder.aeterna$ecHideConfigHash() == lastVisualConfigHash;
   }

   public static Iterable<Entity> filterEntities(Iterable<Entity> all, Frustum frustum, double cx, double cy, double cz) {
      java.util.ArrayList<Entity> out = FRAME_SURVIVORS;
      out.clear();
      int in = 0;
      for (Entity entity : all) {
         in++;
         if (com.engineerclient.culling.EntityCulling.cullsEntity(entity)) {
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
      // per-tick hide cache bypassed where the answer can change mid-tick: hidden players, items Early Pickup just took
      boolean bypassHideCache = entity instanceof Player && com.engineerclient.culling.EntityVisibilityBridge.isHidePlayersActive()
         || entity instanceof net.minecraft.world.entity.item.ItemEntity && com.engineerclient.secretping.EarlyPickup.hasTaken();
      boolean ecHidden;
      if (!bypassHideCache
         && holder.aeterna$ecHideTick() == frameTick
         && holder.aeterna$ecHideConfigHash() == lastVisualConfigHash) {
         ecHidden = holder.aeterna$ecHidden();
      } else {
         ecHidden = com.engineerclient.culling.EntityVisibilityBridge.shouldHideByEngineerClient(entity);
         if (!bypassHideCache) {
            holder.aeterna$setEcHide(frameTick, lastVisualConfigHash, ecHidden);
         }
      }
      if (ecHidden) {
         return DECISION_SKIP_VANILLA;
      }

      if (Aeterna.spatialCulling
         && !frameEntityHitboxes
         && entity instanceof ArmorStand stand) {
         byte flags = holder.aeterna$sharedFlags();
         if ((flags & 32) != 0
            && !(holder.aeterna$customNameVisible() && holder.aeterna$hasCustomName())
            && !isGlowingFlagFast(flags)
            && !isDisplayFireFast(stand)
            && !stand.isVehicle()
            && !stand.isPassenger()
            && HologramFastPath.hasEmptyEquipment(stand)) {
            entitiesSkipped++;
            return DECISION_SKIP_VANILLA;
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
            return checkDynamicEarlyCull(entity, holder, null, frustum);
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

      if (mode == Mode.RIGID_INSTANCE_GPU && Aeterna.gpuRetained) {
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

      if (mode == Mode.RETAINED_GPU && Aeterna.gpuRetained) {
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
         if (cell == null || !cell.hasUploadedGpu() || resident.uploadedBuildId != cell.buildId) {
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

      return checkDynamicEarlyCull(entity, holder, resident, frustum);
   }

   private static int checkDynamicEarlyCull(Entity entity, CacheHolder holder, @Nullable EntityResident resident, Frustum frustum) {
      if (!Aeterna.spatialCulling) {
         return DECISION_FALLBACK;
      }
      boolean glowing = isGlowingFlagFast(holder.aeterna$sharedFlags())
         || (spectatorOutlines && entity.getType() == EntityTypes.PLAYER);
      boolean isCamOrPlayer = entity == frameCameraEntity || (framePlayer != null && entity == framePlayer);
      boolean customNameVisible = holder.aeterna$customNameVisible();
      boolean testedFreshFrustum = false;
      if (resident != null
         && resident.affectedByCulling
         && resident.hasFreshBounds()
         && !(entity instanceof Display)
         && !entity.isVehicle()
         && !glowing
         && !isCamOrPlayer) {
         testedFreshFrustum = true;
         if (!((FrustumAccessor)frustum).aeterna$testAab(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ)) {
            entitiesSkipped++;
            return DECISION_SKIP_VANILLA;
         }
         if (Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT
            && customNameVisible
            && !NameTagVisibility.isEntityNametagVisible(entity, entity.getCustomName())
            && !ModCompat.isBoxVisibleInSodium(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ)) {
            entitiesSkipped++;
            return DECISION_SKIP_VANILLA;
         }
      }
      if (isCamOrPlayer
         || glowing
         || (framePlayer != null && entity.hasIndirectPassenger(framePlayer))) {
         return DECISION_FALLBACK;
      }
      // tick/position-stable inputs (swept padded box, structural flags, can-skip) computed once per tick per entity
      EntityVisState vis = EntityVisState.of(entity, holder, frameTick, customNameVisible);
      if (vis.structuralFallback) {
         return DECISION_FALLBACK;
      }
      if (!testedFreshFrustum && (resident == null || resident.affectedByCulling)) {
         if (!((FrustumAccessor)frustum).aeterna$testAab(vis.minX, vis.minY, vis.minZ, vis.maxX, vis.maxY, vis.maxZ)) {
            if (vis.canFrustumSkip) {
               entitiesSkipped++;
               return DECISION_SKIP_VANILLA;
            }
            return DECISION_FALLBACK;
         }
      }
      if (entity instanceof Player) {
         boolean fakePlayerNoTag = entity.getUUID().version() == 2
            && (Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT
               || (entity.getTeam() != null && entity.getTeam().getNameTagVisibility() == net.minecraft.world.scores.Team.Visibility.NEVER));
         if (!fakePlayerNoTag) {
            return DECISION_FALLBACK;
         }
      } else if (customNameVisible) {
         if (Aeterna.nametagWallMode != Aeterna.NAMETAG_WALL_INSTANT
            || NameTagVisibility.isEntityNametagVisible(entity, entity.getCustomName())) {
            return DECISION_FALLBACK;
         }
      }
      if (isOccludedByWall(entity, holder, resident)) {
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }
      return DECISION_FALLBACK;
   }

   public static boolean isBodyLosStillValid(
      long lastTick,
      long currentTick,
      int lastGeoEpoch,
      int currentGeoEpoch,
      double lastEx,
      double lastEy,
      double lastEz,
      double lastCx,
      double lastCy,
      double lastCz,
      double ex,
      double ey,
      double ez,
      double cx,
      double cy,
      double cz
   ) {
      return isBodyLosStillValid(
         lastTick, currentTick, lastGeoEpoch, currentGeoEpoch,
         lastEx, lastEy, lastEz, lastCx, lastCy, lastCz,
         ex, ey, ez, cx, cy, cz, 0
      );
   }

   public static boolean isBodyLosStillValid(
      long lastTick,
      long currentTick,
      int lastGeoEpoch,
      int currentGeoEpoch,
      double lastEx,
      double lastEy,
      double lastEz,
      double lastCx,
      double lastCy,
      double lastCz,
      double ex,
      double ey,
      double ez,
      double cx,
      double cy,
      double cz,
      int staggerTicks
   ) {
      return isBodyLosStillValid(
         lastTick, currentTick, lastGeoEpoch, currentGeoEpoch,
         lastEx, lastEy, lastEz, lastCx, lastCy, lastCz,
         ex, ey, ez, cx, cy, cz, staggerTicks, true
      );
   }

   // Visible: odd/even tick stagger. Occluded: recheck next tick or after 0.5 block move, else corner-peeking mobs show 100-150ms late.
   public static boolean isBodyLosStillValid(
      long lastTick,
      long currentTick,
      int lastGeoEpoch,
      int currentGeoEpoch,
      double lastEx,
      double lastEy,
      double lastEz,
      double lastCx,
      double lastCy,
      double lastCz,
      double ex,
      double ey,
      double ez,
      double cx,
      double cy,
      double cz,
      int staggerTicks,
      boolean currentlyVisible
   ) {
      if (lastTick < 0L || currentTick < lastTick || lastGeoEpoch != currentGeoEpoch) {
         return false;
      }
      long age = currentTick - lastTick;
      long movingMaxAge;
      double movingDisp;
      if (currentlyVisible) {
         movingMaxAge = 1L + (staggerTicks & 1L);
         movingDisp = io.github.aeterna.Tunables.losVisibleDisp;
      } else {
         double dx = ex - cx;
         double dy = ey - cy;
         double dz = ez - cz;
         double near = io.github.aeterna.Tunables.losNearDist;
         if (dx * dx + dy * dy + dz * dz < near * near) {
            movingMaxAge = 0L;
            movingDisp = io.github.aeterna.Tunables.losNearOccludedDisp;
         } else {
            movingMaxAge = 1L + (staggerTicks & 1L);
            movingDisp = io.github.aeterna.Tunables.losFarOccludedDisp;
         }
      }
      if (age <= movingMaxAge) {
         return Math.abs(cx - lastCx) < movingDisp
            && Math.abs(cy - lastCy) < movingDisp
            && Math.abs(cz - lastCz) < movingDisp
            && Math.abs(ex - lastEx) < movingDisp
            && Math.abs(ey - lastEy) < movingDisp
            && Math.abs(ez - lastEz) < movingDisp;
      }
      if (age <= io.github.aeterna.Tunables.losStaticMaxAge) {
         // Entity+camera ~static: reuse up to losStaticMaxAge+1 ticks.
         double s = io.github.aeterna.Tunables.losStaticDisp;
         return Math.abs(ex - lastEx) < s
            && Math.abs(ey - lastEy) < s
            && Math.abs(ez - lastEz) < s
            && Math.abs(cx - lastCx) < s
            && Math.abs(cy - lastCy) < s
            && Math.abs(cz - lastCz) < s;
      }
      return false;
   }

   private static boolean isOccludedByWall(Entity entity, CacheHolder holder, @Nullable EntityResident resident) {
      return isOccludedByWall(entity, holder, resident, -1);
   }

   // precomputedSodium: -1 = unknown, 0 = hidden, 1 = visible.
   private static boolean isOccludedByWall(Entity entity, CacheHolder holder, @Nullable EntityResident resident, int precomputedSodium) {
      if (frameLevel == null) {
         return false;
      }
      if (!cameraJumpedThisFrame && holder.aeterna$losFastSameTick(frameTick, worldGeometryEpoch)) {
         return !holder.aeterna$losVisible();
      }
      double ex = entity.getX();
      double ey = entity.getY();
      double ez = entity.getZ();
      if (holder.aeterna$losStillValid(frameTick, worldGeometryEpoch, ex, ey, ez, camX, camY, camZ)) {
         return !holder.aeterna$losVisible();
      }
      long prevTick = holder.aeterna$losTick();
      if (prevTick >= 0L
         && (canDeferRoutineRaycast(
               extractIsTickFrame,
               frameRaycastBudget,
               frameTick - prevTick,
               holder.aeterna$losGeoEpoch() == worldGeometryEpoch,
               cameraJumpedThisFrame
            )
            || (!cameraJumpedThisFrame && frameRaycastBudget <= 0 && frameTick - prevTick < io.github.aeterna.Tunables.losDeferAge))) {
         return !holder.aeterna$losVisible();
      }
      boolean visible;
      boolean sodiumVisible;
      if (precomputedSodium >= 0) {
         sodiumVisible = precomputedSodium != 0;
      } else if (resident != null && resident.hasFreshBounds()) {
         sodiumVisible = isSodiumBoxVisible(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ);
      } else {
         AABB bb = entity.getBoundingBox();
         sodiumVisible = isSodiumBoxVisible(bb.minX, bb.minY, bb.minZ, bb.maxX, bb.maxY, bb.maxZ);
      }
      if (!sodiumVisible) {
         visible = false;
      } else {
         tryConsumeRaycastBudget();
         float losW = entity.getBbWidth();
         float losH = entity.getBbHeight();
         // Marker ArmorStands (e.g. sleeping Fel heads buried in dungeon floors) report 0x0 AABB at their feet underground.
         // Use their visual stand height so line-of-sight rays test the visible head above the floor.
         if (entity instanceof ArmorStand stand) {
            float visualH = ArmorStandHeights.visualHeight(stand.isSmall());
            if (losH < visualH) {
               losH = visualH;
            }
            if (losW < 0.5F) {
               losW = 0.5F;
            }
         }
         visible = NameTagVisibility.hasBodyLineOfSight(
            frameLevel, ex, ey, ez, losW, losH
         );
      }
      holder.aeterna$setLos(frameTick, worldGeometryEpoch, visible, ex, ey, ez, camX, camY, camZ);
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
      if (Aeterna.spatialCulling && cell != null && !isCellVisible(cell)) {
         resident.setCulledForFrame(frameId, true);
         cell.anyCulledFrame = frameId;
         entitiesSkipped++;
         if (hologram) {
            hologramsSkipped++;
         }
         return DECISION_SKIP_VANILLA;
      }
      if (cell == null && hologram) {
         double ex = entity.getX();
         double ey = entity.getY();
         double ez = entity.getZ();
         if (!((FrustumAccessor)frustum).aeterna$testAab(ex - 1.5, ey - 0.5, ez - 1.5, ex + 1.5, ey + 2.5, ez + 1.5)) {
            resident.setCulledForFrame(frameId, true);
            entitiesSkipped++;
            hologramsSkipped++;
            return DECISION_SKIP_VANILLA;
         }
      }

      double dx = entity.getX() - cx;
      double dy = entity.getY() - cy;
      double dz = entity.getZ() - cz;
      double distSq = dx * dx + dy * dy + dz * dz;
      if (!((EntityAccessor)entity).aeterna$shouldRenderAtSqrDistance(distSq)) {
         resident.setCulledForFrame(frameId, true);
         if (cell != null) {
            cell.anyCulledFrame = frameId;
         }
         entitiesSkipped++;
         if (hologram) {
            hologramsSkipped++;
         }
         return DECISION_SKIP_VANILLA;
      }

      boolean sodiumCulled = Aeterna.spatialCulling
         && !resident.cachedGlowing
         && ((cell != null && !cell.sodiumVisible && !ModCompat.isBoxVisibleInSodium(resident.minX, resident.minY, resident.minZ, resident.maxX, resident.maxY, resident.maxZ))
            || (cell == null && hologram && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT
               && !ModCompat.isBoxVisibleInSodium(entity.getX() - 0.5, entity.getY(), entity.getZ() - 0.5, entity.getX() + 0.5, entity.getY() + 2.0, entity.getZ() + 0.5)));
      boolean wallOccluded = Aeterna.spatialCulling
         && !resident.cachedGlowing
         && !hologram
         && entity instanceof CacheHolder ch
         && isOccludedByWall(entity, ch, resident);
      boolean bodyCulled = sodiumCulled || wallOccluded;
      resident.setCulledForFrame(frameId, bodyCulled);
      if (bodyCulled && cell != null) {
         cell.anyCulledFrame = frameId;
      }

      net.minecraft.network.chat.Component starName = entity.getCustomName() != null ? entity.getCustomName() : resident.cachedNameTag;
      boolean starredNametag = Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, starName);
      boolean keepNametagThroughWalls = (Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_ALWAYS && (resident.hasNameTag || hologram))
         || starredNametag;
      if (bodyCulled && !keepNametagThroughWalls) {
         entitiesSkipped++;
         if (hologram) {
            hologramsSkipped++;
         }
         return DECISION_SKIP_VANILLA;
      }

      boolean showNametag = resident.hasNameTag && NameTagVisibility.isEntityNametagVisible(entity, starName, starredNametag);
      boolean emitDynamic = showNametag || (!hologram && !bodyCulled && resident.hasShadow && frameShadows);
      if (emitDynamic) {
         long now = frameTick;
         if (hologram) {
            boolean nameWasDirty = resident.dirtyName;
            EntityRenderer<?, ?> renderer = fastRenderer(resident, entity, frameDispatcher);
            if (nameWasDirty || (!extractIsTickFrame && now >= resident.nextNameOrLightCheckTick)) {
               if (renderer != null) {
                  HologramFastPath.refreshHologramMetadata(resident, (ArmorStand)entity, renderer, partialTick, now);
               }
            }
            // Keep other mods' EntityRenderer.shouldRender hooks (hide 0HP tags, dying stands, mob dialogue, damage numbers) on HOLOGRAM_ONLY stands.
            if (renderer != null && (nameWasDirty || now != resident.lastShouldRenderTick)) {
               @SuppressWarnings("unchecked")
               boolean allow = ((EntityRenderer<Entity, ?>)renderer).shouldRender(entity, frustum, cx, cy, cz, partialTick);
               if (allow) {
                  resident.cachedShouldRender = true;
                  resident.lastShouldRenderTick = now;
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
         } else if (resident.dirtyName) {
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
               resident.dirtyName = false;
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
      long now = stand.level().getGameTime();
      HologramFastPath.refreshHologramMetadata(resident, stand, renderer, partialTick, now);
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
      double ox = entity.getX() - resident.rigidCaptureX;
      double oy = entity.getY() - resident.rigidCaptureY;
      double oz = entity.getZ() - resident.rigidCaptureZ;
      if (!((FrustumAccessor)frustum).aeterna$testAab(
            resident.minX + ox, resident.minY + oy, resident.minZ + oz, resident.maxX + ox, resident.maxY + oy, resident.maxZ + oz
         )) {
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }

      double dx = entity.getX() - cx;
      double dy = entity.getY() - cy;
      double dz = entity.getZ() - cz;
      double distSq = dx * dx + dy * dy + dz * dz;
      if (!((EntityAccessor)entity).aeterna$shouldRenderAtSqrDistance(distSq)) {
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }
      boolean sodiumHidden = Aeterna.spatialCulling
         && !resident.cachedGlowing
         && !ModCompat.isBoxVisibleInSodium(resident.minX + ox, resident.minY + oy, resident.minZ + oz, resident.maxX + ox, resident.maxY + oy, resident.maxZ + oz);
      boolean wallOccluded = !sodiumHidden
         && Aeterna.spatialCulling
         && !resident.cachedGlowing
         && entity instanceof CacheHolder ch
         && isOccludedByWall(entity, ch, null, 1);
      boolean bodyCulled = sodiumHidden || wallOccluded;
      net.minecraft.network.chat.Component starName = entity.getCustomName() != null ? entity.getCustomName() : resident.cachedNameTag;
      boolean starredNametag = Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, starName);
      boolean keepNametagThroughWalls = (Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_ALWAYS && resident.hasNameTag)
         || starredNametag;
      if (bodyCulled && !keepNametagThroughWalls) {
         entitiesSkipped++;
         return DECISION_SKIP_VANILLA;
      }

      if (!bodyCulled) {
         RigidGpuBatchManager.markVisible(resident);
      }
      boolean showNametag = resident.hasNameTag && NameTagVisibility.isEntityNametagVisible(entity, starName, starredNametag);
      if (showNametag || (!bodyCulled && resident.hasShadow && frameShadows)) {
         if (resident.dirtyName && entity instanceof ArmorStand) {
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
            resident.dirtyName = false;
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
            if (r.hasNameTag && r.cachedNameTag != null && distSq < r.nameRangeSq) {
               HologramFastPath.submitHologramNameTag(r, poseStack, collector, camera, cx, cy, cz, distSq);
            }
         }
      }
   }
}
