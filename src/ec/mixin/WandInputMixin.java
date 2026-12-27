package com.engineerclient.mixin;

import com.engineerclient.waypoints.BrWaypoints2;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// BrWaypoints2 wand w/ face selected: LMB pushes out, RMB pulls in; swing/mining/use cancelled -> nothing sent.
@Mixin(Minecraft.class)
public class WandInputMixin {

    @Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true)
    private void ec$wandPush(CallbackInfoReturnable<Boolean> cir) {
        if (BrWaypoints2.onAttack()) cir.setReturnValue(false);
    }

    @Inject(method = "continueAttack(Z)V", at = @At("HEAD"), cancellable = true)
    private void ec$wandNoMining(boolean attacking, CallbackInfo ci) {
        if (attacking && BrWaypoints2.blocksContinueAttack()) ci.cancel();
    }

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void ec$wandPull(CallbackInfo ci) {
        if (BrWaypoints2.onUse()) ci.cancel();
    }
}
