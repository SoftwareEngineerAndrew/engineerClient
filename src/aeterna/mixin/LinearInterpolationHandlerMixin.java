package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import net.minecraft.world.entity.LinearInterpolationHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(LinearInterpolationHandler.class)
abstract class LinearInterpolationHandlerMixin {
   @ModifyArg(
      method = "create(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/world/entity/InterpolationHandler;",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/world/entity/LinearInterpolationHandler;create(Lnet/minecraft/world/entity/Entity;I)Lnet/minecraft/world/entity/InterpolationHandler;"
      ),
      index = 1
   )
   private static int aeterna$configureDefaultInterpolationSteps(int steps) {
      if (Aeterna.enabled && Aeterna.entityInterpolationSteps < 3) {
         return Math.max(1, Math.min(3, Aeterna.entityInterpolationSteps));
      }
      return steps;
   }

   @ModifyVariable(method = "setInterpolationLength", at = @At("HEAD"), argsOnly = true)
   private int aeterna$configureInterpolationLength(int steps) {
      if (Aeterna.enabled && Aeterna.entityInterpolationSteps < 3 && steps >= 2) {
         return Math.min(steps, Math.max(1, Aeterna.entityInterpolationSteps));
      }
      return steps;
   }
}
