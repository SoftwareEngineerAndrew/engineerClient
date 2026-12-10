package com.engineerclient.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

// isInGround and inGroundTime are protected; for Hide Own Arrows Nearby, the recorder, and the Creeper Beams blocker
@Mixin(AbstractArrow.class)
public interface ArrowInGroundInvoker {
    @Invoker("isInGround")
    boolean ec$isInGround();

    // ticks the arrow has been stuck: AbstractArrow.tick counts it on the client too (+1 every tick in ground, 0 in the air)
    @Accessor("inGroundTime")
    int ec$inGroundTime();
}
