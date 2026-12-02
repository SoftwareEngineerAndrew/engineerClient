package com.engineerclient.mixin;

import com.adm.features.impl.render.Camera;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Camera's Scroll To Zoom: while zoomed, the wheel changes the zoom instead of the slot. */
@Mixin(MouseHandler.class)
public class ZoomScrollMixin {

    @Inject(method = "onScroll(JDD)V", at = @At("HEAD"), cancellable = true)
    private void ec$zoomScroll(long window, double xOffset, double yOffset, CallbackInfo ci) {
        if (Camera.onZoomScroll(yOffset)) ci.cancel();
    }
}
