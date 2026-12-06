package io.github.aeterna.mixin;

import io.github.aeterna.GpuClock;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// GpuClock marks at the world's pass boundaries; Sodium terrain also goes through ChunkSectionsToRender.renderGroup
@Mixin(LevelRenderer.class)
abstract class GpuPassLevelMixin {
   private static final String TERRAIN = "Lnet/minecraft/client/renderer/chunk/ChunkSectionsToRender;renderGroup(Lnet/minecraft/client/renderer/chunk/ChunkSectionLayerGroup;Lcom/mojang/renderpearl/api/commands/RenderPass;Lcom/mojang/renderpearl/api/textures/GpuSampler;Lcom/mojang/renderpearl/api/textures/GpuTextureView;Z)V";
   private static final String FRAME = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;";

   @Inject(method = "render", at = @At("HEAD"), require = 0)
   private void aeterna$gpuWorld(CallbackInfo ci) {
      GpuClock.mark(GpuClock.WORLD);
   }

   @Inject(method = "render", at = @At("RETURN"), require = 0)
   private void aeterna$gpuWorldDone(CallbackInfo ci) {
      GpuClock.mark(GpuClock.OTHER);
   }

   @Inject(method = {"executeSolid", "executeClassicTransparency"}, at = @At(value = "INVOKE", target = TERRAIN), require = 0)
   private void aeterna$gpuTerrain(CallbackInfo ci) {
      GpuClock.mark(GpuClock.TERRAIN);
   }

   @Inject(
      method = {"executeSolid", "executeClassicTransparency"},
      at = {
         @At(value = "INVOKE", target = FRAME + "executeSolid(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"),
         @At(value = "INVOKE", target = FRAME + "executeTranslucent(Lcom/mojang/renderpearl/api/commands/RenderPass;)V"),
         @At(value = "INVOKE", target = FRAME + "executeTranslucentAfterTerrain(Lcom/mojang/renderpearl/api/commands/RenderPass;)V")
      },
      require = 0
   )
   private void aeterna$gpuEntities(CallbackInfo ci) {
      GpuClock.mark(GpuClock.ENTITIES);
   }

   @Inject(method = "executeClassicTransparency", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/CloudRenderer;render(Lnet/minecraft/client/CloudStatus;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"), require = 0)
   private void aeterna$gpuClouds(CallbackInfo ci) {
      GpuClock.mark(GpuClock.CLOUDS);
   }

   @Inject(method = "executeClassicTransparency", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;render(Lnet/minecraft/client/renderer/state/level/WeatherRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;)V"), require = 0)
   private void aeterna$gpuWeather(CallbackInfo ci) {
      GpuClock.mark(GpuClock.WEATHER);
   }

   @Inject(method = "executeClassicTransparency", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/WorldBorderRenderer;render(Lnet/minecraft/client/renderer/state/level/WorldBorderRenderState;Lcom/mojang/renderpearl/api/commands/RenderPass;Lnet/minecraft/world/phys/Vec3;D)V"), require = 0)
   private void aeterna$gpuBorder(CallbackInfo ci) {
      GpuClock.mark(GpuClock.WORLD);
   }

   @Inject(method = "executeOit", at = @At("HEAD"), require = 0)
   private void aeterna$gpuOit(CallbackInfo ci) {
      GpuClock.mark(GpuClock.TRANSLUCENT);
   }

   @Inject(method = "executeOutline", at = @At("HEAD"), require = 0)
   private void aeterna$gpuOutline(CallbackInfo ci) {
      GpuClock.mark(GpuClock.OUTLINE);
   }

   @Inject(method = {"executeSeeThrough", "executeAlwaysOnTop"}, at = @At("HEAD"), require = 0)
   private void aeterna$gpuHighlight(CallbackInfo ci) {
      GpuClock.mark(GpuClock.HIGHLIGHT);
   }
}
