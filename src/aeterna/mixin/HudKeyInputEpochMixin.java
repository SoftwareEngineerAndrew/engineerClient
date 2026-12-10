package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.client.KeyboardHandler;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// HudVersions.input at the head of every key and char event (epoch HUD keys re-key in that frame).
@Mixin(KeyboardHandler.class)
abstract class HudKeyInputEpochMixin {
   @Inject(method = "keyPress", at = @At("HEAD"))
   private void aeterna$keyEpoch(long window, int action, KeyEvent event, CallbackInfo ci) {
      HudVersions.inputHandled();
   }

   @Inject(method = "charTyped", at = @At("HEAD"))
   private void aeterna$charEpoch(long window, CharacterEvent event, CallbackInfo ci) {
      HudVersions.inputHandled();
   }
}
