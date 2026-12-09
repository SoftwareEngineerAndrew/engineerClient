package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.aeterna.gpu.RetainedModelEngine;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// A resource reload installed new pipelines: entity render-type decisions and bake failures are re-evaluated, retained text
// slices drop their cached compiled pipelines. Once per reload.
@Mixin(RenderSystem.class)
abstract class RetainedModelPipelineCacheMixin {
   @Inject(method = "setCurrentPipelineCache", at = @At("RETURN"))
   private static void aeterna$retainedModelPipelineCache(PipelineCache pipelineCache, CallbackInfoReturnable<PipelineCache> cir) {
      RetainedModelEngine.onPipelineCacheChanged();
      io.github.aeterna.gpu.RetainedTextEngine.onPipelinesReloaded();
   }
}
