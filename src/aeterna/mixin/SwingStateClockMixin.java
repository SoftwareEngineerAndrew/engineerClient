package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.latency.SwingClock;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// L02 (SwingClock): the swing read from its start event. Vanilla's fields and restart rules are untouched; only the value the
// renderers read (getAnimation, LivingEntity.getSwingAnimation's one call) is replaced while a clocked swing runs.
@Mixin(targets = "net.minecraft.world.entity.LivingEntity$SwingState")
abstract class SwingStateClockMixin {
   @Shadow private LivingEntity.@Nullable SwingDescription currentSwing;
   @Shadow private float animation;

   @Unique private long aeterna$startNs;
   @Unique private int aeterna$duration;
   @Unique private float aeterna$carry;
   @Unique private LivingEntity.@Nullable SwingDescription aeterna$prev;

   @Inject(method = "start", at = @At("HEAD"))
   private void aeterna$beforeStart(InteractionHand hand, SwingAnimation animation, int duration, CallbackInfo ci) {
      this.aeterna$prev = this.currentSwing;
   }

   @Inject(method = "start", at = @At("TAIL"))
   private void aeterna$afterStart(InteractionHand hand, SwingAnimation animation, int duration, CallbackInfo ci) {
      LivingEntity.SwingDescription now = this.currentSwing;
      float carry = -1f;
      // vanilla keeps its animation only for the same swing (start: equals -> no reset), and wraps it to 1 on the next tick
      if (now != null && now.equals(this.aeterna$prev)) {
         carry = this.aeterna$startNs != 0L && this.aeterna$duration > 0
            ? SwingClock.carryAt(SwingClock.ticksSince(this.aeterna$startNs), this.aeterna$duration, this.aeterna$carry)
            : (this.animation > 0f ? this.animation : -1f);
      }
      this.aeterna$prev = null;
      this.aeterna$carry = carry;
      this.aeterna$duration = now == null ? 0 : now.durationTicks();
      this.aeterna$startNs = System.nanoTime();
      if (carry > 0f) {
         SwingClock.carryStarts++;
      } else {
         SwingClock.freshStarts++;
      }
   }

   @ModifyReturnValue(method = "getAnimation", at = @At("RETURN"))
   private float aeterna$clocked(float vanilla) {
      if (!SwingClock.enabled || this.aeterna$startNs == 0L || this.currentSwing == null || this.aeterna$duration <= 0) {
         return vanilla;
      }
      SwingClock.eventFrames++;
      return SwingClock.value(SwingClock.ticksSince(this.aeterna$startNs), this.aeterna$duration, this.aeterna$carry);
   }
}
