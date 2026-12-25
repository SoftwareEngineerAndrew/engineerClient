package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import net.minecraft.client.particle.ParticleEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: particle extract on the render thread (Polydium may defer it; phaseBegin ignores other threads).
@Mixin(ParticleEngine.class)
abstract class ProfParticlePhasesMixin {
   @Inject(method = "extract", at = @At("HEAD"), require = 0)
   private void aeterna$xParticlesBegin(CallbackInfo ci) { AeternaProfiler.phaseBegin(ProfPhases.X_PARTICLES); }

   @Inject(method = "extract", at = @At("RETURN"), require = 0)
   private void aeterna$xParticlesEnd(CallbackInfo ci) { AeternaProfiler.phaseEnd(ProfPhases.X_PARTICLES); }
}
