package io.github.aeterna.mixin;

import io.github.aeterna.latency.SwingTrace;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// SwingTrace: an attack is processed (the client tick after the press): a trace starts
@Mixin(Minecraft.class)
abstract class SwingTraceAttackMixin {
   @Inject(method = "startAttack", at = @At("HEAD"))
   private void aeterna$traceAttack(CallbackInfoReturnable<Boolean> cir) {
      SwingTrace.attack();
   }
}
