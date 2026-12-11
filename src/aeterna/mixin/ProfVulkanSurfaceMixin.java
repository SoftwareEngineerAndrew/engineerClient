package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.device.GpuSurface;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.backend.api.CommandEncoderBackend;
import com.mojang.renderpearl.backend.vulkan.VulkanGpuSurface;
import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.DriverStats;
import it.unimi.dsi.fastutil.longs.LongList;
import java.util.Set;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(VulkanGpuSurface.class)
abstract class ProfVulkanSurfaceMixin {
   @Shadow @Final private LongList swapchainImages;
   @Shadow @Final private Set<GpuSurface.PresentMode> supportedPresentModes;
   @Shadow private boolean swapchainSuboptimal;
   @Shadow private boolean swapchainOutOfDate;
   @Shadow private int swapchainWidth;
   @Shadow private int swapchainHeight;

   @Unique
   private long aeterna$profAcquireStartNs;

   @Unique
   private long aeterna$profBlitStartNs;

   @Unique
   private long aeterna$profPresentStartNs;

   @Unique
   private long aeterna$configureStartNs;

   @Unique
   private String aeterna$configureReason = "initial";

   @Inject(method = "acquireNextTexture", at = @At("HEAD"))
   private void aeterna$profAcquireStart(CallbackInfo ci) {
      this.aeterna$profAcquireStartNs = DriverStats.on() ? System.nanoTime() : 0L;
   }

   @Inject(method = "acquireNextTexture", at = @At("RETURN"))
   private void aeterna$profAcquireEnd(CallbackInfo ci) {
      if (this.aeterna$profAcquireStartNs != 0L) {
         long ns = System.nanoTime() - this.aeterna$profAcquireStartNs;
         AeternaProfiler.recordAcquireNs(ns);
         DriverStats.onAcquire(ns);
         this.aeterna$profAcquireStartNs = 0L;
      }
   }

   @Inject(method = "blitFromTexture", at = @At("HEAD"))
   private void aeterna$profBlitStart(CommandEncoderBackend encoder, GpuTextureView view, CallbackInfo ci) {
      this.aeterna$profBlitStartNs = DriverStats.on() ? System.nanoTime() : 0L;
   }

   @Inject(method = "blitFromTexture", at = @At("RETURN"))
   private void aeterna$profBlitEnd(CommandEncoderBackend encoder, GpuTextureView view, CallbackInfo ci) {
      if (this.aeterna$profBlitStartNs != 0L) {
         long ns = System.nanoTime() - this.aeterna$profBlitStartNs;
         AeternaProfiler.recordBlitNs(ns);
         DriverStats.onBlit(ns);
         this.aeterna$profBlitStartNs = 0L;
      }
   }

   @Inject(method = "present", at = @At("HEAD"))
   private void aeterna$profPresentStart(CallbackInfo ci) {
      this.aeterna$profPresentStartNs = DriverStats.on() ? System.nanoTime() : 0L;
   }

   @Inject(method = "present", at = @At("RETURN"))
   private void aeterna$profPresentEnd(CallbackInfo ci) {
      if (this.aeterna$profPresentStartNs != 0L) {
         long t1 = System.nanoTime();
         long ns = t1 - this.aeterna$profPresentStartNs;
         io.github.aeterna.prof.GpuTimeline.onPresent(this.aeterna$profPresentStartNs, t1);
         AeternaProfiler.recordPresentSubmitNs(ns);
         DriverStats.onPresent(ns, this.swapchainSuboptimal, this.swapchainOutOfDate);
         this.aeterna$profPresentStartNs = 0L;
      }
   }

   // Swapchain (re)creation is rare: always recorded and logged, profiler on or off. Reason read before configure clears the flags.
   @Inject(method = "configure", at = @At("HEAD"))
   private void aeterna$configureStart(GpuSurface.Configuration config, CallbackInfo ci) {
      this.aeterna$configureStartNs = System.nanoTime();
      String reason;
      if (this.swapchainOutOfDate) {
         reason = "outOfDate";
      } else if (this.swapchainSuboptimal) {
         reason = "suboptimal";
      } else if (this.swapchainWidth == 0 && this.swapchainHeight == 0) {
         reason = "initial";
      } else if (config.width() != this.swapchainWidth || config.height() != this.swapchainHeight) {
         reason = "resize";
      } else if (!config.presentMode().name().equals(DriverStats.presentMode)) {
         reason = "presentMode";
      } else {
         reason = "other";
      }
      this.aeterna$configureReason = reason;
   }

   @Inject(method = "configure", at = @At("RETURN"))
   private void aeterna$configureEnd(GpuSurface.Configuration config, CallbackInfo ci) {
      DriverStats.onSwapchainConfigured(
         this.aeterna$configureReason, config.presentMode().name(), this.swapchainImages.size(), config.width(), config.height(),
         System.nanoTime() - this.aeterna$configureStartNs, String.valueOf(this.supportedPresentModes)
      );
   }
}
