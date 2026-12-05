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

// play() is the one funnel for every sound, and its RETURN sees the early NOT_STARTED returns the engine's listeners miss.
// Stops are hooked here rather than on SoundManager so the engine's own stops are kept too.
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
            // Never let the recorder break the game.
        }
        try {
            com.devgineerclient.misc.SoundCollector.played(instance, cir.getReturnValue());
        } catch (Throwable ignored) {
            // Never let the collector break the game.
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
            // Never let the recorder break the game.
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
            // Never let the recorder break the game.
        }
    }

    @Inject(method = "stopAll()V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$allSoundsStopped(CallbackInfo ci) {
        try {
            EffectsCapture.stoppedAll();
        } catch (Throwable ignored) {
            // Never let the recorder break the game.
        }
    }
}
