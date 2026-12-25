package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.ProfPhases;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: splits GUI extract out of GameRenderer.extract and times the GUI draw / post effects inside render().
@Mixin(GameRenderer.class)
abstract class ProfGameRendererPhasesMixin {
   private static final String GUI_EXTRACT = "Lnet/minecraft/client/gui/Gui;extractRenderState(Lnet/minecraft/client/DeltaTracker;ZZ)V";
   private static final String GUI_RENDER = "Lnet/minecraft/client/gui/render/GuiRenderer;render()V";
   private static final String POST = "Lnet/minecraft/client/renderer/GameRenderer;applyPostEffects()V";

   @Inject(method = "extract", at = @At(value = "INVOKE", target = GUI_EXTRACT), require = 0)
   private void aeterna$guiExtractBegin(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
      AeternaProfiler.phaseBegin(ProfPhases.EXTRACT_GUI);
   }

   @Inject(method = "extract", at = @At(value = "INVOKE", target = GUI_EXTRACT, shift = At.Shift.AFTER), require = 0)
   private void aeterna$guiExtractEnd(DeltaTracker delta, boolean renderLevel, CallbackInfo ci) {
      AeternaProfiler.phaseEnd(ProfPhases.EXTRACT_GUI);
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = GUI_RENDER), require = 0)
   private void aeterna$guiRenderBegin(CallbackInfo ci) {
      AeternaProfiler.phaseBegin(ProfPhases.GUI_RENDER);
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = GUI_RENDER, shift = At.Shift.AFTER), require = 0)
   private void aeterna$guiRenderEnd(CallbackInfo ci) {
      AeternaProfiler.phaseEnd(ProfPhases.GUI_RENDER);
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = POST), require = 0)
   private void aeterna$postBegin(CallbackInfo ci) {
      AeternaProfiler.phaseBegin(ProfPhases.POST_EFFECTS);
   }

   @Inject(method = "render()V", at = @At(value = "INVOKE", target = POST, shift = At.Shift.AFTER), require = 0)
   private void aeterna$postEnd(CallbackInfo ci) {
      AeternaProfiler.phaseEnd(ProfPhases.POST_EFFECTS);
   }

   @Inject(method = "resize", at = @At("HEAD"), require = 0)
   private void aeterna$resizeEvent(int width, int height, CallbackInfo ci) {
      AeternaProfiler.event("resize", width + "x" + height, false);
   }
}
