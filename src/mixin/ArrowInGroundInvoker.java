package com.engineerclient.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

// isInGround is protected; for Hide Own Arrows Nearby
@Mixin(AbstractArrow.class)
public interface ArrowInGroundInvoker {
    @Invoker("isInGround")
    boolean ec$isInGround();
}
