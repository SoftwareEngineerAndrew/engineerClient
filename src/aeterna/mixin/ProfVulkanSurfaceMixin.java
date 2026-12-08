package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import io.github.aeterna.prof.AeternaProfiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VulkanGpuSurface.class)
abstract class ProfVulkanSurfaceMixin {
   @Unique
   private long aeterna$profAcquireStartNs;

   @Unique
   private long aeterna$profBlitStartNs;

   @Unique
   private long aeterna$profPresentStartNs;

   @Inject(method = "acquireNextTexture", at = @At("HEAD"))
   private void aeterna$profAcquireStart(CallbackInfo ci) {
      this.aeterna$profAcquireStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(method = "acquireNextTexture", at = @At("RETURN"))
   private void aeterna$profAcquireEnd(CallbackInfo ci) {
      if (this.aeterna$profAcquireStartNs != 0L) {
         AeternaProfiler.recordAcquireNs(System.nanoTime() - this.aeterna$profAcquireStartNs);
         this.aeterna$profAcquireStartNs = 0L;
      }
   }

   @Inject(method = "blitFromTexture", at = @At("HEAD"))
   private void aeterna$profBlitStart(CommandEncoderBackend encoder, GpuTextureView view, CallbackInfo ci) {
      this.aeterna$profBlitStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(method = "blitFromTexture", at = @At("RETURN"))
   private void aeterna$profBlitEnd(CommandEncoderBackend encoder, GpuTextureView view, CallbackInfo ci) {
      if (this.aeterna$profBlitStartNs != 0L) {
         AeternaProfiler.recordBlitNs(System.nanoTime() - this.aeterna$profBlitStartNs);
         this.aeterna$profBlitStartNs = 0L;
      }
   }

   @Inject(method = "present", at = @At("HEAD"))
   private void aeterna$profPresentStart(CallbackInfo ci) {
      this.aeterna$profPresentStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(method = "present", at = @At("RETURN"))
   private void aeterna$profPresentEnd(CallbackInfo ci) {
      if (this.aeterna$profPresentStartNs != 0L) {
         AeternaProfiler.recordPresentSubmitNs(System.nanoTime() - this.aeterna$profPresentStartNs);
         this.aeterna$profPresentStartNs = 0L;
      }
   }
}
