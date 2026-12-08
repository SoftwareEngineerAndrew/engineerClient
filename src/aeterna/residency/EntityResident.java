package io.github.aeterna.residency;

import io.github.aeterna.*;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.*;
import io.github.aeterna.gpu.RigidGpuBatchManager.RigidMesh;
import java.util.*;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState.ShadowPiece;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.phys.*;
import org.jspecify.annotations.Nullable;

public final class EntityResident extends BaseResident {
   public enum Mode { DYNAMIC, SETTLING, RETAINED_GPU, RIGID_INSTANCE_GPU, RETAINED_ANIMATED, HOLOGRAM_ONLY }

   public final Entity entity;
   public Mode mode = Mode.DYNAMIC;
   public RenderStateCache.@Nullable Entry legacyEntry;
   public @Nullable RigidMesh rigidMesh;
   public int rigidWorldEpoch;
   public double rigidCaptureX, rigidCaptureY, rigidCaptureZ;
   public float rigidCaptureYaw, rigidCaptureHeadDelta, rigidCaptureXRot;
   public boolean rigidAllowYaw;

   public double boundsEntityX = Double.NaN, boundsEntityY, boundsEntityZ;
   public float boundsWidth = -1.0F, boundsHeight = -1.0F;
   public boolean affectedByCulling = true, oversized;

   public boolean hasNameTag, cachedDiscrete, dirtyName, cachedShouldRender = true;
   public @Nullable Component cachedNameTag;
   public @Nullable Vec3 cachedNameAttachment;
   public double nameRangeSq = 4096.0;
   public int cachedLightCoords;
   public long nextNameOrLightCheckTick, lastShouldRenderTick = -1L;

   public boolean cachedGlowing, lastRawGlowing;
   public int glowEpoch = -1;
   public boolean hasShadow;
   public float cachedShadowRadius;
   public List<ShadowPiece> cachedShadows = Collections.emptyList();

   public int settleFailures, culledFrame = -1, rendererEpoch = -1;
   public long settledTick = -1L;
   public boolean needsLightRecheck, culledCached, hologramDenied;
   public @Nullable EntityRenderer<?, ?> cachedRenderer;

   public EntityResident(Entity entity) {
      this.entity = entity;
      this.sectionKey = SectionPos.asLong(entity.blockPosition());
   }

   public void invalidateGeometry() {
      detachCell();
      if (this.rigidMesh != null) { RigidGpuBatchManager.releaseMesh(this.rigidMesh, this.rigidWorldEpoch); this.rigidMesh = null; this.rigidWorldEpoch = 0; }
      this.gpuSlices = Collections.emptyList();
      if (this.mode != Mode.DYNAMIC && this.mode != Mode.HOLOGRAM_ONLY) this.mode = Mode.DYNAMIC;
      this.settleFailures = this.uploadedBuildId = 0;
      this.settledTick = -1L;
      this.needsLightRecheck = this.culledCached = false;
      this.culledFrame = -1;
   }

   public void invalidateAll() {
      invalidateGeometry();
      this.legacyEntry = null; this.mode = Mode.DYNAMIC; this.boundsEntityX = Double.NaN;
      this.dirtyName = this.cachedShouldRender = true;
      this.cachedShadows = Collections.emptyList();
      this.hasShadow = this.hologramDenied = false;
      this.cachedNameTag = null; this.cachedNameAttachment = null;
      this.lastShouldRenderTick = -1L;
   }

   public void onNameDataChanged() {
      this.dirtyName = true;
      if (this.mode == Mode.DYNAMIC || this.mode == Mode.SETTLING) this.legacyEntry = null;
      else if (this.cell != null) this.cell.boundsDirty = true;
   }

   public void promoteToHologram(long sectionKey, AABB cullBox, boolean affectedByCulling) {
      initHologram(true); this.sectionKey = sectionKey; setBoundsFromBox(cullBox, affectedByCulling);
      GpuRegionBatchManager.registerResident(this);
   }

   public void promoteToMovingHologram() { initHologram(true); }

   public void promoteToEmptyHologram(long sectionKey, AABB cullBox, boolean affectedByCulling) {
      initHologram(false); this.sectionKey = sectionKey; setBoundsFromBox(cullBox, affectedByCulling);
      this.cachedNameTag = null; this.cachedNameAttachment = null;
      this.hologramDenied = this.hasShadow = false;
      GpuRegionBatchManager.registerResident(this);
   }

