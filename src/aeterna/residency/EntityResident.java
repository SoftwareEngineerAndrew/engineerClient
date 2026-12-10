package io.github.aeterna.residency;

import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gpu.RegionDrawSlice;
import io.github.aeterna.gpu.ResidentEntry;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager.RigidMesh;
import io.github.aeterna.gui.HudVersions;
import java.util.Collections;
import java.util.List;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState.ShadowPiece;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

public final class EntityResident implements ResidentEntry {
   public enum Mode {
      DYNAMIC,
      SETTLING,
      RETAINED_GPU,
      RIGID_INSTANCE_GPU,
      RETAINED_ANIMATED,
      HOLOGRAM_ONLY
   }

   public final Entity entity;
   public Mode mode = Mode.DYNAMIC;

   public RenderStateCache.@Nullable Entry legacyEntry;
   public @Nullable RegionCell cell;
   public @Nullable RigidMesh rigidMesh;
   public int rigidWorldEpoch;
   public double rigidCaptureX;
   public double rigidCaptureY;
   public double rigidCaptureZ;
   public float rigidCaptureYaw;
   public float rigidCaptureHeadDelta;
   public float rigidCaptureXRot;
   public boolean rigidAllowYaw;
   private List<RegionDrawSlice> gpuSlices = Collections.emptyList();

   public long sectionKey;
   public double minX;
   public double minY;
   public double minZ;
   public double maxX;
   public double maxY;
   public double maxZ;
   public double boundsEntityX = Double.NaN;
   public double boundsEntityY;
   public double boundsEntityZ;
   public float boundsWidth = -1.0F;
   public float boundsHeight = -1.0F;
   public boolean affectedByCulling = true;
   public boolean oversized;

   public boolean hasNameTag;
   public @Nullable Component cachedNameTag;
   public @Nullable Vec3 cachedNameAttachment;
   public int cachedLightCoords;
   public boolean cachedDiscrete;
   public long nextNameOrLightCheckTick;
   public boolean dirtyName;
   // team packets (HudVersions.tab) and setting changes the cached ArmorStand name tag was built at; light epoch of cachedLightCoords
   public int nameTab = Integer.MIN_VALUE;
   public int nameSettings;
   public int lightEpoch;
   public long lastShouldRenderTick = -1L;
   // HudVersions.packets when the cached "true" above was taken: a packet handled since re-asks (latency audit #17)
   public int lastShouldRenderPackets;
   public boolean cachedShouldRender = true;

   public boolean cachedGlowing;
   public boolean lastRawGlowing;
   public int glowEpoch = -1;

   public boolean hasShadow;
   public float cachedShadowRadius;
   public List<ShadowPiece> cachedShadows = Collections.emptyList();

   public int settleFailures;
   public long settledTick = -1L;
   public int uploadedBuildId;
   public boolean needsLightRecheck;
   public int culledFrame = -1;
   public boolean culledCached;
   public @Nullable EntityRenderer<?, ?> cachedRenderer;
   public int rendererEpoch = -1;
   public boolean hologramDenied;
   // tick of the last denial (HologramFastPath.mayRecheckDenied) and the light-probe block the cached light was read at
   public long hologramDeniedTick;
   public long lightProbeKey = Long.MIN_VALUE;

   public EntityResident(Entity entity) {
      this.entity = entity;
      this.sectionKey = SectionPos.asLong(entity.blockPosition());
   }

   // drops region membership now (buffers retired behind fences on rebuild); back to DYNAMIC same frame
   public void invalidateGeometry() {
      if (this.cell != null) {
         GpuRegionBatchManager.unregisterResident(this, this.cell);
         this.cell = null;
      }
      if (this.rigidMesh != null) {
         RigidGpuBatchManager.releaseMesh(this.rigidMesh, this.rigidWorldEpoch);
         this.rigidMesh = null;
         this.rigidWorldEpoch = 0;
      }
      this.gpuSlices = Collections.emptyList();
      if (this.mode == Mode.RETAINED_GPU
         || this.mode == Mode.RIGID_INSTANCE_GPU
         || this.mode == Mode.RETAINED_ANIMATED
         || this.mode == Mode.SETTLING) {
         this.mode = Mode.DYNAMIC;
      }
      this.settleFailures = 0;
      this.settledTick = -1L;
      this.uploadedBuildId = 0;
      this.needsLightRecheck = false;
      this.culledFrame = -1;
      this.culledCached = false;
   }

