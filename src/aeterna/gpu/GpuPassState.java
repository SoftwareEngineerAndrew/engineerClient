package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import org.jspecify.annotations.Nullable;

// Bound pipeline/textures/uniforms/index buffer shared across retained batch managers within one phase -> skip redundant rebinds.
public final class GpuPassState {
   private @Nullable CompiledRenderPipeline lastPipeline;
   private @Nullable Object lastRenderType;
   private @Nullable GpuBuffer lastIndexBuffer;
   private @Nullable IndexType lastIndexType;
   private @Nullable GpuBufferSlice lastDynamicSlice;
   private @Nullable GpuBufferSlice lastVertexSlice;

   public void reset() {
      this.lastPipeline = null;
      this.lastRenderType = null;
      this.lastIndexBuffer = null;
      this.lastIndexType = null;
      this.lastDynamicSlice = null;
      this.lastVertexSlice = null;
   }

   public void bindPipeline(RenderPass pass, CompiledRenderPipeline pipeline) {
      if (pipeline != this.lastPipeline) {
         pass.setPipeline(pipeline);
         this.lastPipeline = pipeline;
         // New pipeline invalidates pass's descriptor/texture bindings -> force rebind.
         this.lastRenderType = null;
      }
   }

   // false: textures not resolved in this frame's prepare; skip the draw rather than look them up mid-pass
   public boolean bindTextures(RenderPass pass, Object renderTypeKey, RenderTypePrepareAccess access) {
      if (renderTypeKey != this.lastRenderType) {
         if (!access.aeterna$bindTextures(pass, GpuTextures.frame())) {
            GpuTextures.missed++;
            return false;
         }
         this.lastRenderType = renderTypeKey;
      }
      return true;
   }

   public void bindDynamicTransforms(RenderPass pass, GpuBufferSlice slice) {
      // GpuBufferSlice = immutable record; reused per cell/hologram, fresh writeTransform returns new instance -> identity check safe.
      if (slice != this.lastDynamicSlice) {
         pass.setUniform("DynamicTransforms", slice);
         this.lastDynamicSlice = slice;
      }
   }

   public void bindIndexBuffer(RenderPass pass, GpuBuffer buffer, IndexType type) {
      if (buffer != this.lastIndexBuffer || type != this.lastIndexType) {
         pass.setIndexBuffer(buffer, type);
         this.lastIndexBuffer = buffer;
         this.lastIndexType = type;
      }
   }

   public void bindVertexBuffer(RenderPass pass, GpuBufferSlice slice) {
      if (slice != this.lastVertexSlice) {
         pass.setVertexBuffer(0, slice);
         this.lastVertexSlice = slice;
      }
   }
}
