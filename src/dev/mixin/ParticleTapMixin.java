package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EffectsCapture;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// all 4 addParticle/addAlwaysVisibleParticle -> private doAddParticle (applies Particles option + distance cutoff). HEAD = request,
// RETURN = count made (ParticleEngineTapMixin counts between) -> filtered visible. require=0: moved target only loses req rows
@Mixin(ClientLevel.class)
public abstract class ParticleTapMixin {

    @Inject(
        method = "doAddParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$particleRequested(ParticleOptions options, boolean force, boolean alwaysShow, double x, double y, double z,
                                      double dx, double dy, double dz, CallbackInfo ci) {
        try {
            EffectsCapture.requested(options, force, alwaysShow, x, y, z, dx, dy, dz);
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }

    @Inject(
        method = "doAddParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$particleRequestDone(ParticleOptions options, boolean force, boolean alwaysShow, double x, double y, double z,
                                        double dx, double dy, double dz, CallbackInfo ci) {
        try {
            EffectsCapture.requestDone();
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }
}
