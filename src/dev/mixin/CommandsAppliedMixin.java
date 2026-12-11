package com.devgineerclient.mixin;

import com.devgineerclient.recorder.PacketDecode;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundCommandsPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Dungeon Recorder command tree. handleCommands hops to game thread first (ensureRunningOnSameThread throws on netty),
// so RETURN runs once, on game thread, dispatcher rebuilt. require=0: target moving only loses this line.
@Mixin(ClientPacketListener.class)
public class CommandsAppliedMixin {

    @Inject(
        method = "handleCommands(Lnet/minecraft/network/protocol/game/ClientboundCommandsPacket;)V",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$commandsApplied(ClientboundCommandsPacket packet, CallbackInfo ci) {
        long t0 = System.nanoTime();
        try {
            PacketDecode.commandsApplied((ClientPacketListener) (Object) this);
        } catch (Throwable ignored) {
            // Never break the game.
        } finally {
            // P57 step 1: this hook's share of the join's command-tree time
            io.github.aeterna.CommandTreeTiming.recorder(System.nanoTime() - t0);
        }
    }
}
