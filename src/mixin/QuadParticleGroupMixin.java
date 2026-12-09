package com.engineerclient.mixin;

import com.engineerclient.culling.ParticleCulling;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.particle.SingleQuadParticle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Culls already-living particles in unseen dungeon rooms before vertex extraction (ParticleCulling). Runs once per live
// particle per frame: modifies the frustum result in place (no boxing, no Object[]); the room test only runs while render
// cull is active and, with Lazy Particle Cull on, only for particles the frustum kept.
@Mixin(QuadParticleGroup.class)
public class QuadParticleGroupMixin {
    @ModifyExpressionValue(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/culling/Frustum;pointInFrustum(DDD)Z")
    )
    private boolean ec$cullParticleRender(boolean visible, @Local SingleQuadParticle particle) {
        if (!ParticleCulling.renderCullActive) return visible;
        if (!visible && ParticleCulling.lazyRenderCheck) return false;
        ParticlePosAccessor p = (ParticlePosAccessor) particle;
        return !ParticleCulling.cullsRender(p.ecPosX(), p.ecPosY(), p.ecPosZ()) && visible;
    }
}
