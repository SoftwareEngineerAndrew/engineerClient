package adm.mixin;

import adm.features.clutter.Clutter;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ParticleEngine.class)
public class ParticleCleanupMixin {

    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void adm$skipParticleBeforeAlloc(
        ParticleOptions options, double x, double y, double z, double xd, double yd, double zd, CallbackInfoReturnable<Particle> cir
    ) {
        if (Clutter.hidesParticleOptions(options, x, y, z)) {
            cir.setReturnValue(null);
        }
    }

    @Inject(method = "add", at = @At("HEAD"), cancellable = true)
    private void adm$hideParticle(Particle particle, CallbackInfo ci) {
        if (Clutter.hidesParticle(particle)) ci.cancel();
    }
}
