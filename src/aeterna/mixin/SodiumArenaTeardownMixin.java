package io.github.aeterna.mixin;

import io.github.aeterna.gpu.SodiumRendererPool;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Marks the window in which a renderer's arena buffers die with it (RenderRegionManager.delete, once per renderer): only
// buffers closed inside it are pooled; Sodium's own arena shrinking during play still closes them.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager", remap = false)
abstract class SodiumArenaTeardownMixin {
   @Inject(method = "delete()V", at = @At("HEAD"), remap = false)
   private void aeterna$beginTeardown(CallbackInfo ci) {
      SodiumRendererPool.beginTeardown();
   }

   @Inject(method = "delete()V", at = @At("RETURN"), remap = false)
   private void aeterna$endTeardown(CallbackInfo ci) {
      SodiumRendererPool.endTeardown();
   }
}
