package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Terrain MDI (TerrainMdiPipelines): the shader source a pipeline cache compiles with, so the MDI twins of Sodium's terrain
// pipelines compile against exactly the sources (resource packs included) Sodium's own pipelines use.
@Mixin(PipelineCache.class)
public interface PipelineCacheShaderSourceAccessor {
   @Accessor("shaderSource")
   ShaderSource aeterna$shaderSource();
}
