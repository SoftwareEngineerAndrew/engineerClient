package com.devgineerclient.mixin;

import com.devgineerclient.recorder.WorldCapture;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Recorder `blk` source label. All client block changes hit LevelChunk.setBlockState (Odin BlockUpdateEvent -> `blk`); those inside HEAD..RETURN here = server ("server" update, "ack" of predicted blocks), else client's own. require=0: moved target only loses label.
@Mixin(ClientLevel.class)
public class BlockChangeSourceMixin {

    @Inject(
        method = "setServerVerifiedBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$serverBlockHead(BlockPos pos, BlockState state, int flags, CallbackInfo ci) {
        try {
            WorldCapture.sourceEnter("server");
        } catch (Throwable ignored) {
        }
    }

    @Inject(
        method = "setServerVerifiedBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)V",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$serverBlockReturn(BlockPos pos, BlockState state, int flags, CallbackInfo ci) {
        try {
            WorldCapture.sourceExit();
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "handleBlockChangedAck(I)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$ackHead(int sequence, CallbackInfo ci) {
        try {
            WorldCapture.sourceEnter("ack");
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "handleBlockChangedAck(I)V", at = @At("RETURN"), require = 0, expect = 0)
    private void dc$ackReturn(int sequence, CallbackInfo ci) {
        try {
            WorldCapture.sourceExit();
        } catch (Throwable ignored) {
        }
    }
}
