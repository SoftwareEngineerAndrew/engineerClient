package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.pipeline.ShaderSource;
import io.github.aeterna.gpu.TwinShaders;
import net.minecraft.client.renderer.ShaderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Every retained twin vertex shader is generated from the live (resource-pack overridable) vanilla source of the same reload
// (TwinShaders). The reload's shader source is wrapped where the pipelines are precompiled and where the new PipelineCache keeps
// it; every other shader passes through. Once per reload, not a hot path.
@Mixin(ShaderManager.class)
abstract class TwinShaderSourceMixin {
   @ModifyVariable(method = "compilePipelines", at = @At("HEAD"), argsOnly = true)
   private static ShaderSource aeterna$twinSource(ShaderSource source) {
      return TwinShaders.wrap(source);
   }

   @ModifyArg(
      method = "apply",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/blaze3d/pipeline/PipelineCache;<init>(Lcom/mojang/renderpearl/api/device/GpuDevice;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;)V"
      ),
      index = 1
   )
   private ShaderSource aeterna$twinCacheSource(ShaderSource source) {
      return TwinShaders.wrap(source);
   }
}
