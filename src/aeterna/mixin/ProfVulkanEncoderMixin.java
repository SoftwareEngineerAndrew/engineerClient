package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.DriverStats;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// submit() = endCommandBuffer + Submission.close (vkQueueSubmit2) + awaitSubmitCompletion(current-2) + pool reset.
// The await is nested inside submit, so submit time is recorded exclusive of it (it used to be counted twice:
// once as "wait", once inside "submit"); the inclusive figure stays in DriverStats for comparison with old profiles.
@Mixin(VulkanCommandEncoder.class)
abstract class ProfVulkanEncoderMixin {
   @Unique
   private long aeterna$profWaitStartNs;

   @Unique
   private long aeterna$profSubmitStartNs;

   @Unique
   private long aeterna$semWaitStartNs;

   @Unique
   private boolean aeterna$semWaitCalled;

   // HEAD / RETURN without a CallbackInfoReturnable so fast awaitSubmitCompletion checks allocate nothing.
   @ModifyVariable(method = "awaitSubmitCompletion", at = @At("HEAD"), argsOnly = true, ordinal = 0)
   private long aeterna$profWaitStart(long submitIndex) {
      this.aeterna$profWaitStartNs = DriverStats.on() ? System.nanoTime() : 0L;
      this.aeterna$semWaitCalled = false;
      return submitIndex;
   }

   @ModifyReturnValue(method = "awaitSubmitCompletion", at = @At("RETURN"))
   private boolean aeterna$profWaitEnd(boolean completed) {
      if (this.aeterna$profWaitStartNs != 0L) {
         long ns = System.nanoTime() - this.aeterna$profWaitStartNs;
         DriverStats.onAwait(ns, this.aeterna$semWaitCalled);
         AeternaProfiler.recordPresentWaitNs(ns);
         this.aeterna$profWaitStartNs = 0L;
      }
      return completed;
   }

   // The real driver wait. submit() closes submit N, opens N+1, then awaits currentSubmitIndex - 2 = N-1: the previous submit, so
   // one stays in flight (javap 26.3). Reached only when the GPU hasn't finished N-1; else completedSubmitIndex returns early.
   @Inject(
      method = "awaitSubmitCompletion",
      at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK12;vkWaitSemaphores(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSemaphoreWaitInfo;J)I")
   )
   private void aeterna$semWaitStart(long submitIndex, long timeoutNs, CallbackInfoReturnable<Boolean> cir) {
      this.aeterna$semWaitStartNs = this.aeterna$profWaitStartNs != 0L ? System.nanoTime() : 0L;
      this.aeterna$semWaitCalled = true;
   }

   @Inject(
      method = "awaitSubmitCompletion",
      at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/VK12;vkWaitSemaphores(Lorg/lwjgl/vulkan/VkDevice;Lorg/lwjgl/vulkan/VkSemaphoreWaitInfo;J)I", shift = At.Shift.AFTER)
   )
   private void aeterna$semWaitEnd(long submitIndex, long timeoutNs, CallbackInfoReturnable<Boolean> cir) {
      if (this.aeterna$semWaitStartNs != 0L) {
         DriverStats.onSemaphoreWait(System.nanoTime() - this.aeterna$semWaitStartNs);
         this.aeterna$semWaitStartNs = 0L;
      }
   }

   @Inject(method = "submit", at = @At("HEAD"))
   private void aeterna$profSubmitStart(CallbackInfo ci) {
      if (DriverStats.on()) {
         this.aeterna$profSubmitStartNs = System.nanoTime();
         DriverStats.onEncoderSubmitBegin();
      } else {
         this.aeterna$profSubmitStartNs = 0L;
      }
   }

   @Inject(method = "submit", at = @At("RETURN"))
   private void aeterna$profSubmitEnd(CallbackInfo ci) {
      if (this.aeterna$profSubmitStartNs != 0L) {
         long excl = DriverStats.onEncoderSubmitEnd(System.nanoTime() - this.aeterna$profSubmitStartNs);
         AeternaProfiler.recordQueueSubmitNs(excl);
         this.aeterna$profSubmitStartNs = 0L;
      }
   }
}
