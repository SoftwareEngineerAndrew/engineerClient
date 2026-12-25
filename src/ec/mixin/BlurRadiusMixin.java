package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// "Blur In GUI" own strength. box_blur.fsh reads MenuBlurRadius from global settings uniform; this extractOptions call is its
// only source. Without redirect: inherits Menu Background Blur (0 -> no blur). Only EC blur frames altered; vanilla menus untouched.
@Mixin(GameRenderer.class)
public class BlurRadiusMixin {

    @Redirect(method = "extractOptions()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getMenuBackgroundBlurriness()I"))
    private int ec$blurRadius(Options options) {
        if (Visibility.INSTANCE.blursGui()) return Visibility.INSTANCE.blurRadius();
        return options.getMenuBackgroundBlurriness();
    }
}
