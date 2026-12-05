package com.devgineerclient.mixin;

import com.devgineerclient.recorder.ThumbCapture;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// When renderFrame returns the main target holds the finished frame, HUD and screens included, unlike the end of the world pass.
@Mixin(Minecraft.class)
public class RecThumbFrameMixin {

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), require = 0, expect = 0)
    private void dc$recThumbFrame(boolean advanceGameTime, CallbackInfo ci) {
        // The recorder must never break the game: whatever it hits stays here.
        try {
            ThumbCapture.INSTANCE.onFrameEnd();
        } catch (Throwable ignored) {
        }
    }
}
