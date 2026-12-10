package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.pipeline.PipelineCache;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import io.github.aeterna.gpu.PackDisablerShaders;
import io.github.aeterna.gpu.TwinShaders;
import net.minecraft.client.renderer.ShaderManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Every retained twin vertex shader is generated from the live (resource-pack overridable) vanilla source of the same reload
// (TwinShaders). Pack Disabler shader overrides also precompile their alternate variant before RenderSystem installs the cache.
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

   @Inject(method = "apply", at = @At("HEAD"))
   private void aeterna$closePrevInactivePdShaders(CallbackInfo ci) {
      PackDisablerShaders.closeInactive(false);
   }

   @WrapOperation(
      method = "apply",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/blaze3d/systems/RenderSystem;setCurrentPipelineCache(Lcom/mojang/blaze3d/pipeline/PipelineCache;)Lcom/mojang/blaze3d/pipeline/PipelineCache;"
      )
   )
   private PipelineCache aeterna$preparePackDisablerShaders(PipelineCache nextCache, Operation<PipelineCache> original) {
      PackDisablerShaders.onReloadCache(
         nextCache,
         com.engineerclient.render.PackDisablerView.wanted(),
         com.engineerclient.render.PackDisablerView.altTextGroup(),
         com.engineerclient.render.PackDisablerView.altItemGroup()
      );
      return original.call(nextCache);
   }

   @Inject(method = "close", at = @At("HEAD"))
   private void aeterna$closeInactivePdShadersOnShutdown(CallbackInfo ci) {
      PackDisablerShaders.closeInactive(true);
   }
}
