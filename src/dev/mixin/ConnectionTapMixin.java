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

// Several dungeon mods cancel system chat in channelRead0, hiding it from hooks after them; priority 1
// runs first. Read only.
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

    // Priority 1 puts this ahead of mods that cancel here (Odin does), so PacketFate can tell such a
    // cancel from a vanilla rejection.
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
            // Never let the recorder break the game.
        }
    }
}
