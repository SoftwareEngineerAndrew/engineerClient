package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.aeterna.terrain.TerrainMdiPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Resource reload swaps the pipeline cache and then closes the old one (with its shader sources): in-flight MDI terrain compiles
// against the old sources are finished first, compiled twins closed, and the next draw recompiles them against the new sources.
// Once per reload, not a hot path.
@Mixin(RenderSystem.class)
abstract class TerrainMdiPipelineCacheMixin {
   @Inject(method = "setCurrentPipelineCache", at = @At("HEAD"))
   private static void aeterna$terrainMdiPipelineCache(PipelineCache pipelineCache, CallbackInfoReturnable<PipelineCache> cir) {
      TerrainMdiPipelines.onPipelineCacheChanged(
         pipelineCache, pipelineCache == null ? null : ((PipelineCacheShaderSourceAccessor)(Object)pipelineCache).aeterna$shaderSource()
      );
   }
}
