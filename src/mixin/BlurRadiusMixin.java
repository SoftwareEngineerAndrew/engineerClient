package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.Options;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// box_blur.fsh reads MenuBlurRadius from the global uniform and this call is its only source; without the redirect
// the blur would do nothing for anyone with Menu Background Blur at 0. Only EC's own blur frames are touched.
@Mixin(GameRenderer.class)
public class BlurRadiusMixin {

    @Redirect(method = "extractOptions()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Options;getMenuBackgroundBlurriness()I"))
    private int ec$blurRadius(Options options) {
        if (Visibility.INSTANCE.blursGui()) return Visibility.INSTANCE.blurRadius();
        return options.getMenuBackgroundBlurriness();
    }
}
