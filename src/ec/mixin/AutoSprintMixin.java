package com.engineerclient.mixin;

import com.engineerclient.misc.RandomStuff;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.client.player.LocalPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(LocalPlayer.class)
public class AutoSprintMixin {
    @ModifyExpressionValue(
        method = "aiStep",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Input;sprint()Z")
    )
    private boolean ec$autoSprint(boolean original) {
        return original || RandomStuff.INSTANCE.sprints();
    }
}
