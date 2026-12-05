package com.engineerclient.mixin;

import com.engineerclient.secretping.EarlyPickup;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Item already shown flying to player: suppress re-show/sound when Hypixel's take packet arrives.
@Mixin(ClientPacketListener.class)
public class EarlyPickupTakeMixin {
    @Inject(method = "handleTakeItemEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V", shift = At.Shift.AFTER), cancellable = true)
    private void ec$takenAlready(ClientboundTakeItemEntityPacket packet, CallbackInfo ci) {
        if (EarlyPickup.takenAlready(packet)) ci.cancel();
    }
}
