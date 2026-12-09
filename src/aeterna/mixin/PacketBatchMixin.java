package io.github.aeterna.mixin;

import io.github.aeterna.LevelSwapCoalescer;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Marks the per-tick packet batch so LevelSwapCoalescer can collapse a burst of level swaps into the final one.
@Mixin(Minecraft.class)
abstract class PacketBatchMixin {
   private static final String PACKETS = "Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V";

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = PACKETS))
   private void aeterna$packetBatchBegin(boolean advance, CallbackInfo ci) {
      LevelSwapCoalescer.beginPacketBatch();
   }

   @Inject(method = "runTick", at = @At(value = "INVOKE", target = PACKETS, shift = At.Shift.AFTER))
   private void aeterna$packetBatchEnd(boolean advance, CallbackInfo ci) {
      LevelSwapCoalescer.endPacketBatch();
   }
}
