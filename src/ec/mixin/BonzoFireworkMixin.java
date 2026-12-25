package com.engineerclient.mixin;

import com.engineerclient.visual.Sounds;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// server sends no burst sound: client plays it unless firework silent
@Mixin(FireworkRocketEntity.class)
public abstract class BonzoFireworkMixin {
    @ModifyExpressionValue(method = "handleEntityEvent", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/projectile/FireworkRocketEntity;isSilent()Z"))
    private boolean ec$muteBonzo(boolean silent) {
        return silent || Sounds.mutesFirework(((FireworkRocketEntity) (Object) this).tickCount);
    }
}
