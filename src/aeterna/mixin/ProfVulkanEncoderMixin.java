package io.github.aeterna.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import io.github.aeterna.prof.AeternaProfiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VulkanCommandEncoder.class)
abstract class ProfVulkanEncoderMixin {
   @Unique
   private long aeterna$profWaitStartNs;

   @Unique
   private long aeterna$profSubmitStartNs;

   @Inject(method = "awaitSubmitCompletion", at = @At("HEAD"))
   private void aeterna$profWaitStart(long submitIndex, long timeoutNs, CallbackInfoReturnable<Boolean> cir) {
      this.aeterna$profWaitStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(method = "awaitSubmitCompletion", at = @At("RETURN"))
   private void aeterna$profWaitEnd(long submitIndex, long timeoutNs, CallbackInfoReturnable<Boolean> cir) {
      if (this.aeterna$profWaitStartNs != 0L) {
         AeternaProfiler.recordPresentWaitNs(System.nanoTime() - this.aeterna$profWaitStartNs);
         this.aeterna$profWaitStartNs = 0L;
      }
   }

   @Inject(method = "submit", at = @At("HEAD"))
   private void aeterna$profSubmitStart(CallbackInfo ci) {
      this.aeterna$profSubmitStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(method = "submit", at = @At("RETURN"))
   private void aeterna$profSubmitEnd(CallbackInfo ci) {
      if (this.aeterna$profSubmitStartNs != 0L) {
         AeternaProfiler.recordQueueSubmitNs(System.nanoTime() - this.aeterna$profSubmitStartNs);
         this.aeterna$profSubmitStartNs = 0L;
      }
   }
}
