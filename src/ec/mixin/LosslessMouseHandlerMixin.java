package com.engineerclient.mixin;

import adm.line.Encoder;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
public class LosslessMouseHandlerMixin {
    @Inject(method = "handleAccumulatedMovement", at = @At("RETURN"))
    private void ec$losslessFrame(CallbackInfo ci) {
        if (Encoder.inDungeon) Encoder.INSTANCE.frame();
    }
}
