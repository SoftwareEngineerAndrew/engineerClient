package com.engineerclient.mixin;

import com.adm.features.impl.dungeon.LeapMenu;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// While leap shown before landing, mouse turns only the view; player look unchanged.
@Mixin(Entity.class)
public abstract class LeapLockTurnMixin {
    @Inject(method = "turn", at = @At("HEAD"), cancellable = true)
    private void ec$leapTurn(double xo, double yo, CallbackInfo ci) {
        if ((Object) this != Minecraft.getInstance().player || !LeapMenu.locked()) return;
        LeapMenu.turn(xo, yo);
        ci.cancel();
    }
}
