package com.devgineerclient.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// swing ticks-since-start + anim fraction (= swingTime/attackAnim through 26.2), for Dungeon Recorder me line (PlayerState)
@Mixin(LivingEntity.SwingState.class)
public interface RecSwingStateAccessor {

    @Accessor("ticks")
    int dc$recTicks();

    @Accessor("animation")
    float dc$recAnimation();
}
