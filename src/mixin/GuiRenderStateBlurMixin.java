package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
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
        if (Visibility.INSTANCE.blursAfterReset()) ((GuiRenderState) (Object) this).blurBeforeThisStratum();
    }
}
