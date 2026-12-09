package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.gpu.SodiumUniformPool;
import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// A level swap makes vanilla ask Sodium to reload() right after Sodium already built a renderer for the new level
// (LevelExtractor.allChanged inside setLevel, then invalidateCompiledGeometry on the next extract). A renderer built for this
// level at this render distance, that has not set up terrain once and saw no allChanged since it was built (options, resource
// reload), is identical to what reload() would build, so that reload is skipped.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class SodiumWorldSwapMixin {
   @Shadow
   private ClientLevel level;

   @Shadow
   private int renderDistance;

   @Unique
   private boolean aeterna$freshRenderer;

   @Unique
   private int aeterna$allChangedAtInit;

   @Inject(method = "initRenderer()V", at = @At("RETURN"), remap = false)
   private void aeterna$markFresh(CallbackInfo ci) {
      this.aeterna$freshRenderer = true;
      this.aeterna$allChangedAtInit = SodiumUniformPool.allChangedCalls;
   }

   @Inject(method = "setupTerrain", at = @At("HEAD"), remap = false)
   private void aeterna$markUsed(CallbackInfo ci) {
      this.aeterna$freshRenderer = false;
   }

   @Inject(method = "reload()V", at = @At("HEAD"), cancellable = true, remap = false)
   private void aeterna$skipRedundantReload(CallbackInfo ci) {
      if (!Aeterna.enabled) {
         return;
      }
      // reload() fired by LevelExtractor.setLevel -> allChanged() before Sodium's own setLevel hook runs
      if (SodiumUniformPool.isInLevelSwap()) {
         AeternaProfiler.event("sodium.reloadSkipped", "inLevelSwap", false);
         ci.cancel();
         return;
      }
      if (this.aeterna$freshRenderer
         && this.aeterna$allChangedAtInit == SodiumUniformPool.allChangedCalls
         && this.level != null
         && Minecraft.getInstance().options.getEffectiveRenderDistance() == this.renderDistance) {
         AeternaProfiler.event("sodium.reloadSkipped", "freshRenderer", false);
         ci.cancel();
      }
   }
}
