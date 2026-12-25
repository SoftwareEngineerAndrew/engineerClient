package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof world sub-phases (wall clock, inclusive; see ProfPhases). require = 0: a renamed target only loses its phase
// (summary "phaseHooksSeen" shows which fired).
@Mixin(LevelExtractor.class)
abstract class ProfWorldExtractPhasesMixin {
   @Inject(method = "extractVisibleEntities", at = @At("HEAD"), require = 0)
   private void aeterna$xEntitiesBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.X_ENTITIES); }

   @Inject(method = "extractVisibleEntities", at = @At("RETURN"), require = 0)
   private void aeterna$xEntitiesEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.X_ENTITIES); }

   @Inject(method = "extractVisibleBlockEntities", at = @At("HEAD"), require = 0)
   private void aeterna$xBlockEntitiesBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.X_BLOCK_ENTITIES); }

   @Inject(method = "extractVisibleBlockEntities", at = @At("RETURN"), require = 0)
   private void aeterna$xBlockEntitiesEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.X_BLOCK_ENTITIES); }
}
