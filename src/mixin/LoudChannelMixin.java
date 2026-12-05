package com.engineerclient.mixin;

import com.mojang.blaze3d.audio.Channel;
import org.lwjgl.openal.AL10;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// OpenAL holds a source's gain to its max gain, 1 by default. A raised max left on a reused source changes nothing at 1 or less.
@Mixin(Channel.class)
public abstract class LoudChannelMixin {
    @Shadow @Final private int source;

    @Inject(method = "setVolume", at = @At("HEAD"))
    private void ec$maxGain(float volume, CallbackInfo ci) {
        if (volume > 1f) AL10.alSourcef(source, AL10.AL_MAX_GAIN, volume);
    }
}
