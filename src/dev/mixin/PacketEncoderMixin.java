package com.devgineerclient.mixin;
import com.devgineerclient.betterrecorder.BrecWire; import com.devgineerclient.recorder.WireTap; import io.netty.buffer.ByteBuf; import io.netty.channel.ChannelHandlerContext; import net.minecraft.network.*;
import net.minecraft.network.protocol.Packet; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(PacketEncoder.class)
public abstract class PacketEncoderMixin {
@Shadow @Final private ProtocolInfo<?> protocolInfo; @Unique private int brec$start = -1;
@Unique private int dc$start = -1; @Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V", at = @At("HEAD"), require = 0, expect = 0)
private void dc$encodeHead(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
brec$start = BrecWire.INSTANCE.getOn() ? out.writerIndex() : -1;
try { dc$start = WireTap.INSTANCE.wantOut() ? out.writerIndex() : -1; } catch (Throwable t) { dc$start = -1; }
}
@Inject(method = "encode(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;Lio/netty/buffer/ByteBuf;)V", at = @At("RETURN"), require = 0, expect = 0)
private void dc$encodeReturn(ChannelHandlerContext ctx, Packet<?> packet, ByteBuf out, CallbackInfo ci) {
int bStart = brec$start;
brec$start = -1;
if (bStart >= 0) try { BrecWire.INSTANCE.outbound(protocolInfo, packet, out, bStart); } catch (Throwable ignored) {}
int dStart = dc$start;
dc$start = -1;
if (dStart >= 0) try { WireTap.INSTANCE.encodedFrame(ctx, protocolInfo, packet, out, dStart); } catch (Throwable ignored) {}
}
}
