package io.github.aeterna.mixin;

import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The shader source and device a pipeline cache compiles with and its compiled pipelines.
@Mixin(PipelineCache.class)
public interface PipelineCacheShaderSourceAccessor {
   @Accessor("device")
   GpuDevice aeterna$device();

   @Accessor("shaderSource")
   ShaderSource aeterna$shaderSource();

   @Accessor("cache")
   Map<RenderPipeline, CompiledRenderPipeline> aeterna$compiled();
}
