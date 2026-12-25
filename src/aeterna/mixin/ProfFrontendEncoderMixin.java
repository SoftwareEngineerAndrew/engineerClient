package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import io.github.aeterna.prof.AeternaProfiler;
import java.nio.ByteBuffer;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FrontendCommandEncoder.class)
abstract class ProfFrontendEncoderMixin {
   @Inject(
      method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
      at = @At("RETURN")
   )
   private void aeterna$profBeginPass(RenderPassDescriptor descriptor, CallbackInfoReturnable<RenderPass> cir) {
      if (!AeternaProfiler.active) {
         return;
      }
      RenderPass pass = cir.getReturnValue();
      if (pass != null) {
         Supplier<String> sup = descriptor.label();
         String label = sup != null ? sup.get() : null;
         AeternaProfiler.onRenderPassBegin(pass, label);
      }
   }

   @Inject(method = "writeToBuffer", at = @At("HEAD"))
   private void aeterna$profWriteToBuffer(GpuBufferSlice slice, ByteBuffer data, CallbackInfo ci) {
      if (AeternaProfiler.active && data != null) {
         AeternaProfiler.recordStagingUpload(data.remaining());
      }
   }

   @Inject(method = "copyToBuffer", at = @At("HEAD"))
   private void aeterna$profCopyToBuffer(GpuBufferSlice src, GpuBufferSlice dst, CallbackInfo ci) {
      if (AeternaProfiler.active && src != null) {
         AeternaProfiler.recordStagingUpload(src.length());
      }
   }

   @Inject(method = "submit", at = @At("RETURN"))
   private void aeterna$profSubmit(CallbackInfo ci) {
      if (AeternaProfiler.active) {
         AeternaProfiler.onSubmit();
      }
   }
}
