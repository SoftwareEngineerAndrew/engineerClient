package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: every vanilla full renderer reload / level swap, with the call stack that caused it.
@Mixin(LevelExtractor.class)
abstract class ProfReloadEventsMixin {
   @Inject(method = "allChanged", at = @At("HEAD"), require = 0)
   private void aeterna$allChangedEvent(CallbackInfo ci) {
      AeternaProfiler.event("levelExtractor.allChanged", AeternaProfiler.renderDistanceDetail(), true);
   }

   @Inject(method = "setLevel", at = @At("HEAD"), require = 0)
   private void aeterna$setLevelEvent(net.minecraft.client.multiplayer.ClientLevel level, CallbackInfo ci) {
      AeternaProfiler.event("levelExtractor.setLevel", level == null ? "null" : level.dimension().toString(), false);
   }
}
