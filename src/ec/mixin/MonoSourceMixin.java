package com.engineerclient.mixin;

import com.engineerclient.visual.Sounds;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.audio.Channel;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.openal.AL10;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import com.engineerclient.performance.HookStats;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

@Mixin(Channel.class)
public abstract class MonoSourceMixin implements Sounds.MonoSource {
    @Shadow @Final private int source;
    @Unique private Vec3 ec$pos = Vec3.ZERO;
    @Unique private boolean ec$relative;

    @WrapOperation(method = "setSelfPosition", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/AL10;alSourcefv(II[F)V"))
    private void ec$place(int src, int param, float[] xyz, Operation<Void> original, @Local(argsOnly = true) Vec3 pos) {
        ec$pos = pos;
        if (Sounds.monoActive()) Sounds.centre(source, pos, ec$relative);
        else original.call(src, param, xyz);
    }

    @WrapOperation(method = "setRelative", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/AL10;alSourcei(III)V"))
    private void ec$relative(int src, int param, int value, Operation<Void> original) {
        ec$relative = value != 0;
        if (!Sounds.monoActive()) {
            original.call(src, param, value);
            return;
        }
        original.call(src, param, AL10.AL_TRUE);
        Sounds.centre(source, ec$pos, ec$relative);
    }

    // OpenAL caps source at AL_MAX_GAIN (default 1) -> raise for volume boost >100%. Only touched when it must change: raised
    // for volume > 1, put back to 1 once after a raise (was an alSourcef JNI call + CallbackInfo per setVolume, i.e. per
    // playing sound per tick). Runs right before setVolume's own AL_GAIN call, as the old HEAD inject did. Sound thread.
    @Unique private boolean ec$gainRaised;

    @ModifyArg(method = "setVolume", at = @At(value = "INVOKE", target = "Lorg/lwjgl/openal/AL10;alSourcef(IIF)V"), index = 2)
    private float ec$maxGain(float volume) {
        if (volume > 1f) {
            AL10.alSourcef(source, AL10.AL_MAX_GAIN, volume);
            ec$gainRaised = true;
            HookStats.monoGainSets++;
        } else if (ec$gainRaised || !HookStats.monoGainOnlyWhenBoosted) {
            AL10.alSourcef(source, AL10.AL_MAX_GAIN, 1f);
            ec$gainRaised = false;
            HookStats.monoGainSets++;
        } else {
            HookStats.monoGainSkipped++;
        }
        return volume;
    }

    @Override
    public void ecRecentre() {
        if (Sounds.monoActive()) Sounds.centre(source, ec$pos, ec$relative);
    }
}
