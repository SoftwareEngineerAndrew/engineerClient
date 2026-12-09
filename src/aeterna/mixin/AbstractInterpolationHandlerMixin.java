package io.github.aeterna.mixin;

import io.github.aeterna.MobInterpolation;
import net.minecraft.world.entity.AbstractInterpolationHandler;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Mob Smoothness: every client handler (Stepped for living entities, Linear for orbs / bobbers / minecarts / boats) keeps the step
// count vanilla gave it, so the mode can be applied to and reverted on existing entities at any time. Runs once per entity spawn.
@Mixin(AbstractInterpolationHandler.class)
abstract class AbstractInterpolationHandlerMixin implements MobInterpolation.Handler {
   @Shadow
   @Final
   protected Entity entity;

   @Shadow
   protected int interpolationSteps;

   @Unique
   private int aeterna$vanillaSteps;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$retarget(Entity entity, int interpolationSteps, CallbackInfo ci) {
      this.aeterna$vanillaSteps = interpolationSteps;
      this.interpolationSteps = MobInterpolation.onHandlerCreated(entity, interpolationSteps);
   }

   @Override
   public int aeterna$vanillaSteps() {
      return this.aeterna$vanillaSteps;
   }

   @Override
   public int aeterna$steps() {
      return this.interpolationSteps;
   }

   @Override
   public void aeterna$setSteps(int steps) {
      this.interpolationSteps = steps;
   }
}
