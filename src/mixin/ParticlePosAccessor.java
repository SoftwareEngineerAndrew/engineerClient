package com.engineerclient.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Particle's protected position for QuadParticleGroupMixin's render cull (zero-alloc field reads).
@Mixin(Particle.class)
public interface ParticlePosAccessor {
    @Accessor("x")
    double ecPosX();

    @Accessor("y")
    double ecPosY();

    @Accessor("z")
    double ecPosZ();
}
