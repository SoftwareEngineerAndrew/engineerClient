package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import org.jspecify.annotations.Nullable;

// Bound pipeline/textures/uniforms/index buffer shared across retained batch managers within one phase -> skip redundant rebinds.
public final class GpuPassState {
   private @Nullable CompiledRenderPipeline lastPipeline;
   private @Nullable Object lastRenderType;
   private @Nullable GpuBuffer lastIndexBuffer;
   private @Nullable IndexType lastIndexType;
   private @Nullable GpuBufferSlice lastDynamicSlice;
   private @Nullable GpuBufferSlice lastVertexSlice;
   // P09: slot 1 (per-instance stream). Vertex bindings survive setPipeline on both backends (26.3 javap: GlRenderPass only marks
   // vertexBufferDirty and rebinds from its stored array; VulkanRenderPass leaves command-buffer bindings alone), like slot 0.
   private @Nullable GpuBufferSlice lastInstanceSlice;
   public static long samplerBinds;
   public static long instanceBinds;
   public static long instanceBindsSkipped;
   // R1: slot-0 binds issued / skipped (same slice as the last bind)
   public static long vertexBinds;
   public static long vertexBindsSkipped;
   public static final String[] BIND_COUNTERS = {"vertexBinds", "vertexBindsSkipped", "instanceBinds", "instanceBindsSkipped", "samplerBinds", "slabBindSlices"};

   public static long[] bindCounters() {
      return new long[] {vertexBinds, vertexBindsSkipped, instanceBinds, instanceBindsSkipped, samplerBinds, GpuVertexSlabPool.residueSlices};
   }
   private @Nullable GpuTextureView lastSampler0View;
   private @Nullable GpuSampler lastSampler0Sampler;
   private @Nullable GpuTextureView lastSampler1View;
   private @Nullable GpuSampler lastSampler1Sampler;
   private @Nullable GpuTextureView lastSampler2View;
   private @Nullable GpuSampler lastSampler2Sampler;

   public void reset() {
      this.lastPipeline = null;
      this.lastRenderType = null;
      this.lastIndexBuffer = null;
      this.lastIndexType = null;
      this.lastDynamicSlice = null;
      this.lastVertexSlice = null;
      this.lastInstanceSlice = null;
      resetSamplers();
   }

   private void resetSamplers() {
      this.lastSampler0View = null;
      this.lastSampler0Sampler = null;
      this.lastSampler1View = null;
      this.lastSampler1Sampler = null;
      this.lastSampler2View = null;
      this.lastSampler2Sampler = null;
   }

   public void bindPipeline(RenderPass pass, CompiledRenderPipeline pipeline) {
      if (pipeline != this.lastPipeline) {
         pass.setPipeline(pipeline);
         this.lastPipeline = pipeline;
         // N12: texture bindings survive a pipeline change. FrontendRenderPass.setUniform stores every (name -> view+sampler) in its
         // uniforms map before looking at the pipeline, and setPipeline re-applies that map to the new pipeline (vanilla:
         // uniforms.forEach(this::setUniform); Polydium 1.4.37 MixinFrontendRenderPassUniforms: applyPipelineUniforms from the same
         // map). Forgetting them here only re-sent identical binds through setUniform every draw (HUB 15-21 us).
      }
   }

   // false: textures not resolved in this frame's prepare; skip the draw rather than look them up mid-pass
   public boolean bindTextures(RenderPass pass, Object renderTypeKey, RenderTypePrepareAccess access) {
      if (renderTypeKey != this.lastRenderType) {
         if (!access.aeterna$bindTextures(pass, GpuTextures.frame(), this)) {
            GpuTextures.missed++;
            return false;
         }
         this.lastRenderType = renderTypeKey;
      }
      return true;
   }

   public void bindSampler(RenderPass pass, String name, GpuTextureView view, GpuSampler sampler) {
      if ("Sampler0".equals(name)) {
         if (view == this.lastSampler0View && sampler == this.lastSampler0Sampler) {
            return;
         }
         this.lastSampler0View = view;
         this.lastSampler0Sampler = sampler;
      } else if ("Sampler1".equals(name)) {
         if (view == this.lastSampler1View && sampler == this.lastSampler1Sampler) {
            return;
         }
         this.lastSampler1View = view;
         this.lastSampler1Sampler = sampler;
      } else if ("Sampler2".equals(name)) {
         if (view == this.lastSampler2View && sampler == this.lastSampler2Sampler) {
            return;
         }
         this.lastSampler2View = view;
         this.lastSampler2Sampler = sampler;
      }
      samplerBinds++;
      pass.setUniform(name, view, sampler);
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

   /** Every slot-1 bind inside a phase goes through here (RetainedTextEngine, RetainedItemEngine, OverlayGpuBatchManager). */
   public void bindInstanceBuffer(RenderPass pass, GpuBufferSlice slice) {
      if (slice != this.lastInstanceSlice) {
         pass.setVertexBuffer(1, slice);
         this.lastInstanceSlice = slice;
         instanceBinds++;
      } else {
         instanceBindsSkipped++;
      }
   }

   public void bindVertexBuffer(RenderPass pass, GpuBufferSlice slice) {
      if (slice != this.lastVertexSlice) {
         pass.setVertexBuffer(0, slice);
         this.lastVertexSlice = slice;
         vertexBinds++;
      } else {
         vertexBindsSkipped++;
      }
   }
}
