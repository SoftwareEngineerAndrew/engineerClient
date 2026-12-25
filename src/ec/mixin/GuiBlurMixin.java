package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.Gui;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Visibility "Blur In GUI": window in which frame's GUI is built, so GuiRenderStateBlurMixin knows which GUI-state resets to mark after.
// 26.x GUI = strata list; blurBeforeThisStratum splits it: strata before drawn, blur post chain over main target, rest drawn on top.
// marker = where blur happens, not what's blurred. stratum 0 -> blur world only; HUD/screen/items/tooltips sharp.
// Gui.extractRenderState opens with GuiRenderState.reset() (stratum 0). Mid-frame resets by mods (HUD cache e.g. gnetum flushes into own FB;
// GuiRenderer.render() ends in reset) spend the marker -> re-mark fresh state. End-of-frame reset is outside window, never marked.
@Mixin(Gui.class)
public class GuiBlurMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V", at = @At("HEAD"))
    private void ec$openBlurWindow(DeltaTracker deltaTracker, boolean renderLevel, boolean renderGui, CallbackInfo ci) {
        Visibility.INSTANCE.setBuildingGui(true);
    }

    @Inject(method = "extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V", at = @At("RETURN"))
    private void ec$closeBlurWindow(DeltaTracker deltaTracker, boolean renderLevel, boolean renderGui, CallbackInfo ci) {
        Visibility.INSTANCE.setBuildingGui(false);
    }
}
