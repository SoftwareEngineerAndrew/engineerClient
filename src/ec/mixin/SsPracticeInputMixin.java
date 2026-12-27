package com.engineerclient.mixin;

import com.engineerclient.practice.SimonSaysPractice;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// SimonSaysPractice handles RMB/LMB on practice device; cancelled here before game sends anything (use, swing, mining)
@Mixin(Minecraft.class)
public class SsPracticeInputMixin {

    // device only drawn, not in world -> raycast after game's pick
    @Inject(method = "pick(F)V", at = @At("RETURN"))
    private void ec$ssPick(float partialTicks, CallbackInfo ci) {
        SimonSaysPractice.afterPick(partialTicks);
    }

    @Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true)
    private void ec$ssUse(CallbackInfo ci) {
        if (SimonSaysPractice.onUse()) ci.cancel();
    }

    @Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true)
    private void ec$ssAttack(CallbackInfoReturnable<Boolean> cir) {
        if (SimonSaysPractice.onAttack()) cir.setReturnValue(false);
    }

    @Inject(method = "continueAttack(Z)V", at = @At("HEAD"), cancellable = true)
    private void ec$ssNoMining(boolean attacking, CallbackInfo ci) {
        if (attacking && SimonSaysPractice.blocksContinueAttack()) ci.cancel();
    }
}
