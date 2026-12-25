package adm.mixin;

import adm.ec.events.PacketEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import adm.line.Encoder;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.common.ClientCommonPacketListener;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public class ConnectionMixin {
    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void adm$read(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        Encoder.INSTANCE.netty(packet);
        if (((Connection) (Object) this).getPacketListener() instanceof ClientCommonPacketListener
            && PostGuard.wants(PacketEvent.Receive.class)
            && EventBus.INSTANCE.postAndCatch(new PacketEvent.Receive(packet))) {
            ci.cancel();
        }
    }

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V", at = @At("HEAD"), cancellable = true)
    private void adm$sent(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        if (((Connection) (Object) this).getPacketListener() instanceof ClientCommonPacketListener) {
            if (PostGuard.wants(PacketEvent.Send.class)
                && EventBus.INSTANCE.postAndCatch(new PacketEvent.Send(packet))) {
                ci.cancel();
                return;
            }
            Encoder.INSTANCE.sent(packet);
        }
    }
}
