package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// /aeterna prof: feature prepare (models into buffers; instanced entity part walk + records happen here).
@Mixin(FeatureRenderDispatcher.class)
abstract class ProfFeaturePhasesMixin {
   @Inject(method = "prepareFrame", at = @At("HEAD"), require = 0)
   private void aeterna$rFeaturePrepareBegin(CallbackInfoReturnable<?> cir) { AeternaProfiler.phaseBegin(ProfPhases.R_FEATURE_PREPARE); }

   @Inject(method = "prepareFrame", at = @At("RETURN"), require = 0)
   private void aeterna$rFeaturePrepareEnd(CallbackInfoReturnable<?> cir) { AeternaProfiler.phaseEnd(ProfPhases.R_FEATURE_PREPARE); }
}
