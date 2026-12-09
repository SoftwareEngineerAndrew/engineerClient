package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: Sodium chunk-renderer rebuilds (each recreates the 3 indirect ring buffers + arenas: the recurring
// 3-then-6 buffer, 13-27 MB allocation spike frames). reload() may still be cancelled by SodiumWorldSwapMixin;
// initRenderer() is the rebuild that actually happens.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class ProfSodiumReloadMixin {
   @Inject(method = "reload()V", at = @At("HEAD"), require = 0, remap = false)
   private void aeterna$reloadEvent(CallbackInfo ci) {
      AeternaProfiler.event("sodium.reload", AeternaProfiler.renderDistanceDetail(), true);
   }

   @Inject(method = "initRenderer()V", at = @At("HEAD"), require = 0, remap = false)
   private void aeterna$initRendererEvent(CallbackInfo ci) {
      AeternaProfiler.event("sodium.initRenderer", AeternaProfiler.renderDistanceDetail(), true);
   }
}
