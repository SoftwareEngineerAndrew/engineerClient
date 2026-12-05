package com.devgineerclient.mixin;

import com.devgineerclient.recorder.PacketFate;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Dungeon Recorder: when a queued server packet takes effect on game thread (PacketFate). ensureRunningOnSameThread wraps it in ListenerAndPacket
// (ctor on network thread -> also tells channelRead0 tracking it was queued, not lost); processQueuedPackets calls handle().
// handle() has one RETURN: after applied, refused (shouldHandleMessage, "Ignoring packet due to disconnection") or threw (onPacketError);
// last two caught en route -> marked failed. All injections require=0: moved target only loses these lines.
@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
public abstract class PacketApplyTapMixin {

    @Shadow @Final private Packet<?> packet;

    @Inject(
        method = "<init>(Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/protocol/Packet;)V",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$queued(PacketListener listener, Packet<?> packet, CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.queued(packet);
        } catch (Throwable ignored) {
            // never let recorder break game
        }
    }

    @Inject(method = "handle()V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$handleStart(CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.handleStart(this.packet);
        } catch (Throwable ignored) {
        }
    }

    @Inject(
        method = "handle()V",
        at = @At(value = "INVOKE", target = "Lorg/slf4j/Logger;debug(Ljava/lang/String;Ljava/lang/Object;)V"),
        require = 0,
        expect = 0
    )
    private void dc$rejected(CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.handleRejected(this.packet);
        } catch (Throwable ignored) {
        }
    }

    @ModifyArg(
        method = "handle()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/network/PacketListener;onPacketError(Lnet/minecraft/network/protocol/Packet;Ljava/lang/Exception;)V"
        ),
        index = 1,
        require = 0,
        expect = 0
    )
    private Exception dc$error(Exception ex) {
        try {
            PacketFate.INSTANCE.handleError(this.packet, ex);
        } catch (Throwable ignored) {
        }
        return ex;
    }

    @Inject(method = "handle()V", at = @At("RETURN"), require = 0, expect = 0)
    private void dc$handleEnd(CallbackInfo ci) {
        try {
            PacketFate.INSTANCE.handleEnd(this.packet);
        } catch (Throwable ignored) {
        }
    }
}
