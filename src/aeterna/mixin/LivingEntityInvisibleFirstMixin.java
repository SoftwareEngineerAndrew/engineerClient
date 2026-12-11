package io.github.aeterna.mixin;

import io.github.aeterna.InvisibleFirst;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// P10 (InvisibleFirst): isInvisible() before isInvisibleTo's team lookups, at both vanilla call sites. Allocation-free Redirects.
@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityInvisibleFirstMixin {
   @Redirect(
      method = {
         "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
         "shouldShowName(Lnet/minecraft/world/entity/LivingEntity;D)Z"
      },
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;isInvisibleTo(Lnet/minecraft/world/entity/player/Player;)Z")
   )
   private boolean aeterna$invisibleFirst(LivingEntity entity, Player player) {
      if (InvisibleFirst.enabled && !entity.isInvisible()) {
         InvisibleFirst.shortCircuits++;
         return false;
      }
      InvisibleFirst.fullChecks++;
      return entity.isInvisibleTo(player);
   }
}
