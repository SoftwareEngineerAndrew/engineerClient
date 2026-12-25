package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Bumps screen/overlay versions at the exact moment a screen opens or closes (Esc/button/server), avoiding up to 50 ms wait (L17).
@Mixin(Gui.class)
abstract class GuiScreenVersionMixin {
   @Inject(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("TAIL"))
   private void aeterna$onScreenChanged(@Nullable Screen screen, CallbackInfo ci) {
      HudVersions.screenChanged();
   }
}
