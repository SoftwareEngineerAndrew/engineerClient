package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: Sodium terrain setup (graph search, chunk culling, render lists) and terrain draws, wall clock.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class ProfSodiumPhasesMixin {
   @Inject(method = "setupTerrain", at = @At("HEAD"), require = 0, remap = false)
   private void aeterna$xTerrainSetupBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.X_TERRAIN_SETUP); }

   @Inject(method = "setupTerrain", at = @At("RETURN"), require = 0, remap = false)
   private void aeterna$xTerrainSetupEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.X_TERRAIN_SETUP); }

   @Inject(method = "drawChunkLayer", at = @At("HEAD"), require = 0, remap = false)
   private void aeterna$rTerrainDrawBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.R_TERRAIN_DRAW); }

   @Inject(method = "drawChunkLayer", at = @At("RETURN"), require = 0, remap = false)
   private void aeterna$rTerrainDrawEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.R_TERRAIN_DRAW); }
}
