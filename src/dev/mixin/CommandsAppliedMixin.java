package com.devgineerclient.mixin;

import com.devgineerclient.recorder.PacketDecode;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// handleCommands hops to the game thread first, so RETURN runs once there with the dispatcher rebuilt.
@Mixin(ClientPacketListener.class)
public class CommandsAppliedMixin {

    @Inject(
        method = "handleCommands(Lnet/minecraft/network/protocol/game/ClientboundCommandsPacket;)V",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$commandsApplied(ClientboundCommandsPacket packet, CallbackInfo ci) {
        try {
            PacketDecode.commandsApplied((ClientPacketListener) (Object) this);
        } catch (Throwable ignored) {
            // Never let the recorder break the game.
        }
    }
}
