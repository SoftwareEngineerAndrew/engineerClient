package com.engineerclient.mixin;

import com.engineerclient.misc.LoudSound;
import com.engineerclient.visual.Sounds;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.client.sounds.SoundEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// After the game caps a sound's volume at 1, so sounds sent louder than 1 can still be turned down.
@Mixin(SoundEngine.class)
public abstract class SoundGainMixin {
    @ModifyExpressionValue(method = "play", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundEngine;calculateVolume(FLnet/minecraft/sounds/SoundSource;)F"))
    private float ec$gainOnPlay(float gain, @Local(argsOnly = true) SoundInstance instance) {
        return LoudSound.gain(instance, Sounds.scaleGain(instance, gain));
    }

    @ModifyReturnValue(method = "calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F", at = @At("RETURN"))
    private float ec$gain(float gain, @Local(argsOnly = true) SoundInstance instance) {
        return LoudSound.gain(instance, Sounds.scaleGain(instance, gain));
    }
}
