package io.github.aeterna.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanQueue;
import io.github.aeterna.prof.DriverStats;
import io.github.aeterna.prof.GpuTimeline;
import it.unimi.dsi.fastutil.objects.ReferenceArrayList;
import org.lwjgl.vulkan.VkCommandBuffer;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// One Submission per vkQueueSubmit2 (VulkanQueue.beginSubmit -> close). Counts what each submit carries and times the driver
// call alone, so "submit got slower" can be split into "we submit more/bigger" vs "the driver call itself got slower".
@Mixin(VulkanQueue.Submission.class)
abstract class ProfVulkanSubmissionMixin {
   @Shadow @Final private ReferenceArrayList<?> stages;

   @Unique private int aeterna$cmdBufs;
   @Unique private int aeterna$waitOps;
   @Unique private int aeterna$signalOps;
   @Unique private long aeterna$driverStartNs;
   // value this submission signals on the encoder's submit timeline semaphore = the frame's submit index (GpuTimeline); -1 = none
   @Unique private long aeterna$frameIndex = -1L;

   @Inject(method = "executeCommands", at = @At("HEAD"))
   private void aeterna$countCmdBuf(VkCommandBuffer buffer, CallbackInfo ci) {
      this.aeterna$cmdBufs++;
   }

   @Inject(method = "waitSemaphore", at = @At("HEAD"))
   private void aeterna$countWait(long semaphore, long value, long stageMask, CallbackInfo ci) {
      this.aeterna$waitOps++;
   }

   @Inject(method = "signalSemaphore", at = @At("HEAD"))
   private void aeterna$countSignal(long semaphore, long value, long stageMask, CallbackInfo ci) {
      this.aeterna$signalOps++;
      if (semaphore == GpuTimeline.submitSemaphore()) {
         this.aeterna$frameIndex = value;
      }
   }

   @Inject(
      method = "close",
      at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/KHRSynchronization2;vkQueueSubmit2KHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I")
   )
   private void aeterna$driverSubmitStart(CallbackInfo ci) {
      this.aeterna$driverStartNs = DriverStats.on() ? System.nanoTime() : 0L;
   }

   @Inject(
      method = "close",
      at = @At(value = "INVOKE", target = "Lorg/lwjgl/vulkan/KHRSynchronization2;vkQueueSubmit2KHR(Lorg/lwjgl/vulkan/VkQueue;Lorg/lwjgl/vulkan/VkSubmitInfo2$Buffer;J)I", shift = At.Shift.AFTER)
   )
   private void aeterna$driverSubmitEnd(CallbackInfo ci) {
      if (this.aeterna$driverStartNs != 0L) {
         long end = System.nanoTime();
         if (this.aeterna$frameIndex >= 0L) {
            GpuTimeline.onQueueSubmit(this.aeterna$frameIndex, this.aeterna$driverStartNs, end, !DriverStats.onRenderThread());
         }
         DriverStats.onQueueSubmit(end - this.aeterna$driverStartNs, this.stages.size(), this.aeterna$cmdBufs, this.aeterna$waitOps, this.aeterna$signalOps);
         this.aeterna$driverStartNs = 0L;
      }
   }
}
