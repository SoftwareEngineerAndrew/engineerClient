package io.github.aeterna.mixin;
import io.github.aeterna.Aeterna; import io.github.aeterna.culling.SpatialVisibilityCache; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.decoration.ArmorStand; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LivingEntity.class)
abstract class LivingEntityTickMixin {
   @Inject(method = "tick", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipStationaryClientArmorStandTick(CallbackInfo ci) {
      if (!Aeterna.enabled || !((Object)this instanceof ArmorStand s) || !s.level().isClientSide()) return;
      boolean posRotUnchanged = s.getX() == s.xo && s.getY() == s.yo && s.getZ() == s.zo
         && s.getYRot() == s.yRotO && s.getXRot() == s.xRotO && s.yHeadRot == s.yHeadRotO && s.yBodyRot == s.yBodyRotO;
      boolean noCombatOrEffects = s.hurtTime == 0 && s.deathTime == 0 && !s.isOnFire() && s.getActiveEffects().isEmpty();
      if (SpatialVisibilityCache.canSkipClientArmorStandTick(s.isMarker() || s.isInvisible(), s.isNoGravity(), s.tickCount,
         s.isVehicle() || s.isPassenger() || s.isRemoved(), s.isInterpolating(), s.getDeltaMovement().lengthSqr(), posRotUnchanged, noCombatOrEffects)) ci.cancel();
   }
}
