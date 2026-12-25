package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.aeterna.gpu.RetainedModelEngine;
import io.github.aeterna.gpu.RetainedPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// A resource reload installed new pipelines: the twins it compiled become the usable ones, then entity render-type decisions and
// bake failures are re-evaluated and retained text slices drop their cached compiled pipelines. Once per reload.
@Mixin(RenderSystem.class)
abstract class RetainedModelPipelineCacheMixin {
   @Inject(method = "setCurrentPipelineCache", at = @At("RETURN"))
   private static void aeterna$retainedModelPipelineCache(PipelineCache pipelineCache, CallbackInfoReturnable<PipelineCache> cir) {
      PipelineCacheShaderSourceAccessor cache = (PipelineCacheShaderSourceAccessor)(Object)pipelineCache;
      RetainedPipelines.onPipelineCacheChanged(cache == null ? null : cache.aeterna$compiled(), cache == null ? null : cache.aeterna$shaderSource());
      RetainedModelEngine.onPipelineCacheChanged();
      io.github.aeterna.gpu.RetainedTextEngine.onPipelinesReloaded();
   }
}
