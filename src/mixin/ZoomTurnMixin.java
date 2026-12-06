package com.engineerclient.mixin;

import com.adm.features.impl.render.Camera;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Camera Slow Movement: turnPlayer consumes then zeroes accumulatedDX/DY.
@Mixin(MouseHandler.class)
public class ZoomTurnMixin {
    @Shadow private double accumulatedDX;
    @Shadow private double accumulatedDY;

    @Inject(method = "turnPlayer(D)V", at = @At("HEAD"))
    private void ec$slowZoomTurn(double delta, CallbackInfo ci) {
        double s = Camera.zoomTurnScale();
        accumulatedDX *= s;
        accumulatedDY *= s;
    }
}
