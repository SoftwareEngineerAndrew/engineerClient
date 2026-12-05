package com.devgineerclient.mixin;

import com.devgineerclient.recorder.EffectsCapture;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Recorder (EffectsCapture) + Sound Collector: every play w/ outcome, every stop. play() = sole funnel (server, client, mods; SoundManager + delayed queue end here); RETURN sees early NOT_STARTED (sound off, unknown event, empty) engine listeners miss.
// stops hooked here not SoundManager (only delegates) -> engine's own stops kept (tickable asked stop, stop(id,source) matches). require=0; bodies return at once in EffectsCapture when not recording.
@Mixin(SoundEngine.class)
public abstract class SoundPlayTapMixin {

    @Inject(
        method = "play(Lnet/minecraft/client/resources/sounds/SoundInstance;)Lnet/minecraft/client/sounds/SoundEngine$PlayResult;",
        at = @At("RETURN"),
        require = 0,
        expect = 0
    )
    private void dc$soundPlayed(SoundInstance instance, CallbackInfoReturnable<SoundEngine.PlayResult> cir) {
        try {
            EffectsCapture.played(instance, cir.getReturnValue());
        } catch (Throwable ignored) {
        }
        try {
            com.devgineerclient.misc.SoundCollector.played(instance, cir.getReturnValue());
        } catch (Throwable ignored) {
        }
        try {
            com.devgineerclient.misc.SoundRecorder.played(instance, cir.getReturnValue());
        } catch (Throwable ignored) {
        }
    }

    @Inject(
        method = "stop(Lnet/minecraft/client/resources/sounds/SoundInstance;)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$soundStopped(SoundInstance instance, CallbackInfo ci) {
        try {
            if (!EffectsCapture.recordingSounds()) return;
            EffectsCapture.stopped(instance, instance != null && ((SoundEngine) (Object) this).isActive(instance));
        } catch (Throwable ignored) {
        }
    }

    @Inject(
        method = "stop(Lnet/minecraft/resources/Identifier;Lnet/minecraft/sounds/SoundSource;)V",
        at = @At("HEAD"),
        require = 0,
        expect = 0
    )
    private void dc$soundsStopped(Identifier id, SoundSource source, CallbackInfo ci) {
        try {
            EffectsCapture.stoppedMatching(id, source);
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "stopAll()V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$allSoundsStopped(CallbackInfo ci) {
        try {
            EffectsCapture.stoppedAll();
        } catch (Throwable ignored) {
        }
    }
}
