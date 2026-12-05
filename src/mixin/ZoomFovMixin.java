package com.engineerclient.mixin;

import com.adm.features.impl.render.Camera;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// World FOV only (not hand) while Zoom Key held.
@Mixin(net.minecraft.client.Camera.class)
public class ZoomFovMixin {

    @Inject(method = "calculateFov(F)F", at = @At("RETURN"), cancellable = true)
    private void ec$zoom(float partialTick, CallbackInfoReturnable<Float> cir) {
        cir.setReturnValue(Camera.zoomFov(cir.getReturnValueF()));
    }
}
