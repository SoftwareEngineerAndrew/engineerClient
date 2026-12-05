package com.engineerclient.mixin;

import com.engineerclient.dungeon.F7Boss;
import com.engineerclient.terminals.ClickLimit;
import com.engineerclient.terminals.P3Terminals;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Priority 1 runs before other mods' channelRead0 hooks, which may cancel chat lines. Read only; never cancels.
@Mixin(value = Connection.class, priority = 1)
public class TerminalTapMixin {

    @Inject(
        method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At("HEAD")
    )
    private void ec$terminalTap(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        F7Boss.tap(packet);
        P3Terminals.tap(packet);
        ClickLimit.tap(packet);
    }
}
