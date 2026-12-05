package com.devgineerclient.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(MultiPlayerGameMode.class)
public interface GameModeDestroyAccessor {

    @Accessor("destroyBlockPos")
    BlockPos dc$destroyBlockPos();

    @Accessor("destroyProgress")
    float dc$destroyProgress();
}
