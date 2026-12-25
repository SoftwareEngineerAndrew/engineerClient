package com.engineerclient.mixin;

import com.engineerclient.p3sim.SimItems;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// P3 Sim (sim world only): left click w/ shortbow shoots; swing still happens. Injected at hit-result switch, past startAttack early outs:
// click within 10t of air swing (or busy hands) does nothing in game -> Hypixel never sees it either.
@Mixin(Minecraft.class)
public class ShortbowSimMixin {
    @Inject(method = "startAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/HitResult;getType()Lnet/minecraft/world/phys/HitResult$Type;"))
    private void ec$shortbowLeftClick(CallbackInfoReturnable<Boolean> cir) {
        SimItems.clientLeftClick();
    }
}
