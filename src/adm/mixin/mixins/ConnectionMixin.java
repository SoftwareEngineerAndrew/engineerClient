package com.adm.mixin.mixins;

import com.adm.events.core.PostGuard;
import com.adm.events.PacketEvent;
import com.adm.utils.ServerUtils;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// client connection only: the integrated server's connections run through here too
@Mixin(value = Connection.class, priority = 500)
public abstract class ConnectionMixin {
    @Shadow @Final private PacketFlow receiving;

    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/Connection;genericsFtw(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;)V"), cancellable = true)
    private void channelRead0(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        if (this.receiving != PacketFlow.CLIENTBOUND) return;
        ServerUtils.onPacket(packet);
        if (PostGuard.wantsPacket(PacketEvent.Receive.class, packet) && new PacketEvent.Receive(packet).postAndCatch()) ci.cancel();
    }

    @Inject(method = "sendPacket", at = @At("HEAD"), cancellable = true)
    private void sendImmediately(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        if (this.receiving == PacketFlow.CLIENTBOUND && PostGuard.wantsPacket(PacketEvent.Send.class, packet) && new PacketEvent.Send(packet).postAndCatch()) ci.cancel();
    }
}
