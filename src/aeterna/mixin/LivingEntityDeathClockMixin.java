package io.github.aeterna.mixin;

import io.github.aeterna.latency.DeathClock;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// L06 (DeathClock): anchor the client health sync that makes the entity dead; cleared if it lives again
@Mixin(LivingEntity.class)
abstract class LivingEntityDeathClockMixin implements DeathClock.Anchored {
   @Shadow @Final private static EntityDataAccessor<Float> DATA_HEALTH_ID;
   @Shadow public int deathTime;

   @Shadow public abstract float getHealth();

   @Unique private long aeterna$deathAnchorNs;

   @Inject(method = "onSyncedDataUpdated", at = @At("TAIL"))
   private void aeterna$anchorDeath(EntityDataAccessor<?> accessor, CallbackInfo ci) {
      if (!DATA_HEALTH_ID.equals(accessor) || !((LivingEntity)(Object)this).level().isClientSide()) {
         return;
      }
      if (this.getHealth() <= 0.0F) {
         if (this.deathTime == 0 && this.aeterna$deathAnchorNs == 0L) {
            this.aeterna$deathAnchorNs = System.nanoTime();
            DeathClock.anchored++;
         }
      } else if (this.aeterna$deathAnchorNs != 0L) {
         this.aeterna$deathAnchorNs = 0L;
         DeathClock.revived++;
      }
   }

   @Override
   public long aeterna$deathAnchorNs() {
      return this.aeterna$deathAnchorNs;
   }

   @Override
   public void aeterna$clearDeathAnchor() {
      this.aeterna$deathAnchorNs = 0L;
   }
}
