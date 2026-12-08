package io.github.aeterna.mixin;
import io.github.aeterna.Aeterna; import java.util.concurrent.ThreadFactory; import net.minecraft.server.network.EventLoopGroupHolder; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(EventLoopGroupHolder.class)
abstract class EventLoopGroupHolderMixin {
   @Shadow @Final private String type;

   @Inject(method = "createThreadFactory", at = @At("RETURN"), cancellable = true)
   private void aeterna$prioritizeNetworkThreads(CallbackInfoReturnable<ThreadFactory> cir) {
      if (!Aeterna.enabled || !Aeterna.highPriorityNetworkThread || "Local".equalsIgnoreCase(this.type)) return;
      ThreadFactory base = cir.getReturnValue();
      if (base != null) cir.setReturnValue(r -> { Thread t = base.newThread(r); t.setPriority(Math.min(Thread.MAX_PRIORITY, 8)); return t; });
   }
}
