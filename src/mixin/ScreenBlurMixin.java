package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// A frame may blur only once or the game throws. Vanilla's menu blur comes after ours and would blur the HUD too,
// so with Blur In GUI on its call is dropped.
@Mixin(Screen.class)
public class ScreenBlurMixin {

    @Inject(method = "extractBlurredBackground", at = @At("HEAD"), cancellable = true)
    private void ec$skipVanillaBlurMarker(GuiGraphicsExtractor extractor, CallbackInfo ci) {
        if (Visibility.INSTANCE.blursGui()) ci.cancel();
    }
}
