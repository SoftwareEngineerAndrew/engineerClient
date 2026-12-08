package com.engineerclient.mixin;
import com.engineerclient.misc.LoudSound; import com.engineerclient.visual.Sounds; import com.llamalad7.mixinextras.injector.*; import com.llamalad7.mixinextras.injector.wrapoperation.*;
import com.llamalad7.mixinextras.sugar.Local; import net.minecraft.client.resources.sounds.SoundInstance; import net.minecraft.client.sounds.*; import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.At;
@Mixin(SoundEngine.class)
public abstract class SoundEngineMixin {
@Shadow @Final private ChannelAccess channelAccess; @WrapOperation(method = "updateSource", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundEngineExecutor;execute(Ljava/lang/Runnable;)V"))
private void ec$listenerMoved(SoundEngineExecutor executor, Runnable task, Operation<Void> original) {
original.call(executor, task);
if (Sounds.monoActive()) channelAccess.executeOnChannels(channels -> channels.forEach(c -> ((Sounds.MonoSource) c).ecRecentre()));
}
@ModifyExpressionValue(method = "play", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/sounds/SoundEngine;calculateVolume(FLnet/minecraft/sounds/SoundSource;)F"))
private float ec$gainOnPlay(float gain, @Local(argsOnly = true) SoundInstance instance) { return LoudSound.gain(instance, Sounds.scaleGain(instance, gain)); }
@ModifyReturnValue(method = "calculateVolume(Lnet/minecraft/client/resources/sounds/SoundInstance;)F", at = @At("RETURN"))
private float ec$gain(float gain, @Local(argsOnly = true) SoundInstance instance) { return LoudSound.gain(instance, Sounds.scaleGain(instance, gain)); }
}
