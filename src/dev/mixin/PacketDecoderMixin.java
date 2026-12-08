package com.devgineerclient.mixin;
import com.devgineerclient.betterrecorder.BrecWire; import com.devgineerclient.recorder.WireTap; import io.netty.buffer.ByteBuf; import io.netty.channel.ChannelHandlerContext; import java.util.List;
import net.minecraft.network.*; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(PacketDecoder.class)
public abstract class PacketDecoderMixin {
@Shadow @Final private ProtocolInfo<?> protocolInfo; @Inject(method = "decode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V", at = @At("HEAD"), require = 0, expect = 0)
private void dc$decodeHead(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) {
try { BrecWire.INSTANCE.inbound(protocolInfo, in); } catch (Throwable ignored) {}
try { WireTap.INSTANCE.decodeFrame(ctx, protocolInfo, in); } catch (Throwable ignored) {}
}
@Inject(method = "decode(Lio/netty/channel/ChannelHandlerContext;Lio/netty/buffer/ByteBuf;Ljava/util/List;)V", at = @At("RETURN"), require = 0, expect = 0)
private void brec$decoded(ChannelHandlerContext ctx, ByteBuf in, List<Object> out, CallbackInfo ci) { try { BrecWire.INSTANCE.decoded(out); } catch (Throwable ignored) {} }
}
