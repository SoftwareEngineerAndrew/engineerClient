package com.engineerclient.mixin;

import com.engineerclient.p3sim.SimItems;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Past startAttack's early outs: a click within 10 ticks of an air swing does nothing in game, so Hypixel never hears of it.
@Mixin(Minecraft.class)
public class ShortbowSimMixin {
    @Inject(method = "startAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/HitResult;getType()Lnet/minecraft/world/phys/HitResult$Type;"))
    private void ec$shortbowLeftClick(CallbackInfoReturnable<Boolean> cir) {
        SimItems.clientLeftClick();
    }
}
