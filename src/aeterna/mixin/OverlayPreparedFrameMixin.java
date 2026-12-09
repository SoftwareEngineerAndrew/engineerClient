package io.github.aeterna.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.aeterna.gpu.GpuPassPhase;
import io.github.aeterna.gpu.GpuPassState;
import io.github.aeterna.Aeterna;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.gpu.OverlayGpuBatchManager;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// Retained world overlays (OverlayGpuBatchManager) in the level frame's passes. Depth overlays after the phase's own draws (opaque:
// order-free; OIT: order-independent), see-through ones at HEAD of executeSeeThrough (old NoDepthSubmit sorted first there:
// distanceToCameraSq = MAX). hasAnySeeThrough must report them or LevelRenderer skips the see-through pass entirely.
@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedFrame")
abstract class OverlayPreparedFrameMixin {
   @Unique
   private static final GpuPassState EC_OVERLAY_PASS_STATE = new GpuPassState();

   @Shadow
   private SubmitNodeStorage submitNodeStorage;

   @Unique
   private boolean ec$overlayFrame(GpuPassPhase phase) {
      return OverlayGpuBatchManager.hasPhase(phase) && GpuRegionBatchManager.isActiveLevelStorage(this.submitNodeStorage);
   }

   @Unique
   private static void ec$begin(RenderPass pass) {
      EC_OVERLAY_PASS_STATE.reset();
      ScissorState scissor = RenderSystem.getScissorStateForRenderTypeDraws();
      if (scissor.enabled()) {
         pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
      } else {
         pass.disableScissor();
      }
      RenderSystem.bindDefaultUniforms(pass);
   }

   @Inject(method = "executeSolid", at = @At("RETURN"))
   private void ec$overlaySolid(RenderPass pass, CallbackInfo ci) {
      if (this.ec$overlayFrame(GpuPassPhase.SOLID)) {
         ec$begin(pass);
         OverlayGpuBatchManager.executePhase(GpuPassPhase.SOLID, null, pass, EC_OVERLAY_PASS_STATE);
      }
   }

   @Inject(method = "executeTranslucent", at = @At("RETURN"))
   private void ec$overlayTranslucent(RenderPass pass, CallbackInfo ci) {
      if (this.ec$overlayFrame(GpuPassPhase.TRANSLUCENT)) {
         ec$begin(pass);
         OverlayGpuBatchManager.executePhase(GpuPassPhase.TRANSLUCENT, null, pass, EC_OVERLAY_PASS_STATE);
      }
   }

   @Inject(method = "executeOit", at = @At("RETURN"))
   private void ec$overlayOit(OitStage stage, RenderPass pass, CallbackInfo ci) {
      if (this.ec$overlayFrame(GpuPassPhase.OIT)) {
         ec$begin(pass);
         OverlayGpuBatchManager.executePhase(GpuPassPhase.OIT, stage, pass, EC_OVERLAY_PASS_STATE);
      }
   }

   @Inject(method = "executeSeeThrough", at = @At("HEAD"))
   private void ec$overlaySeeThrough(RenderPass pass, CallbackInfo ci) {
      if (this.ec$overlayFrame(GpuPassPhase.SEE_THROUGH)) {
         ec$begin(pass);
         OverlayGpuBatchManager.executePhase(GpuPassPhase.SEE_THROUGH, null, pass, EC_OVERLAY_PASS_STATE);
      }
      // retained see-through text (labels, name tags through walls) after the overlays: vanilla sorts NoDepthSubmit (distance MAX) first
      if (this.ec$hologramSeeThrough()) {
         ec$begin(pass);
         HologramGpuBatchManager.executePhase(GpuPassPhase.SEE_THROUGH, null, pass, EC_OVERLAY_PASS_STATE);
      }
   }

   @Unique
   private boolean ec$hologramSeeThrough() {
      return Aeterna.enabled && Aeterna.gpuRetained && HologramGpuBatchManager.hasPhase(GpuPassPhase.SEE_THROUGH)
         && GpuRegionBatchManager.isActiveLevelStorage(this.submitNodeStorage);
   }

   @Inject(method = "hasAnySeeThrough", at = @At("HEAD"), cancellable = true)
   private void ec$overlayHasSeeThrough(CallbackInfoReturnable<Boolean> cir) {
      if (this.ec$overlayFrame(GpuPassPhase.SEE_THROUGH) || this.ec$hologramSeeThrough()) {
         cir.setReturnValue(true);
      }
   }

   @Inject(method = "isEmpty", at = @At("HEAD"), cancellable = true)
   private void ec$overlayNotEmpty(CallbackInfoReturnable<Boolean> cir) {
      if (GpuRegionBatchManager.isActiveLevelStorage(this.submitNodeStorage)
         && (OverlayGpuBatchManager.hasPhase(GpuPassPhase.SOLID)
            || OverlayGpuBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT)
            || OverlayGpuBatchManager.hasPhase(GpuPassPhase.OIT)
            || OverlayGpuBatchManager.hasPhase(GpuPassPhase.SEE_THROUGH)
            || (Aeterna.enabled && Aeterna.gpuRetained && HologramGpuBatchManager.hasPhase(GpuPassPhase.SEE_THROUGH)))) {
         cir.setReturnValue(false);
      }
   }
}
