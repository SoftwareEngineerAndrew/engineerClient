package com.engineerclient.mixin;

import com.adm.features.impl.render.Camera;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// World FOV only (not hand) while Zoom Key held. Once per frame: zero-alloc return hook (was a cancellable RETURN @Inject,
// a CallbackInfoReturnable per call); Camera.zoomFov returns at once while the zoom is converged (ZoomEase).
@Mixin(net.minecraft.client.Camera.class)
public class ZoomFovMixin {

    @ModifyReturnValue(method = "calculateFov(F)F", at = @At("RETURN"))
    private float ec$zoom(float fov) {
        return Camera.zoomFov(fov);
    }
}
