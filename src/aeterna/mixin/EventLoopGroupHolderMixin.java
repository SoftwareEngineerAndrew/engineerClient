package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import java.util.concurrent.ThreadFactory;
import net.minecraft.server.network.EventLoopGroupHolder;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EventLoopGroupHolder.class)
abstract class EventLoopGroupHolderMixin {
   @Shadow
   @Final
   private String type;

   @Inject(method = "createThreadFactory", at = @At("RETURN"), cancellable = true)
   private void aeterna$prioritizeNetworkThreads(CallbackInfoReturnable<ThreadFactory> cir) {
      if (!Aeterna.enabled || !Aeterna.highPriorityNetworkThread || "Local".equalsIgnoreCase(this.type)) {
         return;
      }
      ThreadFactory base = cir.getReturnValue();
      if (base == null) {
         return;
      }
      cir.setReturnValue(runnable -> {
         Thread t = base.newThread(runnable);
         t.setPriority(Math.min(Thread.MAX_PRIORITY, 8));
         return t;
      });
   }
}
