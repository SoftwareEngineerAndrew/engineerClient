package com.devgineerclient.mixin;

import com.devgineerclient.recorder.InputCapture;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Dungeon Recorder: own look turns; Entity.turn called by MouseHandler once/frame after sensitivity/smoothing/invert. All entities have turn() -> LocalPlayer check first.
@Mixin(value = Entity.class, priority = 1)
public class LookTapMixin {

    @Inject(method = "turn(DD)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$recTurn(double yRot, double xRot, CallbackInfo ci) {
        if (!((Object) this instanceof LocalPlayer)) return;
        try {
            InputCapture.turn(yRot, xRot);
        } catch (Throwable ignored) {
            // recorder must never break game
        }
    }
}
