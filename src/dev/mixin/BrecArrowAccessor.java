package com.devgineerclient.mixin;

import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(AbstractArrow.class)
public interface BrecArrowAccessor {
    @Invoker("isInGround")
    boolean brec$inGround();

    @Accessor("inGroundTime")
    int brec$inGroundTime();
}
