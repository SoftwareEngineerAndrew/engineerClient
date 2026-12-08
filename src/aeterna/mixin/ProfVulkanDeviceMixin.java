package io.github.aeterna.mixin;

import com.mojang.renderpearl.backend.vulkan.VulkanDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuBuffer;
import io.github.aeterna.prof.AeternaProfiler;
import java.util.function.Supplier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(VulkanDevice.class)
abstract class ProfVulkanDeviceMixin {
   @Unique
   private long aeterna$profBufStartNs;

   @Inject(
      method = "createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/renderpearl/backend/vulkan/VulkanGpuBuffer;",
      at = @At("HEAD")
   )
   private void aeterna$profCreateBufStart(Supplier<String> label, int usage, long size, CallbackInfoReturnable<VulkanGpuBuffer> cir) {
      this.aeterna$profBufStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(
      method = "createBuffer(Ljava/util/function/Supplier;IJ)Lcom/mojang/renderpearl/backend/vulkan/VulkanGpuBuffer;",
      at = @At("RETURN")
   )
   private void aeterna$profCreateBufEnd(Supplier<String> label, int usage, long size, CallbackInfoReturnable<VulkanGpuBuffer> cir) {
      if (this.aeterna$profBufStartNs != 0L) {
         String lbl = null;
         if (label != null) {
            try {
               lbl = label.get();
            } catch (Throwable ignored) {
            }
         }
         AeternaProfiler.recordVmaCreate(System.nanoTime() - this.aeterna$profBufStartNs, size, lbl);
         this.aeterna$profBufStartNs = 0L;
      }
   }

   @Inject(method = "close", at = @At("HEAD"))
   private void aeterna$profDeviceClose(CallbackInfo ci) {
      io.github.aeterna.gpu.GpuRetainedPool.closeAll();
      AeternaProfiler.onDeviceClose();
   }
}
