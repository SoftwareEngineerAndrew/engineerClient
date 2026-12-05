package com.devgineerclient.mixin;

import net.minecraft.client.particle.Particle;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Recorder: protected spawn pos/velocity/lifetime, read once when particle added to engine
@Mixin(Particle.class)
public interface RecParticleAccessor {

    @Accessor("x")
    double ec_getX();

    @Accessor("y")
    double ec_getY();

    @Accessor("z")
    double ec_getZ();

    @Accessor("xd")
    double ec_getXd();

    @Accessor("yd")
    double ec_getYd();

    @Accessor("zd")
    double ec_getZd();

    @Accessor("lifetime")
    int ec_getLifetime();
}
