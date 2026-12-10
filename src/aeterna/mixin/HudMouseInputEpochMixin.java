package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// HudVersions.input at the head of every mouse-button and scroll event (scroll moves the selected slot between ticks).
@Mixin(MouseHandler.class)
abstract class HudMouseInputEpochMixin {
   @Inject(method = "onButton", at = @At("HEAD"))
   private void aeterna$buttonEpoch(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
      HudVersions.inputHandled();
   }

   @Inject(method = "onScroll", at = @At("HEAD"))
   private void aeterna$scrollEpoch(long window, double xOffset, double yOffset, CallbackInfo ci) {
      HudVersions.inputHandled();
   }
}
