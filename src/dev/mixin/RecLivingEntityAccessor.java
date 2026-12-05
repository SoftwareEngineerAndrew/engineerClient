package com.devgineerclient.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// 26.3 moved arm swing into private SwingState; for recorder me line (PlayerState). timers: RecSwingStateAccessor
@Mixin(LivingEntity.class)
public interface RecLivingEntityAccessor {

    @Accessor("swingState")
    LivingEntity.SwingState dc$recSwingState();
}
