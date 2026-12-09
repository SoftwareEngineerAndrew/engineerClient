package com.engineerclient.mixin;

import com.adm.features.impl.render.Camera;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Camera Slow Movement: turnPlayer's reads of accumulatedDX/DY are scaled by the zoom (the caller zeroes both right after
// turnPlayer, so scaling the reads = the old scaling of the fields at HEAD). Zero-alloc (was a HEAD @Inject: a
// CallbackInfo per mouse turn); factor 1 = value untouched.
@Mixin(net.minecraft.client.MouseHandler.class)
public class ZoomTurnMixin {
    @ModifyExpressionValue(method = "turnPlayer(D)V", at = @At(value = "FIELD", target = "Lnet/minecraft/client/MouseHandler;accumulatedDX:D", opcode = Opcodes.GETFIELD))
    private double ec$slowZoomTurnX(double dx) {
        double s = Camera.zoomTurnScale();
        return s == 1.0 ? dx : dx * s;
    }

    @ModifyExpressionValue(method = "turnPlayer(D)V", at = @At(value = "FIELD", target = "Lnet/minecraft/client/MouseHandler;accumulatedDY:D", opcode = Opcodes.GETFIELD))
    private double ec$slowZoomTurnY(double dy) {
        double s = Camera.zoomTurnScale();
        return s == 1.0 ? dy : dy * s;
    }
}
