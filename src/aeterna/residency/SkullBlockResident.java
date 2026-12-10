package io.github.aeterna.residency;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.GpuPassPhase;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRegionBatchManager.RegionCell;
import io.github.aeterna.gpu.RegionDrawSlice;
import io.github.aeterna.gpu.ResidentEntry;
import java.util.Collections;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

public final class SkullBlockResident implements ResidentEntry {
   public enum Mode {
      DYNAMIC,
      SETTLING,
      RETAINED_GPU,
      ANIMATED
   }

   public final SkullBlockEntity skull;
   public final long sectionKey;
   public final double minX;
   public final double minY;
   public final double minZ;
   public final double maxX;
   public final double maxY;
   public final double maxZ;

   public Mode mode = Mode.DYNAMIC;
   public @Nullable BlockState lastBlockState;
   public int lastLightCoords;
   public @Nullable RenderType lastRenderType;
   public final VertexReplay.Hint hint = new VertexReplay.Hint();
   public @Nullable RegionCell cell;
   private List<RegionDrawSlice> slices = Collections.emptyList();
   /**
    * @deprecated obsolete since skull light is event-driven (BlockEntityFilter light index): nothing reads it. Still written by
    * SpatialVisibilityCache.invalidateSection (owned by the entity-visibility rewrite); delete the field together with that write.
    */
   @Deprecated
   public long nextLightCheckTick;
   public int uploadedBuildId;
   public @Nullable SkullBlockRenderState cachedExtractState;
   public @Nullable ResolvableProfile cachedOwnerProfile;
   public int cachedExtractEpoch;
   // in BlockEntityFilter's resident list + per-section light index
   public boolean tracked;

   public SkullBlockResident(SkullBlockEntity skull) {
      this.skull = skull;
      BlockPos pos = skull.getBlockPos();
      this.sectionKey = SectionPos.asLong(pos);
      this.minX = pos.getX();
      this.minY = pos.getY();
      this.minZ = pos.getZ();
      this.maxX = pos.getX() + 1.0;
      this.maxY = pos.getY() + 1.0;
      this.maxZ = pos.getZ() + 1.0;
   }

   public void invalidate() {
      if (this.mode != Mode.DYNAMIC || this.cachedExtractState != null || this.cell != null) {
         BlockEntityFilter.bump(BlockEntityFilter.BUMP_INVALIDATE);
      }
      if (this.cell != null) {
         GpuRegionBatchManager.unregisterResident(this, this.cell);
         this.cell = null;
      }
      this.slices = Collections.emptyList();
      this.lastBlockState = null;
      this.lastRenderType = null;
      this.uploadedBuildId = 0;
      this.mode = Mode.DYNAMIC;
      this.cachedExtractState = null;
      this.cachedOwnerProfile = null;
      this.cachedExtractEpoch = 0;
   }

   public boolean tryPromoteFromVertexEntry(
      RenderType renderType,
      PrimitiveTopology topology,
      VertexFormat format,
      int vertexCount,
      byte[] cameraRelativeBytes,
      double camX,
      double camY,
      double camZ
   ) {
      // a cell draws until unregistered and only setRemoved unregisters: a removed skull must never get one
      if (this.skull.isRemoved() || !Aeterna.gpuRetained || !ModCompat.shouldRetainSkullBlock(this.skull)) {
         return false;
      }
      boolean useOit = Minecraft.getInstance().gameRenderer.useImprovedTransparency();
      GpuPassPhase phase = GpuPassPhase.classify(renderType, useOit);
      if (phase == null) {
         this.mode = Mode.ANIMATED;
         return false;
      }

      int ox = SectionPos.sectionToBlockCoord(SectionPos.x(this.sectionKey));
      int oy = SectionPos.sectionToBlockCoord(SectionPos.y(this.sectionKey));
      int oz = SectionPos.sectionToBlockCoord(SectionPos.z(this.sectionKey));
      byte[] localBytes = GpuRegionBatchManager.toRegionLocal(cameraRelativeBytes, format, vertexCount, camX, camY, camZ, ox, oy, oz);
      this.slices = List.of(new RegionDrawSlice(phase, renderType, topology, format, vertexCount, localBytes));
      this.mode = Mode.RETAINED_GPU;
      GpuRegionBatchManager.registerResident(this);
      BlockEntityFilter.bump(BlockEntityFilter.BUMP_PROMOTE);
      return true;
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
      return false;
   }

   @Override
   public boolean isGlowing() {
      return false;
   }

   @Override
   public boolean isCulledByMods() {
      return false;
   }

   @Override
   public boolean isReadyForGpu() {
      return this.mode == Mode.RETAINED_GPU && !this.slices.isEmpty();
   }

   @Override
   public List<RegionDrawSlice> gpuSlices() {
      return this.slices;
   }

   @Override
   public void attachCell(@Nullable RegionCell cell) {
      this.cell = cell;
      if (cell == null) {
         this.slices = Collections.emptyList();
         this.uploadedBuildId = 0;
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
