package com.devgineerclient.mixin;

import com.devgineerclient.recorder.PacketFate;
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// processQueuedPackets runs once a frame before the tick, so one `applied` line goes out per drain.
// Without this mixin the batch is written at the next tick end.
@Mixin(PacketProcessor.class)
public class PacketProcessorDrainMixin {

    @Inject(method = "processQueuedPackets()V", at = @At("RETURN"), require = 0, expect = 0)
    private void dc$drained(CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.flushApplied();
        } catch (Throwable ignored) {
            // Never let the recorder break the game.
        }
    }
}
