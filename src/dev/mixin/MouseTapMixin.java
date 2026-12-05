package com.devgineerclient.mixin;

import com.devgineerclient.recorder.InputCapture;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Priority 1 so the scroll is seen before the wand scroll or anything else cancels it.
@Mixin(value = MouseHandler.class, priority = 1)
public class MouseTapMixin {

    @Inject(method = "onButton(JLnet/minecraft/client/input/MouseButtonInfo;I)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$recButton(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
        try {
            MouseHandler self = (MouseHandler) (Object) this;
            InputCapture.button(info, action, self.xpos(), self.ypos());
        } catch (Throwable ignored) {
        }
    }

    @Inject(method = "onScroll(JDD)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$recScroll(long window, double xOffset, double yOffset, CallbackInfo ci) {
        try {
            InputCapture.scroll(xOffset, yOffset);
        } catch (Throwable ignored) {
        }
    }

    // 26.3 (SDL) also passes the relative motion; the absolute position is still what is recorded.
    @Inject(method = "onMove(JDDDD)V", at = @At("HEAD"), require = 0, expect = 0)
    private void dc$recMove(long window, double x, double y, double xRel, double yRel, CallbackInfo ci) {
        try {
            InputCapture.move(x, y, ((MouseHandler) (Object) this).isMouseGrabbed());
        } catch (Throwable ignored) {
        }
    }
}
