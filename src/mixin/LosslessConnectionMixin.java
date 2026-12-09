package com.engineerclient.mixin;

import adm.line.Encoder;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientCommonPacketListener;
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public class LosslessConnectionMixin {
    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"))
    private void ec$losslessRead(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        if (Encoder.inDungeon && packet instanceof ClientboundPongResponsePacket) {
            Encoder.INSTANCE.netty(packet);
        }
    }

    // sendPacket, not send: runs after the cancellable PacketEvent.Send hook (ConnectionMixin, priority 500), so a packet a
    // feature cancels never goes on the log as sent, and queued packets go on when they actually leave
    @Inject(method = "sendPacket(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V", at = @At("HEAD"))
    private void ec$losslessSent(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        if (Encoder.inDungeon && ((Connection) (Object) this).getPacketListener() instanceof ClientCommonPacketListener) {
            Encoder.INSTANCE.sent(packet);
        }
    }
}
