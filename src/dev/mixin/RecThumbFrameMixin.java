package com.devgineerclient.mixin;

import com.devgineerclient.recorder.ThumbCapture;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Dungeon Recorder opt-in thumbnails. At renderFrame RETURN main target = finished frame (world, mod renders, HUD, screen, overlays) = what blitToScreen showed; end of world pass would miss HUD/screens.
@Mixin(Minecraft.class)
public class RecThumbFrameMixin {

    @Inject(method = "renderFrame(Z)V", at = @At("RETURN"), require = 0, expect = 0)
    private void dc$recThumbFrame(boolean advanceGameTime, CallbackInfo ci) {
        // Recorder must never break the game.
        try {
            ThumbCapture.INSTANCE.onFrameEnd();
        } catch (Throwable ignored) {
        }
    }
}
