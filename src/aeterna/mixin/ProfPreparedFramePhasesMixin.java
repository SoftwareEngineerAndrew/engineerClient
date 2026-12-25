package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: feature execution per pass (entities, block entities, name tags; terrain is rTerrainDraw). Several methods
// feed one phase so the number does not depend on which transparency path (classic / OIT) the frame took; calls are
// sequential, so the phase sums them.
@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedFrame")
abstract class ProfPreparedFramePhasesMixin {
   @Inject(method = "executeSolid", at = @At("HEAD"), require = 0)
   private void aeterna$rExecSolidBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_EXEC_SOLID); }

   @Inject(method = "executeSolid", at = @At("RETURN"), require = 0)
   private void aeterna$rExecSolidEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_EXEC_SOLID); }

   @Inject(method = {"executeTranslucent", "executeTranslucentAfterTerrain", "executeOit"}, at = @At("HEAD"), require = 0)
   private void aeterna$rExecTranslucentBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_EXEC_TRANSLUCENT); }

   @Inject(method = {"executeTranslucent", "executeTranslucentAfterTerrain", "executeOit"}, at = @At("RETURN"), require = 0)
   private void aeterna$rExecTranslucentEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_EXEC_TRANSLUCENT); }

   @Inject(method = {"executeSeeThrough", "executeAlwaysOnTop"}, at = @At("HEAD"), require = 0)
   private void aeterna$rExecSeeThroughBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_EXEC_SEE_THROUGH); }

   @Inject(method = {"executeSeeThrough", "executeAlwaysOnTop"}, at = @At("RETURN"), require = 0)
   private void aeterna$rExecSeeThroughEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_EXEC_SEE_THROUGH); }

   @Inject(method = "executeOutline", at = @At("HEAD"), require = 0)
   private void aeterna$rExecOutlineBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_EXEC_OUTLINE); }

   @Inject(method = "executeOutline", at = @At("RETURN"), require = 0)
   private void aeterna$rExecOutlineEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_EXEC_OUTLINE); }
}
