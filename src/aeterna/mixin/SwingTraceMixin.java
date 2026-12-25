package io.github.aeterna.mixin;

import io.github.aeterna.latency.SwingTrace;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.component.SwingAnimation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// SwingTrace: did the local player's swing start (startIfAble's answer), and when. Per swing, never per frame.
@Mixin(LivingEntity.class)
abstract class SwingTraceMixin {
   @Inject(method = "swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z", at = @At("RETURN"))
   private void aeterna$traceSwing(InteractionHand hand, SwingAnimation animation, boolean broadcast, CallbackInfoReturnable<Boolean> cir) {
      SwingTrace.swing(this, hand, cir.getReturnValueZ());
   }
}
