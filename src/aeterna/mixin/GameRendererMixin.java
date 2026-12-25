package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FrameStats;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.GpuClock;
import io.github.aeterna.MotionProbe;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.TextLayoutCache;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.GpuTextures;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.latency.MouseLateLatch;
import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
   @Shadow
   @Final
   private Minecraft minecraft;

   @Shadow
   @Final
   private SubmitNodeStorage handAndScreenSubmitNodeStorage;

   @Unique
   private long aeterna$extractStartNs;

   @Unique
   private long aeterna$guiRenderStartNs;

   @Unique
   private long aeterna$worldStartNs;

   @Inject(method = "extract", at = @At("HEAD"))
   private void aeterna$beginExtractWatch(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
      this.aeterna$extractStartNs = (FrameWatch.running() || AeternaProfiler.active) ? System.nanoTime() : 0L;
   }

   @Inject(method = "extract", at = @At("RETURN"))
   private void aeterna$endExtractWatch(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
      if (this.aeterna$extractStartNs != 0L) {
         long dt = System.nanoTime() - this.aeterna$extractStartNs;
         FrameWatch.recordExtractNs(dt);
         AeternaProfiler.recordExtractTotalNs(dt);
         this.aeterna$extractStartNs = 0L;
      }
   }

   @Inject(
      method = "extract",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Gui;extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V")
   )
   private void aeterna$lateLatchGuiCursor(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
      if (Aeterna.enabled) {
         MouseLateLatch.latchGuiMotion(this.minecraft);
      }
   }

   @Inject(method = "renderLevel", at = @At("HEAD"))
   private void aeterna$beginWorldWatch(CallbackInfo ci) {
      this.aeterna$worldStartNs = (FrameWatch.running() || AeternaProfiler.active) ? System.nanoTime() : 0L;
   }

   @Inject(method = "renderLevel", at = @At("RETURN"))
   private void aeterna$endWorldWatch(CallbackInfo ci) {
      if (this.aeterna$worldStartNs != 0L) {
         long dt = System.nanoTime() - this.aeterna$worldStartNs;
         FrameWatch.recordWorldNs(dt);
         AeternaProfiler.recordWorldSubmitNs(dt);
         this.aeterna$worldStartNs = 0L;
      }
   }

   // prof cpuPhasesAvgMs.guiRender: GuiRenderer.render (the GUI's draw submission after the world); require = 0 because a mod that
   // @Redirects this call would hide it, which then shows as guiRender 0 rather than a crash
   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"), require = 0)
   private void aeterna$beginGuiRender(CallbackInfo ci) {
      this.aeterna$guiRenderStartNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(
      method = "render()V",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V", shift = At.Shift.AFTER),
      require = 0
   )
   private void aeterna$endGuiRender(CallbackInfo ci) {
      if (this.aeterna$guiRenderStartNs != 0L) {
         AeternaProfiler.recordGuiRenderNs(System.nanoTime() - this.aeterna$guiRenderStartNs);
         this.aeterna$guiRenderStartNs = 0L;
      }
   }

   @Inject(method = "render()V", at = @At("HEAD"))
   private void aeterna$newFrame(CallbackInfo ci) {
      RenderStateCache.newFrame();
      TextLayoutCache.newFrame();
      VertexReplay.newFrame();
      SubmitReplay.newFrame();
      MotionProbe.newFrame();
      FrameStats.recordFrame();
      GpuTextures.newFrame();
      GpuClock.frameBegin();
   }

   @Inject(method = "render()V", at = @At("RETURN"))
   private void aeterna$endGameRender(CallbackInfo ci) {
      FrameWatch.markGameRenderDone();
      GpuClock.frameEnd();
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;blitEntityOutline()V"), require = 0)
   private void aeterna$gpuOutlineBlit(CallbackInfo ci) {
      GpuClock.mark(GpuClock.OUTLINE);
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V"), require = 0)
   private void aeterna$gpuPostEffects(CallbackInfo ci) {
      GpuClock.mark(GpuClock.OTHER);
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"), require = 0)
   private void aeterna$gpuHud(CallbackInfo ci) {
      GpuClock.mark(GpuClock.HUD);
   }

   @Inject(method = "renderItemInHand", at = @At("HEAD"), require = 0)
   private void aeterna$gpuHandBegin(CallbackInfo ci) {
      GpuClock.enter(GpuClock.HAND);
   }

   @Inject(method = "renderItemInHand", at = @At("RETURN"), require = 0)
   private void aeterna$gpuHandEnd(CallbackInfo ci) {
      GpuClock.exit();
   }

   @WrapMethod(method = "renderItemInHand")
   private void aeterna$gpuHandItemPass(
      CameraRenderState camera, PlayerRenderState player, GpuTextureView depthTexture, Operation<Void> original
   ) {
      if (!Aeterna.enabled) {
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