   private void initHologram(boolean named) {
      invalidateGeometry(); this.legacyEntry = null;
      this.hasNameTag = this.dirtyName = named;
      this.mode = Mode.HOLOGRAM_ONLY;
   }

   public void promoteToRigidInstanceGpu(
      RigidMesh mesh, AABB cullBox, boolean affectedByCulling,
      double captureX, double captureY, double captureZ,
      float captureYaw, float captureHeadDelta, float captureXRot, boolean allowYaw
   ) {
      detachCell();
      if (this.rigidMesh != null && this.rigidMesh != mesh) RigidGpuBatchManager.releaseMesh(this.rigidMesh, this.rigidWorldEpoch);
      this.rigidMesh = mesh; this.rigidWorldEpoch = RigidGpuBatchManager.currentWorldEpoch(); this.legacyEntry = null;
      this.rigidCaptureX = captureX; this.rigidCaptureY = captureY; this.rigidCaptureZ = captureZ;
      this.rigidCaptureYaw = captureYaw; this.rigidCaptureHeadDelta = captureHeadDelta;
      this.rigidCaptureXRot = captureXRot; this.rigidAllowYaw = allowYaw;
      this.gpuSlices = Collections.emptyList();
      setBoundsFromBox(cullBox, affectedByCulling);
      this.mode = Mode.RIGID_INSTANCE_GPU;
   }

   public static boolean isRigidCandidate(Entity entity) {
      if (entity instanceof ArmorStand stand) {
         return stand.isInvisible() && !stand.isVehicle()
            && stand.getItemBySlot(EquipmentSlot.CHEST).isEmpty() && stand.getItemBySlot(EquipmentSlot.LEGS).isEmpty()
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
      if (this.cell != null && this.sectionKey != sectionKey) detachCell();
      this.sectionKey = sectionKey;
      setBoundsFromBox(cullBox, affectedByCulling);
      if (this.oversized) { invalidateGeometry(); return; }
      this.gpuSlices = slices;
      this.mode = Mode.RETAINED_GPU;
      GpuRegionBatchManager.registerResident(this);
   }

   public void setBoundsFromBox(AABB box, boolean affectedByCulling) {
      this.minX = box.minX; this.minY = box.minY; this.minZ = box.minZ;
      this.maxX = box.maxX; this.maxY = box.maxY; this.maxZ = box.maxZ;
      this.oversized = (this.maxX - this.minX) > 8.0 || (this.maxY - this.minY) > 8.0 || (this.maxZ - this.minZ) > 8.0;
      this.affectedByCulling = affectedByCulling;
      this.boundsEntityX = this.entity.getX(); this.boundsEntityY = this.entity.getY(); this.boundsEntityZ = this.entity.getZ();
      this.boundsWidth = this.entity.getBbWidth(); this.boundsHeight = this.entity.getBbHeight();
      if (this.cell != null) this.cell.boundsDirty = true;
   }

   public boolean hasFreshBounds() {
      return !Double.isNaN(this.boundsEntityX)
         && this.entity.getX() == this.boundsEntityX && this.entity.getY() == this.boundsEntityY && this.entity.getZ() == this.boundsEntityZ
         && this.entity.getBbWidth() == this.boundsWidth && this.entity.getBbHeight() == this.boundsHeight;
   }

   public void setCulledForFrame(int frameId, boolean culled) { this.culledFrame = frameId; this.culledCached = culled; }

   @Override public boolean hasNameTag() { return this.hasNameTag; }
   @Override public boolean isGlowing() { return this.cachedGlowing; }
   @Override public boolean isCulledByMods() { return this.culledFrame == SpatialVisibilityCache.currentFrameId() && this.culledCached; }
   @Override public boolean isReadyForGpu() { return this.mode == Mode.RETAINED_GPU && !this.gpuSlices.isEmpty() && Aeterna.gpuRetained; }

   @Override
   protected void onDetached() {
      this.settledTick = -1L;
      if (this.mode == Mode.RETAINED_GPU) this.mode = Mode.DYNAMIC;
   }
}
