package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EffectsCapture;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// All addParticle overloads funnel into doAddParticle, which then applies the Particles option and
// distance cut-off. HEAD records the request, RETURN what was made, so filtered ones show.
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
            // Never let the recorder break the game.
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
            // Never let the recorder break the game.
        }
    }
}
