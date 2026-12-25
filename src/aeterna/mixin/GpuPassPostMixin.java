package io.github.aeterna.mixin;

import io.github.aeterna.GpuClock;
import net.minecraft.client.renderer.PostPass;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// lambda$addToFrame$1 = the frame-graph body of one post pass (level post chains, menu blur, spectator effects)
@Mixin(PostPass.class)
abstract class GpuPassPostMixin {
   @Inject(method = "lambda$addToFrame$1", at = @At("HEAD"), require = 0)
   private void aeterna$gpuPostBegin(CallbackInfo ci) {
      GpuClock.enter(GpuClock.POST);
   }

   @Inject(method = "lambda$addToFrame$1", at = @At("RETURN"), require = 0)
   private void aeterna$gpuPostEnd(CallbackInfo ci) {
      GpuClock.exit();
   }
}
