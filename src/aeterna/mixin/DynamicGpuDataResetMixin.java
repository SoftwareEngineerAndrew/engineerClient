package io.github.aeterna.mixin;

import io.github.aeterna.gpu.FrameMatrixPool;
import net.minecraft.client.renderer.DynamicGpuData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The dynamic storages drop their last-written value (the dedupe reference to our matrix copies) here: FrameMatrixPool frees them.
// require = 0: without it the pool never starts and every copy stays a fresh allocation, as before.
@Mixin(DynamicGpuData.class)
abstract class DynamicGpuDataResetMixin {
   @Inject(method = "reset", at = @At("RETURN"), require = 0)
   private void aeterna$freeMatrixCopies(CallbackInfo ci) {
      FrameMatrixPool.onDynamicReset();
   }
}
