package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.pipeline.ShaderSource;
import io.github.aeterna.gpu.EntityTwinShaders;
import net.minecraft.client.renderer.ShaderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Project J: the entity / outline twin vertex shaders are generated from the live (resource-pack overridable) core/entity and
// core/rendertype_outline sources of the same reload (EntityTwinShaders). The reload's shader source is wrapped where the
// pipelines are precompiled and where the new PipelineCache keeps it for later compiles; every other shader passes through.
// Once per reload, not a hot path.
@Mixin(ShaderManager.class)
abstract class EntityTwinShaderSourceMixin {
   @ModifyVariable(method = "compilePipelines", at = @At("HEAD"), argsOnly = true)
   private static ShaderSource aeterna$entityTwinSource(ShaderSource source) {
      return EntityTwinShaders.wrap(source);
   }

   @ModifyArg(
      method = "apply",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/blaze3d/pipeline/PipelineCache;<init>(Lcom/mojang/renderpearl/api/device/GpuDevice;Lcom/mojang/renderpearl/api/pipeline/ShaderSource;)V"
      ),
      index = 1
   )
   private ShaderSource aeterna$entityTwinCacheSource(ShaderSource source) {
      return EntityTwinShaders.wrap(source);
   }
}
