package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.IndexType;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendRenderPass;
import io.github.aeterna.prof.AeternaProfiler;
import java.nio.IntBuffer;
import java.util.Collection;
import org.lwjgl.PointerBuffer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(FrontendRenderPass.class)
abstract class ProfFrontendPassMixin {
   @Inject(method = "setPipeline", at = @At("HEAD"))
   private void aeterna$profSetPipeline(CompiledRenderPipeline pipeline, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onSetPipeline();
      }
   }

   @Inject(
      method = "setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Lcom/mojang/renderpearl/api/textures/GpuSampler;)V",
      at = @At("HEAD")
   )
   private void aeterna$profSetTexUniform(String name, GpuTextureView view, GpuSampler sampler, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onSetUniform(true);
      }
   }

   @Inject(
      method = "setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;)V",
      at = @At("HEAD")
   )
   private void aeterna$profSetBufSliceUniform(String name, GpuBufferSlice slice, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onSetUniform(false);
      }
   }

   @Inject(
      method = "setUniform(Ljava/lang/String;Lcom/mojang/renderpearl/api/buffers/GpuBuffer;)V",
      at = @At("HEAD")
   )
   private void aeterna$profSetBufUniform(String name, GpuBuffer buffer, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onSetUniform(false);
      }
   }

   @Inject(method = "enableScissor", at = @At("HEAD"))
   private void aeterna$profScissor(int x, int y, int w, int h, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onScissorChange();
      }
   }

   @Inject(method = "draw", at = @At("HEAD"))
   private void aeterna$profDraw(int vertexCount, int instanceCount, int firstVertex, int firstInstance, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onDraw(vertexCount, instanceCount);
      }
   }

   @Inject(method = "drawIndexed", at = @At("HEAD"))
   private void aeterna$profDrawIndexed(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onDrawIndexed(indexCount, instanceCount);
      }
   }

   @Inject(method = "multiDraw(Ljava/nio/IntBuffer;III)V", at = @At("HEAD"))
   private void aeterna$profMultiDraw1(IntBuffer buf, int drawCount, int stride, int instanceCount, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onMultiDraw(drawCount);
      }
   }

   @Inject(method = "multiDraw(Ljava/nio/IntBuffer;Ljava/nio/IntBuffer;I)V", at = @At("HEAD"))
   private void aeterna$profMultiDraw2(IntBuffer firsts, IntBuffer counts, int drawCount, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onMultiDraw(drawCount);
      }
   }

   @Inject(method = "multiDrawIndexed(Ljava/nio/IntBuffer;III)V", at = @At("HEAD"))
   private void aeterna$profMultiDrawIndexed1(IntBuffer buf, int drawCount, int stride, int instanceCount, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onMultiDraw(drawCount);
      }
   }

   @Inject(method = "multiDrawIndexed(Lorg/lwjgl/PointerBuffer;Ljava/nio/IntBuffer;Ljava/nio/IntBuffer;I)V", at = @At("HEAD"))
   private void aeterna$profMultiDrawIndexed2(PointerBuffer offsets, IntBuffer counts, IntBuffer baseVertices, int drawCount, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onMultiDraw(drawCount);
      }
   }

   @Inject(method = "drawIndirect", at = @At("HEAD"))
   private void aeterna$profDrawIndirect(GpuBufferSlice buf, int drawCount, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onIndirectDraw(drawCount);
      }
   }

   @Inject(method = "drawIndexedIndirect", at = @At("HEAD"))
   private void aeterna$profDrawIndexedIndirect(GpuBufferSlice buf, int drawCount, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onIndirectDraw(drawCount);
      }
   }

   @Inject(method = "drawMultipleIndexed", at = @At("HEAD"))
   private void aeterna$profDrawMultipleIndexed(
      Collection<?> draws, GpuBuffer indexBuffer, IndexType indexType, Collection<String> dynamicUniforms, Object userData, CallbackInfo ci
   ) {
      if (AeternaProfiler.active && draws != null) {
         AeternaProfiler.onMultiDraw(draws.size());
      }
   }

   @Inject(method = "close", at = @At("HEAD"))
   private void aeterna$profClosePass(CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onRenderPassEnd((RenderPass)(Object)this);
      }
   }
}
