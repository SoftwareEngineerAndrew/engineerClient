package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import com.mojang.renderpearl.api.textures.GpuTextureView; import io.github.aeterna.*; import io.github.aeterna.gpu.*; import io.github.aeterna.prof.AeternaProfiler; import net.minecraft.client.DeltaTracker; import net.minecraft.client.renderer.*; import net.minecraft.client.renderer.state.level.*; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
abstract class GameRendererMixin {
   @Shadow @Final private SubmitNodeStorage handAndScreenSubmitNodeStorage;

   @Unique
   private long aeterna$extractStartNs;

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

   @Inject(method = "render()V", at = @At("HEAD"))
   private void aeterna$newFrame(CallbackInfo ci) {
      RenderStateCache.newFrame(); TextLayoutCache.newFrame(); VertexReplay.newFrame();
      SubmitReplay.newFrame(); MotionProbe.newFrame(); FrameStats.recordFrame();
      GpuTextures.newFrame(); GpuClock.frameBegin();
   }

   @Inject(method = "render()V", at = @At("RETURN"))
   private void aeterna$endGameRender(CallbackInfo ci) { FrameWatch.markGameRenderDone(); GpuClock.frameEnd(); }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/LevelRenderer;blitEntityOutline()V"), require = 0)
   private void aeterna$gpuOutlineBlit(CallbackInfo ci) { GpuClock.mark(GpuClock.OUTLINE); }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V"), require = 0)
   private void aeterna$gpuPostEffects(CallbackInfo ci) { GpuClock.mark(GpuClock.OTHER); }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V"), require = 0)
   private void aeterna$gpuHud(CallbackInfo ci) { GpuClock.mark(GpuClock.HUD); }

   @Inject(method = "renderItemInHand", at = @At("HEAD"), require = 0)
   private void aeterna$gpuHandBegin(CallbackInfo ci) { GpuClock.enter(GpuClock.HAND); }

   @Inject(method = "renderItemInHand", at = @At("RETURN"), require = 0)
   private void aeterna$gpuHandEnd(CallbackInfo ci) { GpuClock.exit(); }

   @WrapMethod(method = "renderItemInHand")
   private void aeterna$gpuHandItemPass(CameraRenderState cam, PlayerRenderState player, GpuTextureView depth, Operation<Void> orig) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained) { orig.call(cam, player, depth); return; }
      ItemGpuBatchManager.beginHandPass(this.handAndScreenSubmitNodeStorage);
      try { orig.call(cam, player, depth); } finally { ItemGpuBatchManager.endHandPass(); }
   }
}
