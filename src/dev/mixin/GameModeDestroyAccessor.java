package com.devgineerclient.mixin;

import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Dungeon Recorder per-tick me line "mine": pos + exact progress are private (only getDestroyStage public).
@Mixin(MultiPlayerGameMode.class)
public interface GameModeDestroyAccessor {

    @Accessor("destroyBlockPos")
    BlockPos dc$destroyBlockPos();

    @Accessor("destroyProgress")
    float dc$destroyProgress();
}
