package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import org.jspecify.annotations.Nullable;

/**
 * Tracks active GPU render-pass bindings across all retained batch managers within a single phase
 * so consecutive managers skip redundant pipeline, texture, uniform, and index-buffer re-binds.
 */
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
         // Switching pipelines invalidates descriptor/texture bindings in the pass, so force a re-bind.
         this.lastRenderType = null;
      }
   }

   public void bindTextures(RenderPass pass, Object renderTypeKey, RenderTypePrepareAccess access) {
      if (renderTypeKey != this.lastRenderType) {
         access.aeterna$bindTextures(pass);
         this.lastRenderType = renderTypeKey;
      }
   }

   public void bindDynamicTransforms(RenderPass pass, GpuBufferSlice slice) {
      // GpuBufferSlice is an immutable record; reused per-cell/per-hologram slices share the same
      // instance while fresh writeTransform calls return distinct instances, so reference check is safe.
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
