package com.devgineerclient.mixin;

import com.devgineerclient.bossrecorder.BossRecorder;
import com.devgineerclient.maxor.MaxorCrystals;
import com.devgineerclient.recorder.DungeonRecorder;
import com.devgineerclient.recorder.PacketFate;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// blade-addons, devonian, Odin cancel/rewrite system chat in channelRead0 -> later hooks miss it; priority 1 runs first. read-only, never cancels
@Mixin(value = Connection.class, priority = 1)
public class ConnectionTapMixin {

    @Inject(
        method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At("HEAD")
    )
    private void dc$tap(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        BossRecorder.INSTANCE.tap(packet);
        MaxorCrystals.INSTANCE.tap(packet);
        DungeonRecorder.INSTANCE.tap((Connection) (Object) this, packet);
    }

    // passed vanilla checks, about to be handed on; priority 1 runs before cancelling mods (Odin) -> PacketFate tells mod cancel from vanilla reject
    @Inject(
        method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/Connection;genericsFtw(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;)V"
        ),
        require = 0,
        expect = 0
    )
    private void dc$readPassed(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.readStage(packet, PacketFate.STAGE_PASSED);
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }
}
