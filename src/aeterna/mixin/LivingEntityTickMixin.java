package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.culling.SpatialVisibilityCache;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class LivingEntityTickMixin {
   @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipStationaryClientArmorStandTick(CallbackInfo ci) {
      // inside Minecraft.tick: a throw falls back to the vanilla tick
      try {
         this.aeterna$skipCheck(ci);
      } catch (Throwable t) {
         io.github.aeterna.HookGuard.failed(io.github.aeterna.HookGuard.ARMOR_STAND_TICK_SKIP, t);
      }
   }

   @org.spongepowered.asm.mixin.Unique
   private void aeterna$skipCheck(CallbackInfo ci) {
      if (!Aeterna.enabled || !((Object)this instanceof ArmorStand stand) || !stand.level().isClientSide()) {
         return;
      }
      boolean invisibleOrMarker = stand.isMarker() || stand.isInvisible();
      boolean posRotUnchanged = stand.getX() == stand.xo
         && stand.getY() == stand.yo
         && stand.getZ() == stand.zo
         && stand.getYRot() == stand.yRotO
         && stand.getXRot() == stand.xRotO
         && stand.yHeadRot == stand.yHeadRotO
         && stand.yBodyRot == stand.yBodyRotO;
      boolean noCombatOrEffects = stand.hurtTime == 0
         && stand.deathTime == 0
         && !stand.isOnFire()
         && stand.getActiveEffects().isEmpty();
      if (SpatialVisibilityCache.canSkipClientArmorStandTick(
         invisibleOrMarker,
         stand.isNoGravity(),
         stand.tickCount,
         stand.isVehicle() || stand.isPassenger() || stand.isRemoved(),
         stand.isInterpolating(),
         stand.getDeltaMovement().lengthSqr(),
         posRotUnchanged,
         noCombatOrEffects
      )) {
         ci.cancel();
      }
   }
}
