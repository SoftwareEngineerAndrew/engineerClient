package com.devgineerclient.mixin;

import com.devgineerclient.recorder.InputCapture;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Dungeon Recorder: keys + typed chars (Typed Chat) from GLFW, before anything cancels/consumes.
// priority 1 -> HEAD before other mixins' HEAD. observe-only, require=0: moved target only loses lines
@Mixin(value = KeyboardHandler.class, priority = 1)
public class InputTapMixin {

    @Inject(method = "keyPress(JILnet/minecraft/client/input/KeyEvent;)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$recKey(long window, int action, KeyEvent event, CallbackInfo ci) {
        try {
            InputCapture.key(action, event);
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "charTyped(JLnet/minecraft/client/input/CharacterEvent;)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$recChar(long window, CharacterEvent event, CallbackInfo ci) {
        try {
            InputCapture.charTyped(event);
        } catch (Throwable ignored) {
        }
    }
}
