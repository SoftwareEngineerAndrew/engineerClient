package com.engineerclient.mixin;

import com.engineerclient.visual.Sounds;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// The server sends no sound for the burst: the game plays it unless the firework is silent.
@Mixin(FireworkRocketEntity.class)
public abstract class BonzoFireworkMixin {
    @ModifyExpressionValue(method = "handleEntityEvent", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/projectile/FireworkRocketEntity;isSilent()Z"))
    private boolean ec$muteBonzo(boolean silent) {
        return silent || Sounds.mutesFirework(((FireworkRocketEntity) (Object) this).tickCount);
    }
}
