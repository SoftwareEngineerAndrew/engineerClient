package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.aeterna.gpu.OverlayGpuBatchManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Resource reload swaps the pipeline cache: retained overlays look their compiled pipelines up again (a failed one is not retried
// every frame, so it must be retried here).
@Mixin(RenderSystem.class)
abstract class OverlayPipelineCacheMixin {
   @Inject(method = "setCurrentPipelineCache", at = @At("HEAD"))
   private static void ec$overlayPipelineCache(PipelineCache pipelineCache, CallbackInfoReturnable<PipelineCache> cir) {
      OverlayGpuBatchManager.onPipelineCacheChanged();
   }
}
