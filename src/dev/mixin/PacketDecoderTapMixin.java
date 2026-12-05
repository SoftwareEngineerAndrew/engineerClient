package com.devgineerclient.mixin;

import com.devgineerclient.recorder.WireTap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import java.util.List;
import net.minecraft.network.PacketDecoder;
import net.minecraft.network.ProtocolInfo;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// raw sidecar: frame bytes [id varint][payload] post decrypt/decompress; copies w/o moving reader index or keeping buf.
// WireTap decides game-conn/recording. require=0: changed target only loses raw bytes
@Mixin(PacketDecoder.class)
public abstract class PacketDecoderTapMixin {

    @Shadow @Final private ProtocolInfo<?> protocolInfo;

    @Inject(
        method = "decode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$rawIn(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
        try {
            WireTap.INSTANCE.decodeFrame(ctx, protocolInfo, in);
        } catch (Throwable ignored) {
        }
    }
}
