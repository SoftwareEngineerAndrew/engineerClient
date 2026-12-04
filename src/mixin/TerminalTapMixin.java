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

/**
 * First look at every inbound packet, before any other mod's hook on this method.
 *
 * Several dungeon mods inject into {@code channelRead0} to
 * rewrite or drop system chat — terminal-completion lines in particular — and whichever runs first
 * and cancels hides the packet from everyone after it. Priority 1 puts this callback ahead of all
 * of them. It only reads; it never cancels or modifies, so it cannot affect what they do. F7Boss
 * reads the boss and terminal-section chat here, P3 Terminals your window, and Click Limit the plings, completion lines and server ticks.
 */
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
