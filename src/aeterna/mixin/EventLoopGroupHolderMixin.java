package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.NetTuning;
import io.github.aeterna.Tunables;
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
      if ("Local".equalsIgnoreCase(this.type)) {
         return;
      }
      ThreadFactory base = cir.getReturnValue();
      if (base == null) {
         return;
      }
      // decided per thread: netty starts loop threads lazily
      cir.setReturnValue(runnable -> {
         Thread t = base.newThread(runnable);
         if (Aeterna.enabled && Aeterna.highPriorityNetworkThread) {
            int prio = Math.max(Thread.MIN_PRIORITY, Math.min(Thread.MAX_PRIORITY, Tunables.nettyThreadPriority));
            t.setPriority(prio);
            NetTuning.lastThreadPriority = prio;
            NetTuning.threadsPrioritized.incrementAndGet();
         } else {
            NetTuning.threadsDefault.incrementAndGet();
         }
         return t;
      });
   }
}
