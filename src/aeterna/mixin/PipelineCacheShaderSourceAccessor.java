package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The shader source a pipeline cache compiles with (Terrain MDI twins compile against exactly Sodium's sources) and its compiled
// pipelines (RetainedPipelines reads which twins the reload precompiled without compiling anything).
@Mixin(PipelineCache.class)
public interface PipelineCacheShaderSourceAccessor {
   @Accessor("shaderSource")
   ShaderSource aeterna$shaderSource();

   @Accessor("cache")
   Map<RenderPipeline, CompiledRenderPipeline> aeterna$compiled();
}
