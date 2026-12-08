package io.github.aeterna.mixin;
import com.mojang.blaze3d.systems.*; import com.mojang.renderpearl.api.commands.RenderPass; import io.github.aeterna.Aeterna; import io.github.aeterna.gpu.*; import net.minecraft.client.renderer.SubmitNodeStorage; import net.minecraft.client.renderer.oit.OitStage; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedFrame")
abstract class PreparedFrameGpuMixin {
   private static final GpuPassState AETERNA_PASS_STATE = new GpuPassState();
   @Shadow private SubmitNodeStorage submitNodeStorage;
   @Unique private boolean aeterna$isLevelFrame() { return GpuRegionBatchManager.isActiveLevelStorage(this.submitNodeStorage); }
   @Unique private boolean aeterna$isHandFrame() { return ItemGpuBatchManager.isActiveHandStorage(this.submitNodeStorage); }
   @Unique private boolean aeterna$hasPhase(GpuPassPhase p, boolean holo, boolean item) {
      if (this.aeterna$isLevelFrame()) return GpuRegionBatchManager.hasPhase(p) || RigidGpuBatchManager.hasPhase(p) || (holo && HologramGpuBatchManager.hasPhase(p)) || (item && ItemGpuBatchManager.hasPhase(p));
      return this.aeterna$isHandFrame() && item && ItemGpuBatchManager.hasPhase(p);
   }
   @Unique private void aeterna$execPhase(GpuPassPhase p, @Nullable OitStage stage, RenderPass pass, boolean holo, boolean item) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained || !this.aeterna$hasPhase(p, holo, item)) return;
      AETERNA_PASS_STATE.reset();
      ScissorState s = RenderSystem.getScissorStateForRenderTypeDraws();
      if (s.enabled()) pass.enableScissor(s.x(), s.y(), s.width(), s.height()); else pass.disableScissor();
      RenderSystem.bindDefaultUniforms(pass);
      if (this.aeterna$isLevelFrame()) { GpuRegionBatchManager.executePhase(p, stage, pass, AETERNA_PASS_STATE); RigidGpuBatchManager.executePhase(p, stage, pass, AETERNA_PASS_STATE); if (holo) HologramGpuBatchManager.executePhase(p, stage, pass, AETERNA_PASS_STATE); }
      if (item) ItemGpuBatchManager.executePhase(p, stage, pass, AETERNA_PASS_STATE);
   }
   @Inject(method = "executeSolid", at = @At("RETURN")) private void aeterna$drawSolidRegions(RenderPass p, CallbackInfo ci) { this.aeterna$execPhase(GpuPassPhase.SOLID, null, p, false, true); }
   @Inject(method = "executeTranslucent", at = @At("RETURN")) private void aeterna$drawTranslucentRegions(RenderPass p, CallbackInfo ci) { this.aeterna$execPhase(GpuPassPhase.TRANSLUCENT, null, p, true, true); }
   @Inject(method = "executeWaterMask", at = @At("RETURN")) private void aeterna$drawWaterMaskRegions(RenderPass p, CallbackInfo ci) { this.aeterna$execPhase(GpuPassPhase.WATER_MASK, null, p, false, false); }
   @Inject(method = "executeOutline", at = @At("RETURN")) private void aeterna$drawOutlineRegions(RenderPass p, CallbackInfo ci) { this.aeterna$execPhase(GpuPassPhase.OUTLINE, null, p, false, false); }
   @Inject(method = "executeOit", at = @At("RETURN")) private void aeterna$drawOitRegions(OitStage s, RenderPass p, CallbackInfo ci) { this.aeterna$execPhase(GpuPassPhase.OIT, s, p, true, true); }
   @Inject(method = "hasAnyWaterMask", at = @At("HEAD"), cancellable = true) private void aeterna$hasWaterMask(CallbackInfoReturnable<Boolean> cir) { if (Aeterna.enabled && Aeterna.gpuRetained && this.aeterna$isLevelFrame() && this.aeterna$hasPhase(GpuPassPhase.WATER_MASK, false, false)) cir.setReturnValue(true); }
   @Inject(method = "hasAnyOutline", at = @At("HEAD"), cancellable = true) private void aeterna$hasOutline(CallbackInfoReturnable<Boolean> cir) { if (Aeterna.enabled && Aeterna.gpuRetained && this.aeterna$isLevelFrame() && this.aeterna$hasPhase(GpuPassPhase.OUTLINE, false, false)) cir.setReturnValue(true); }
   @Inject(method = "isEmpty", at = @At("HEAD"), cancellable = true) private void aeterna$notEmpty(CallbackInfoReturnable<Boolean> cir) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained) return;
      if (this.aeterna$isLevelFrame() && (this.aeterna$hasPhase(GpuPassPhase.SOLID, false, true) || this.aeterna$hasPhase(GpuPassPhase.TRANSLUCENT, true, true) || this.aeterna$hasPhase(GpuPassPhase.OIT, true, true) || this.aeterna$hasPhase(GpuPassPhase.WATER_MASK, false, false) || this.aeterna$hasPhase(GpuPassPhase.OUTLINE, false, false))) cir.setReturnValue(false);
      else if (this.aeterna$isHandFrame() && (ItemGpuBatchManager.hasPhase(GpuPassPhase.SOLID) || ItemGpuBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT))) cir.setReturnValue(false);
   }
}
