package com.engineerclient.mixin;

import com.engineerclient.culling.ParticleCulling;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.particle.QuadParticleGroup;
import net.minecraft.client.renderer.culling.Frustum;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Culls already-living particles in unseen dungeon rooms before vertex extraction (ParticleCulling).
@Mixin(QuadParticleGroup.class)
public class QuadParticleGroupMixin {
    @WrapOperation(
        method = "extractRenderState",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/culling/Frustum;pointInFrustum(DDD)Z")
    )
    private boolean ec$cullParticleRender(Frustum frustum, double x, double y, double z, Operation<Boolean> original) {
        if (ParticleCulling.cullsRender(x, y, z)) return false;
        return original.call(frustum, x, y, z);
    }
}
