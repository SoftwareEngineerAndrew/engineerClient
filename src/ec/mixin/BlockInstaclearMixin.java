package com.engineerclient.mixin;

import com.engineerclient.misc.BlockInstaclear;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// BlockInstaclear: left click/hold (the swing Hypixel opens doors on) or right click aimed at a wither door whose room isn't ready -> cancelled before anything is sent.
@Mixin(Minecraft.class)
public class BlockInstaclearMixin {

    @Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true)
    private void ec$instaclearAttack(CallbackInfoReturnable<Boolean> cir) {
        if (BlockInstaclear.onAttack()) cir.setReturnValue(false);
    }

    @Inject(method = "continueAttack(Z)V", at = @At("HEAD"), cancellable = true)
    private void ec$instaclearHold(boolean attacking, CallbackInfo ci) {
        if (attacking && BlockInstaclear.blocksContinueAttack()) ci.cancel();
    }

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void ec$instaclearUse(CallbackInfo ci) {
        if (BlockInstaclear.onUse()) ci.cancel();
    }
}
