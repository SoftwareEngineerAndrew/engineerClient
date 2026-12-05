package com.devgineerclient.mixin;

import com.devgineerclient.recorder.PacketFate;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Marks channelRead0 progress for PacketFate. Mods cancel at HEAD or at genericsFtw (Odin 0.3.4, via its bus), so mark body's own calls:
// isOpen (1st call: no HEAD cancel), genericsFtw (handed to listener), RETURN. ConnectionTapMixin marks genericsFtw first (priority 1, "passed").
// No body -> cancelled at HEAD; passed but no genericsFtw mark -> cancelled there; body but not passed -> rejected (closed/shouldHandleMessage false).
// Priority 2000: after default-priority callbacks at same call. require=0; PacketFate ignores missing marks until seen working.
@Mixin(value = Connection.class, priority = 2000)
public class ConnectionReadEndMixin {

    @Inject(
        method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At(value = "INVOKE", target = "Lio/netty/channel/Channel;isOpen()Z", ordinal = 0),
        require = 0,
        expect = 0
    )
    private void dc$readBody(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.readStage(packet, PacketFate.STAGE_BODY);
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }

    @Inject(
        method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/Connection;genericsFtw(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;)V"
        ),
        require = 0,
        expect = 0
    )
    private void dc$readDispatched(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.readStage(packet, PacketFate.STAGE_DISPATCHED);
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }

    @Inject(
        method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$readEnd(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.readEnd(packet);
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }
}
