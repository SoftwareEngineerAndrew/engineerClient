package adm.mixin;

import adm.ec.events.core.EventBus;
import adm.line.Encoder;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientCommonPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public class ConnectionMixin {
    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At("HEAD"), cancellable = true)
    private void adm$read(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        Encoder.INSTANCE.netty(packet);
        if (((Connection) (Object) this).getPacketListener() instanceof ClientCommonPacketListener) {
            if (packet instanceof net.minecraft.network.protocol.game.ClientboundBundlePacket bundle) {
                for (Packet<?> sub : bundle.subPackets()) {
                    if (adm.ec.utils.ServerUtils.isTickMarker(sub)) {
                        adm.ec.utils.ServerUtils.onServerTickPacket(sub);
                    }
                }
            } else if (adm.ec.utils.ServerUtils.isTickMarker(packet)) {
                adm.ec.utils.ServerUtils.onServerTickPacket(packet);
            }
            if (EventBus.wantsReceivePacket(packet)
                && EventBus.postPacketReceive(packet)) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V", at = @At("HEAD"), cancellable = true)
    private void adm$sent(Packet<?> packet, ChannelFutureListener listener, boolean flush, CallbackInfo ci) {
        if (((Connection) (Object) this).getPacketListener() instanceof ClientCommonPacketListener) {
            if (EventBus.wantsSendPacket(packet)
                && EventBus.postPacketSend(packet)) {
                ci.cancel();
                return;
            }
            Encoder.INSTANCE.sent(packet);
        }
    }
}
