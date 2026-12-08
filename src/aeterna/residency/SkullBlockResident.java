package io.github.aeterna.residency;

import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import io.github.aeterna.*;
import io.github.aeterna.gpu.*;
import java.util.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.*;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

public final class SkullBlockResident extends BaseResident {
   public enum Mode { DYNAMIC, SETTLING, RETAINED_GPU, ANIMATED }

   public final SkullBlockEntity skull;
   public Mode mode = Mode.DYNAMIC;
   public @Nullable BlockState lastBlockState;
   public int lastLightCoords, cachedExtractEpoch;
   public @Nullable RenderType lastRenderType;
   public final VertexReplay.Hint hint = new VertexReplay.Hint();
   public long nextLightCheckTick;
   public @Nullable SkullBlockRenderState cachedExtractState;
   public @Nullable ResolvableProfile cachedOwnerProfile;

   public SkullBlockResident(SkullBlockEntity skull) {
      this.skull = skull;
      BlockPos pos = skull.getBlockPos();
      this.sectionKey = SectionPos.asLong(pos);
      this.minX = pos.getX(); this.minY = pos.getY(); this.minZ = pos.getZ();
      this.maxX = this.minX + 1.0; this.maxY = this.minY + 1.0; this.maxZ = this.minZ + 1.0;
   }

   public void invalidate() {
      detachCell();
      this.gpuSlices = Collections.emptyList();
      this.lastBlockState = null; this.lastRenderType = null;
      this.uploadedBuildId = this.cachedExtractEpoch = 0;
      this.mode = Mode.DYNAMIC;
      this.cachedExtractState = null; this.cachedOwnerProfile = null;
   }

   public boolean tryPromoteFromVertexEntry(
      RenderType renderType, PrimitiveTopology topology, VertexFormat format,
      int vertexCount, byte[] cameraRelativeBytes, double camX, double camY, double camZ
   ) {
      if (!Aeterna.gpuRetained || !ModCompat.shouldRetainSkullBlock(this.skull)) return false;
      GpuPassPhase phase = GpuPassPhase.classify(renderType, Minecraft.getInstance().gameRenderer.useImprovedTransparency());
      if (phase == null) { this.mode = Mode.ANIMATED; return false; }
      int ox = SectionPos.sectionToBlockCoord(SectionPos.x(this.sectionKey));
      int oy = SectionPos.sectionToBlockCoord(SectionPos.y(this.sectionKey));
      int oz = SectionPos.sectionToBlockCoord(SectionPos.z(this.sectionKey));
      byte[] localBytes = GpuRegionBatchManager.toRegionLocal(cameraRelativeBytes, format, vertexCount, camX, camY, camZ, ox, oy, oz);
      this.gpuSlices = List.of(new RegionDrawSlice(phase, renderType, topology, format, vertexCount, localBytes));
      this.mode = Mode.RETAINED_GPU;
      GpuRegionBatchManager.registerResident(this);
      return true;
   }

   @Override public boolean hasNameTag() { return false; }
   @Override public boolean isGlowing() { return false; }
   @Override public boolean isCulledByMods() { return false; }
   @Override public boolean isReadyForGpu() { return this.mode == Mode.RETAINED_GPU && !this.gpuSlices.isEmpty(); }
   @Override protected void onDetached() { if (this.mode == Mode.RETAINED_GPU) this.mode = Mode.DYNAMIC; }
}
