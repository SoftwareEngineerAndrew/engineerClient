package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import io.github.aeterna.Aeterna;
import io.github.aeterna.gui.GuiWaveStats;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Blur once per frame or game throws. GuiRenderStateBlurMixin marks ours first; vanilla's menu blur (pause/options/ADM click GUI) sits at later background stratum and would blur HUD -> dropped when "Blur In GUI" on or when "Skip Menu Blur" disables the vanilla pass.
// In-world UIs never reach here (vanilla doesn't blur them), so settings off = no change.
@Mixin(Screen.class)
public class ScreenBlurMixin {

    @Inject(method = "extractBlurredBackground", at = @At("HEAD"), cancellable = true)
    private void ec$skipVanillaBlurMarker(GuiGraphicsExtractor extractor, CallbackInfo ci) {
        if (Visibility.INSTANCE.blursGui() || (Aeterna.enabled && GuiWaveStats.skipMenuBlur)) ci.cancel();
    }
}
