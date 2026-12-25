package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Full-screen tint belongs to the live frame only: HUD cache captures re-enter Hud.extractRenderState, and a tint
// drawn there would be baked into every cached layer (stacked darkness, full-screen layer bounds).
@Mixin(Hud.class)
public class DarkModeMixin {

    @Inject(method = "extractRenderState", at = @At("HEAD"))
    private void ec$tintBeforeHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) Visibility.INSTANCE.drawDarkMode(graphics, false);
    }

    @Inject(method = "extractRenderState", at = @At("TAIL"))
    private void ec$tintAfterHud(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
        if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) Visibility.INSTANCE.drawDarkMode(graphics, true);
    }
}
