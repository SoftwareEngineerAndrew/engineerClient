package com.engineerclient.mixin;

import com.adm.features.impl.render.Camera;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Camera Scroll To Zoom: while zoomed, wheel changes zoom not slot.
@Mixin(MouseHandler.class)
public class ZoomScrollMixin {

    @Inject(method = "onScroll(JDD)V", at = @At("HEAD"), cancellable = true)
    private void ec$zoomScroll(long window, double xOffset, double yOffset, CallbackInfo ci) {
        if (Camera.onZoomScroll(yOffset)) ci.cancel();
    }
}
