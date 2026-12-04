package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ArmorStand.class)
abstract class ArmorStandTickMixin {
   @Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipClientPushEntities(CallbackInfo ci) {
      if (Aeterna.enabled && ((ArmorStand)(Object)this).level().isClientSide()) {
         ci.cancel();
      }
   }
}