   public void invalidateAll() {
      invalidateGeometry();
      this.legacyEntry = null;
      this.mode = Mode.DYNAMIC;
      this.boundsEntityX = Double.NaN;
      this.dirtyName = true;
      this.cachedShadows = Collections.emptyList();
      this.hasShadow = false;
      this.cachedNameTag = null;
      this.cachedNameAttachment = null;
      this.hologramDenied = false;
      this.lastShouldRenderTick = -1L;
      this.cachedShouldRender = true;
   }

   // name tag inputs besides the synced name (dirtyName): team prefix / colour, EC's name settings
   public boolean nameStale() {
      return this.dirtyName || this.nameTab != HudVersions.tab || this.nameSettings != HudVersions.settings;
   }

   public void markNameBuilt() {
      this.dirtyName = false;
      this.nameTab = HudVersions.tab;
      this.nameSettings = HudVersions.settings;
   }

   public void onNameDataChanged() {
      // A live entry keys its name tag on the synced-data version (RenderStateCache.onDataChanged ran first): it stays.
      this.dirtyName = true;
      if (this.cell != null) {
         this.cell.boundsDirty = true;
      }
   }

   public void promoteToHologram(long sectionKey, AABB cullBox, boolean affectedByCulling) {
      invalidateGeometry();
      this.legacyEntry = null;
      this.sectionKey = sectionKey;
      setBoundsFromBox(cullBox, affectedByCulling);
      this.hasNameTag = true;
      this.dirtyName = true;
      this.mode = Mode.HOLOGRAM_ONLY;
      GpuRegionBatchManager.registerResident(this);
   }

   public void promoteToMovingHologram() {
      invalidateGeometry();
      this.legacyEntry = null;
      this.hasNameTag = true;
      this.dirtyName = true;
      this.mode = Mode.HOLOGRAM_ONLY;
   }

   public void promoteToEmptyHologram(long sectionKey, AABB cullBox, boolean affectedByCulling) {
      invalidateGeometry();
      this.legacyEntry = null;
      this.sectionKey = sectionKey;
      setBoundsFromBox(cullBox, affectedByCulling);
      this.hasNameTag = false;
      this.dirtyName = false;
      this.cachedNameTag = null;
      this.cachedNameAttachment = null;
      this.hologramDenied = false;
      this.hasShadow = false;
      this.mode = Mode.HOLOGRAM_ONLY;
      GpuRegionBatchManager.registerResident(this);
   }

   public void promoteToRigidInstanceGpu(
      RigidMesh mesh,
      AABB cullBox,
      boolean affectedByCulling,
      double captureX,
      double captureY,
      double captureZ,
      float captureYaw,
      float captureHeadDelta,
      float captureXRot,
      boolean allowYaw
   ) {
      if (this.cell != null) {
         GpuRegionBatchManager.unregisterResident(this, this.cell);
         this.cell = null;
      }
      if (this.rigidMesh != null && this.rigidMesh != mesh) {
         RigidGpuBatchManager.releaseMesh(this.rigidMesh, this.rigidWorldEpoch);
      }
      this.rigidMesh = mesh;
      this.rigidWorldEpoch = RigidGpuBatchManager.currentWorldEpoch();
      this.legacyEntry = null;
      this.rigidCaptureX = captureX;
      this.rigidCaptureY = captureY;
      this.rigidCaptureZ = captureZ;
      this.rigidCaptureYaw = captureYaw;
      this.rigidCaptureHeadDelta = captureHeadDelta;
      this.rigidCaptureXRot = captureXRot;
      this.rigidAllowYaw = allowYaw;
      this.gpuSlices = Collections.emptyList();
      setBoundsFromBox(cullBox, affectedByCulling);
      this.mode = Mode.RIGID_INSTANCE_GPU;
   }

