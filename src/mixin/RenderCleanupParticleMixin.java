package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ParticleEngine.class)
public class RenderCleanupParticleMixin {

    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void ec$skipParticleBeforeAlloc(
        ParticleOptions options, double x, double y, double z, double xd, double yd, double zd, CallbackInfoReturnable<Particle> cir
    ) {
        if (Visibility.hidesParticleOptions(options)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void ec$hideParticle(Particle particle, CallbackInfo ci) {
        if (Visibility.INSTANCE.hidesParticle(particle)) ci.cancel();
    }
}
