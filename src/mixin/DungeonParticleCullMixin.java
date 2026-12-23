package adm.mixin;

import adm.features.performance.DungeonCull;
import net.minecraft.client.particle.Particle;
import net.minecraft.client.particle.ParticleEngine;
import net.minecraft.core.particles.ParticleOptions;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(ParticleEngine.class)
public class DungeonParticleCullMixin {
    @Inject(method = "createParticle", at = @At("HEAD"), cancellable = true)
    private void adm$cullHiddenRoomParticle(
        ParticleOptions options,
        double x,
        double y,
        double z,
        double xd,
        double yd,
        double zd,
        CallbackInfoReturnable<Particle> cir
    ) {
        if (DungeonCull.cullsParticle(x, y, z)) {
            cir.setReturnValue(null);
        }
    }
}
