package com.engineerclient.mixin;

import com.engineerclient.early.EarlyClick;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class EarlyClickMixin {
    @Inject(method = "pick(F)V", at = @At("RETURN"))
    private void ec$earlyPick(float partialTicks, CallbackInfo ci) {
        EarlyClick.afterPick(partialTicks);
    }

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void ec$earlyUse(CallbackInfo ci) {
        if (EarlyClick.onUse()) ci.cancel();
    }
}
