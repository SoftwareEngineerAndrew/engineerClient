package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof world sub-phases inside worldSubmit (see ProfPhases). submitFeatures contains submitEntities.
@Mixin(LevelRenderer.class)
abstract class ProfWorldRenderPhasesMixin {
   @Inject(method = "submitFeatures", at = @At("HEAD"), require = 0)
   private void aeterna$rSubmitFeaturesBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_SUBMIT_FEATURES); }

   @Inject(method = "submitFeatures", at = @At("RETURN"), require = 0)
   private void aeterna$rSubmitFeaturesEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_SUBMIT_FEATURES); }

   @Inject(method = "submitEntities", at = @At("HEAD"), require = 0)
   private void aeterna$rSubmitEntitiesBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_SUBMIT_ENTITIES); }

   @Inject(method = "submitEntities", at = @At("RETURN"), require = 0)
   private void aeterna$rSubmitEntitiesEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_SUBMIT_ENTITIES); }
}
