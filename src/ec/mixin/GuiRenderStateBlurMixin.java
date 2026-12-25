package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// "Blur In GUI": marks stratum 0 of every GUI state started while frame GUI built (window + mid-frame reset reason: GuiBlurMixin). Reset clears marker -> re-marking never trips "Can only blur once per frame"
@Mixin(GuiRenderState.class)
public class GuiRenderStateBlurMixin {
    @Inject(method = "reset", at = @At("TAIL"))
    private void ec$blurBehindGui(CallbackInfo ci) {
        // HUD cache capture state renders into offscreen layers: blurring there would blur a layer and spend the frame's one blur
        if (Visibility.INSTANCE.blursAfterReset() && !RetainedHudCache.isCaptureState(this)) ((GuiRenderState) (Object) this).blurBeforeThisStratum();
    }
}
