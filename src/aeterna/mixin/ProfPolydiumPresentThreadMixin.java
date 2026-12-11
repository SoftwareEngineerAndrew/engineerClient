package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.DriverStats;
import io.github.aeterna.prof.GpuTimeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Polydium's present thread: its @WrapMethod on VulkanGpuSurface.present captures the present without running the original, so
// ProfVulkanSurfaceMixin never sees it. queuePresent is where every captured present lands (worker or inline); await is the
// render thread waiting for the worker (drain = await + a failure check). Applied only with Polydium (AeternaMixinPlugin).
@Pseudo
@Mixin(targets = "org.polyfrost.polydium.client.perf.PresentThread", remap = false)
abstract class ProfPolydiumPresentThreadMixin {
   // one present at a time: Polydium drains the worker before presenting inline, and hands off only after a drain
   @Unique
   private static long aeterna$presentStartNs;

   @Unique
   private static long aeterna$waitStartNs;

   // HEAD / RETURN without a CallbackInfoReturnable (no per-call allocation)
   @ModifyVariable(method = "queuePresent(Lorg/lwjgl/vulkan/VkQueue;JJI)I", at = @At("HEAD"), argsOnly = true, require = 0, remap = false)
   private static int aeterna$presentStart(int imageIndex) {
      aeterna$presentStartNs = DriverStats.on() ? System.nanoTime() : 0L;
      return imageIndex;
   }

   @ModifyReturnValue(method = "queuePresent(Lorg/lwjgl/vulkan/VkQueue;JJI)I", at = @At("RETURN"), require = 0, remap = false)
   private static int aeterna$presentEnd(int vkResult) {
      long t0 = aeterna$presentStartNs;
      if (t0 != 0L) {
         aeterna$presentStartNs = 0L;
         long t1 = System.nanoTime();
         long ns = t1 - t0;
         GpuTimeline.onPresent(t0, t1);
         if (DriverStats.onRenderThread()) {
            AeternaProfiler.recordPresentSubmitNs(ns);
         }
         DriverStats.onPolydiumPresent(ns, vkResult);
      }
      return vkResult;
   }

   @Inject(method = "await()V", at = @At("HEAD"), require = 0, remap = false)
   private static void aeterna$waitStart(CallbackInfo ci) {
      if (DriverStats.onRenderThread()) {
         aeterna$waitStartNs = DriverStats.on() ? System.nanoTime() : 0L;
      }
   }

   @Inject(method = "await()V", at = @At("RETURN"), require = 0, remap = false)
   private static void aeterna$waitEnd(CallbackInfo ci) {
      if (DriverStats.onRenderThread()) {
         long t0 = aeterna$waitStartNs;
         if (t0 != 0L) {
            aeterna$waitStartNs = 0L;
            long ns = System.nanoTime() - t0;
            AeternaProfiler.recordPresentWaitNs(ns);
            DriverStats.onPolydiumWait(ns);
         }
      }
   }
}
