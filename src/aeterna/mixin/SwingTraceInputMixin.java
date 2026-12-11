package io.github.aeterna.mixin;

import io.github.aeterna.latency.SwingTrace;
import net.minecraft.client.MouseHandler;
import net.minecraft.client.input.MouseButtonInfo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// SwingTrace: when the mouse press arrived (action 1 = press), so the trace shows the wait until startAttack's tick
@Mixin(MouseHandler.class)
abstract class SwingTraceInputMixin {
   @Inject(method = "onButton", at = @At("HEAD"))
   private void aeterna$tracePress(long window, MouseButtonInfo info, int action, CallbackInfo ci) {
      if (action == 1) {
         SwingTrace.press(info.button());
      }
   }
}
