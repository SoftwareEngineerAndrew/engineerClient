package com.devgineerclient.mixin;
import com.devgineerclient.recorder.PacketFate; import io.netty.channel.ChannelHandlerContext; import net.minecraft.network.Connection; import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At; import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(value = Connection.class, priority = 2000)
public class ConnectionReadEndMixin {
@Inject( method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At(value = "INVOKE", target = "Lio/netty/channel/Channel;isOpen()Z", ordinal = 0), require = 0, expect = 0 )
private void dc$readBody(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) { try { PacketFate.INSTANCE.readStage(packet, PacketFate.STAGE_BODY); } catch (Throwable ignored) { } }
@Inject( method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At( value = "INVOKE", target = "Lnet/minecraft/network/Connection;genericsFtw(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;)V" ), require = 0, expect = 0 )
private void dc$readDispatched(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) { try { PacketFate.INSTANCE.readStage(packet, PacketFate.STAGE_DISPATCHED); } catch (Throwable ignored) { } }
@Inject( method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V", at = @At("RETURN"), require = 0, expect = 0 )
private void dc$readEnd(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) { try { PacketFate.INSTANCE.readEnd(packet); } catch (Throwable ignored) { } }
}
