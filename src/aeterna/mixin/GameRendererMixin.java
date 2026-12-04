package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FrameStats;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.MotionProbe;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.TextLayoutCache;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
   @Shadow
   @Final
   private SubmitNodeStorage handAndScreenSubmitNodeStorage;

   @Inject(method = "render()V", at = @At("HEAD"))
   private void aeterna$newFrame(CallbackInfo ci) {
      RenderStateCache.newFrame();
      TextLayoutCache.newFrame();
      VertexReplay.newFrame();
      SubmitReplay.newFrame();
      MotionProbe.newFrame();
      FrameWatch.newFrame();
      FrameStats.recordFrame();
   }

   @WrapMethod(method = "renderItemInHand")
   private void aeterna$gpuHandItemPass(
      CameraRenderState camera, PlayerRenderState player, GpuTextureView depthTexture, Operation<Void> original
   ) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained) {
         original.call(camera, player, depthTexture);
         return;
      }
      ItemGpuBatchManager.beginHandPass(this.handAndScreenSubmitNodeStorage);
      try {
         original.call(camera, player, depthTexture);
      } finally {
         ItemGpuBatchManager.endHandPass();
      }
   }
}