   public static boolean isRigidCandidate(Entity entity) {
      if (entity instanceof ArmorStand stand) {
         return stand.isInvisible()
            && !stand.isVehicle()
            && stand.getItemBySlot(EquipmentSlot.CHEST).isEmpty()
            && stand.getItemBySlot(EquipmentSlot.LEGS).isEmpty()
            && stand.getItemBySlot(EquipmentSlot.FEET).isEmpty()
            && (!stand.getItemBySlot(EquipmentSlot.HEAD).isEmpty()
               || !stand.getItemBySlot(EquipmentSlot.MAINHAND).isEmpty()
               || !stand.getItemBySlot(EquipmentSlot.OFFHAND).isEmpty());
      }
      if (entity instanceof Display.ItemDisplay display) {
         Display.RenderState rs = display.renderState();
         return rs != null && rs.billboardConstraints() == Display.BillboardConstraints.FIXED;
      }
      return false;
   }

   public void promoteToRetainedGpu(long sectionKey, List<RegionDrawSlice> slices, AABB cullBox, boolean affectedByCulling) {
      if (this.cell != null && this.sectionKey != sectionKey) {
         GpuRegionBatchManager.unregisterResident(this, this.cell);
         this.cell = null;
      }
      this.sectionKey = sectionKey;
      setBoundsFromBox(cullBox, affectedByCulling);
      if (this.oversized) {
         invalidateGeometry();
         return;
      }
      this.gpuSlices = slices;
      this.mode = Mode.RETAINED_GPU;
      GpuRegionBatchManager.registerResident(this);
   }

   public void setBoundsFromBox(AABB box, boolean affectedByCulling) {
      this.minX = box.minX;
      this.minY = box.minY;
      this.minZ = box.minZ;
      this.maxX = box.maxX;
      this.maxY = box.maxY;
      this.maxZ = box.maxZ;
      this.oversized = (this.maxX - this.minX) > 8.0 || (this.maxY - this.minY) > 8.0 || (this.maxZ - this.minZ) > 8.0;
      this.affectedByCulling = affectedByCulling;
      this.boundsEntityX = this.entity.getX();
      this.boundsEntityY = this.entity.getY();
      this.boundsEntityZ = this.entity.getZ();
      this.boundsWidth = this.entity.getBbWidth();
      this.boundsHeight = this.entity.getBbHeight();
      if (this.cell != null) {
         this.cell.boundsDirty = true;
      }
   }

   public boolean hasFreshBounds() {
      return !Double.isNaN(this.boundsEntityX)
         && this.entity.getX() == this.boundsEntityX
         && this.entity.getY() == this.boundsEntityY
         && this.entity.getZ() == this.boundsEntityZ
         && this.entity.getBbWidth() == this.boundsWidth
         && this.entity.getBbHeight() == this.boundsHeight;
   }

   @Override
   public long sectionKey() {
      return this.sectionKey;
   }

   @Override
   public double minX() {
      return this.minX;
   }

   @Override
   public double minY() {
      return this.minY;
   }

   @Override
   public double minZ() {
      return this.minZ;
   }

   @Override
   public double maxX() {
      return this.maxX;
   }

   @Override
   public double maxY() {
      return this.maxY;
   }

   @Override
   public double maxZ() {
      return this.maxZ;
   }

   @Override
   public boolean hasNameTag() {
      return this.hasNameTag;
   }

   @Override
   public boolean isGlowing() {
      return this.cachedGlowing;
   }

   public void setCulledForFrame(int frameId, boolean culled) {
      this.culledFrame = frameId;
      this.culledCached = culled;
   }

   @Override
   public boolean isCulledByMods() {
      return this.culledFrame == io.github.aeterna.culling.SpatialVisibilityCache.currentFrameId() && this.culledCached;
   }

   @Override
   public boolean isReadyForGpu() {
      return this.mode == Mode.RETAINED_GPU && !this.gpuSlices.isEmpty();
   }

   @Override
   public List<RegionDrawSlice> gpuSlices() {
      return this.gpuSlices;
   }

   @Override
   public void attachCell(@Nullable RegionCell cell) {
      this.cell = cell;
      if (cell == null) {
         this.gpuSlices = Collections.emptyList();
         this.uploadedBuildId = 0;
         this.settledTick = -1L;
         if (this.mode == Mode.RETAINED_GPU) {
            this.mode = Mode.DYNAMIC;
         }
      }
   }

   @Override
   public int uploadedBuildId() {
      return this.uploadedBuildId;
   }

   @Override
   public void markUploadedBuild(int buildId) {
      this.uploadedBuildId = buildId;
   }
}
