package com.engineerclient.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// lerpYHeadRot = server's last head yaw, lerpHeadSteps = ticks left of 3t lerp. POV previews draw head at server value. rest is public
@Mixin(LivingEntity.class)
public interface LivingEntityAccessor {

    @Accessor("lerpYHeadRot")
    double ec_getLerpYHeadRot();

    @Accessor("lerpHeadSteps")
    int ec_getLerpHeadSteps();
}
