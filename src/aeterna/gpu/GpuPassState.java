package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.*;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.*;
import com.mojang.renderpearl.api.textures.*;
import org.jspecify.annotations.Nullable;

// Deduplicates pipeline/texture/uniform/index/vertex binds across retained managers within a phase.
public final class GpuPassState {
   private @Nullable CompiledRenderPipeline lastPipeline;
   private @Nullable Object lastRenderType;
   private @Nullable GpuBuffer lastIndexBuffer;
   private @Nullable IndexType lastIndexType;
   private @Nullable GpuBufferSlice lastDynamicSlice, lastVertexSlice;
   private @Nullable GpuTextureView lastSampler0View, lastSampler1View, lastSampler2View;
   private @Nullable GpuSampler lastSampler0Sampler, lastSampler1Sampler, lastSampler2Sampler;

   public void reset() {
      this.lastPipeline = null; this.lastRenderType = null;
      this.lastIndexBuffer = null; this.lastIndexType = null;
      this.lastDynamicSlice = this.lastVertexSlice = null;
      resetSamplers();
   }

   private void resetSamplers() {
      this.lastSampler0View = this.lastSampler1View = this.lastSampler2View = null;
      this.lastSampler0Sampler = this.lastSampler1Sampler = this.lastSampler2Sampler = null;
   }

   public void bindPipeline(RenderPass pass, CompiledRenderPipeline pipeline) {
      if (pipeline != this.lastPipeline) {
         pass.setPipeline(pipeline);
         this.lastPipeline = pipeline;
         this.lastRenderType = null;
         resetSamplers();
      }
   }

   public boolean bindTextures(RenderPass pass, Object renderTypeKey, RenderTypePrepareAccess access) {
      if (renderTypeKey != this.lastRenderType) {
         if (!access.aeterna$bindTextures(pass, GpuTextures.frame(), this)) { GpuTextures.missed++; return false; }
         this.lastRenderType = renderTypeKey;
      }
      return true;
   }

   public void bindSampler(RenderPass pass, String name, GpuTextureView view, GpuSampler sampler) {
      if ("Sampler0".equals(name)) {
         if (view == this.lastSampler0View && sampler == this.lastSampler0Sampler) return;
         this.lastSampler0View = view; this.lastSampler0Sampler = sampler;
      } else if ("Sampler1".equals(name)) {
         if (view == this.lastSampler1View && sampler == this.lastSampler1Sampler) return;
         this.lastSampler1View = view; this.lastSampler1Sampler = sampler;
      } else if ("Sampler2".equals(name)) {
         if (view == this.lastSampler2View && sampler == this.lastSampler2Sampler) return;
         this.lastSampler2View = view; this.lastSampler2Sampler = sampler;
      }
      pass.setUniform(name, view, sampler);
   }

   public void bindDynamicTransforms(RenderPass pass, GpuBufferSlice slice) {
      if (slice != this.lastDynamicSlice) { pass.setUniform("DynamicTransforms", slice); this.lastDynamicSlice = slice; }
   }

   public void bindIndexBuffer(RenderPass pass, GpuBuffer buffer, IndexType type) {
      if (buffer != this.lastIndexBuffer || type != this.lastIndexType) {
         pass.setIndexBuffer(buffer, type); this.lastIndexBuffer = buffer; this.lastIndexType = type;
      }
   }

   public void bindVertexBuffer(RenderPass pass, GpuBufferSlice slice) {
      if (slice != this.lastVertexSlice) { pass.setVertexBuffer(0, slice); this.lastVertexSlice = slice; }
   }
}
