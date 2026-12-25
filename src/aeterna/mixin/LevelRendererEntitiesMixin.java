package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.blaze3d.resource.GraphicsResourceAllocator;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererEntitiesMixin {
   @Shadow
   @Final
   private SubmitNodeStorage submitNodeStorage;

   @WrapMethod(method = "render")
   private void aeterna$scopeLevelPass(
      GraphicsResourceAllocator allocator,
      boolean renderOutline,
      CameraRenderState camera,
      GpuBufferSlice terrainFog,
      Vector4f fogColor,
      boolean renderSky,
      boolean chunkBorders,
      Operation<Void> original
   ) {
      GpuRegionBatchManager.setActiveLevelStorage(this.submitNodeStorage);
      try {
         original.call(allocator, renderOutline, camera, terrainFog, fogColor, renderSky, chunkBorders);
      } finally {
         GpuRegionBatchManager.setActiveLevelStorage(null);
      }
   }

   @Inject(method = "submitEntities", at = @At("RETURN"))
   private void aeterna$submitRetainedDynamic(
      PoseStack poseStack, LevelRenderState renderState, SubmitNodeCollector collector, CallbackInfo ci
   ) {
      SpatialVisibilityCache.submitRetainedDynamicParts(poseStack, renderState.cameraRenderState, collector);
   }
}
