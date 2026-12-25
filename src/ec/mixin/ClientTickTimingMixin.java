package com.engineerclient.mixin;

import com.engineerclient.performance.TimedClientTicks;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(targets = "net.fabricmc.fabric.impl.base.event.ArrayBackedEvent", remap = false)
public class ClientTickTimingMixin {
   @ModifyVariable(method = "register(Lnet/minecraft/resources/Identifier;Ljava/lang/Object;)V", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
   private Object engineerclient$timeClientTick(Object listener) {
      return TimedClientTicks.wrap(this, listener);
   }
}
