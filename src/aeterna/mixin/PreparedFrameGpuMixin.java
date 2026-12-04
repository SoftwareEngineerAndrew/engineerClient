package io.github.aeterna.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.aeterna.Aeterna;
import io.github.aeterna.gpu.GpuPassPhase;
import io.github.aeterna.gpu.GpuPassState;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.oit.OitStage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.client.renderer.feature.FeatureRenderDispatcher$PreparedFrame")
abstract class PreparedFrameGpuMixin {
   private static final GpuPassState AETERNA_PASS_STATE = new GpuPassState();

   @Shadow
   private SubmitNodeStorage submitNodeStorage;

   @Unique
   private boolean aeterna$isLevelFrame() {
      return GpuRegionBatchManager.isActiveLevelStorage(this.submitNodeStorage);
   }

   @Unique
   private boolean aeterna$isHandFrame() {
      return ItemGpuBatchManager.isActiveHandStorage(this.submitNodeStorage);
   }

   @Inject(method = "executeSolid", at = @At("RETURN"))
   private void aeterna$drawSolidRegions(RenderPass pass, CallbackInfo ci) {
      if (this.aeterna$beginPhase(GpuPassPhase.SOLID, pass, false, true)) {
         if (this.aeterna$isLevelFrame()) {
            GpuRegionBatchManager.executePhase(GpuPassPhase.SOLID, null, pass, AETERNA_PASS_STATE);
            RigidGpuBatchManager.executePhase(GpuPassPhase.SOLID, null, pass, AETERNA_PASS_STATE);
         }
         ItemGpuBatchManager.executePhase(GpuPassPhase.SOLID, null, pass, AETERNA_PASS_STATE);
      }
   }

   @Inject(method = "executeTranslucent", at = @At("RETURN"))
   private void aeterna$drawTranslucentRegions(RenderPass pass, CallbackInfo ci) {
      if (this.aeterna$beginPhase(GpuPassPhase.TRANSLUCENT, pass, true, true)) {
         if (this.aeterna$isLevelFrame()) {
            GpuRegionBatchManager.executePhase(GpuPassPhase.TRANSLUCENT, null, pass, AETERNA_PASS_STATE);
            RigidGpuBatchManager.executePhase(GpuPassPhase.TRANSLUCENT, null, pass, AETERNA_PASS_STATE);
            HologramGpuBatchManager.executePhase(GpuPassPhase.TRANSLUCENT, null, pass, AETERNA_PASS_STATE);
         }
         ItemGpuBatchManager.executePhase(GpuPassPhase.TRANSLUCENT, null, pass, AETERNA_PASS_STATE);
      }
   }

   @Inject(method = "executeWaterMask", at = @At("RETURN"))
   private void aeterna$drawWaterMaskRegions(RenderPass pass, CallbackInfo ci) {
      if (this.aeterna$beginPhase(GpuPassPhase.WATER_MASK, pass, false, false)) {
         GpuRegionBatchManager.executePhase(GpuPassPhase.WATER_MASK, null, pass, AETERNA_PASS_STATE);
         RigidGpuBatchManager.executePhase(GpuPassPhase.WATER_MASK, null, pass, AETERNA_PASS_STATE);
      }
   }

   @Inject(method = "executeOutline", at = @At("RETURN"))
   private void aeterna$drawOutlineRegions(RenderPass pass, CallbackInfo ci) {
      if (this.aeterna$beginPhase(GpuPassPhase.OUTLINE, pass, false, false)) {
         GpuRegionBatchManager.executePhase(GpuPassPhase.OUTLINE, null, pass, AETERNA_PASS_STATE);
         RigidGpuBatchManager.executePhase(GpuPassPhase.OUTLINE, null, pass, AETERNA_PASS_STATE);
      }
   }

   @Inject(method = "executeOit", at = @At("RETURN"))
   private void aeterna$drawOitRegions(OitStage stage, RenderPass pass, CallbackInfo ci) {
      if (this.aeterna$beginPhase(GpuPassPhase.OIT, pass, true, true)) {
         if (this.aeterna$isLevelFrame()) {
            GpuRegionBatchManager.executePhase(GpuPassPhase.OIT, stage, pass, AETERNA_PASS_STATE);
            RigidGpuBatchManager.executePhase(GpuPassPhase.OIT, stage, pass, AETERNA_PASS_STATE);
            HologramGpuBatchManager.executePhase(GpuPassPhase.OIT, stage, pass, AETERNA_PASS_STATE);
         }
         ItemGpuBatchManager.executePhase(GpuPassPhase.OIT, stage, pass, AETERNA_PASS_STATE);
      }
   }

   @Unique
   private boolean aeterna$beginPhase(
      GpuPassPhase phase, RenderPass pass, boolean includeHologram, boolean includeItem
   ) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained) {
         return false;
      }
      boolean any = false;
      if (this.aeterna$isLevelFrame()) {
         any = GpuRegionBatchManager.hasPhase(phase) || RigidGpuBatchManager.hasPhase(phase);
         if (!any && includeHologram) {
            any = HologramGpuBatchManager.hasPhase(phase);
         }
         if (!any && includeItem) {
            any = ItemGpuBatchManager.hasPhase(phase);
         }
      } else if (this.aeterna$isHandFrame() && includeItem) {
         any = ItemGpuBatchManager.hasPhase(phase);
      }
      if (!any) {
         return false;
      }
      AETERNA_PASS_STATE.reset();
      ScissorState scissor = RenderSystem.getScissorStateForRenderTypeDraws();
      if (scissor.enabled()) {
         pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
      } else {
         pass.disableScissor();
      }
      RenderSystem.bindDefaultUniforms(pass);
      return true;
   }

   @Inject(method = "hasAnyWaterMask", at = @At("HEAD"), cancellable = true)
   private void aeterna$hasWaterMask(CallbackInfoReturnable<Boolean> cir) {
      if (this.aeterna$isLevelFrame()
         && Aeterna.enabled
         && Aeterna.gpuRetained
         && (GpuRegionBatchManager.hasPhase(GpuPassPhase.WATER_MASK) || RigidGpuBatchManager.hasPhase(GpuPassPhase.WATER_MASK))) {
         cir.setReturnValue(true);
      }
   }

   @Inject(method = "hasAnyOutline", at = @At("HEAD"), cancellable = true)
   private void aeterna$hasOutline(CallbackInfoReturnable<Boolean> cir) {
      if (this.aeterna$isLevelFrame()
         && Aeterna.enabled
         && Aeterna.gpuRetained
         && (GpuRegionBatchManager.hasPhase(GpuPassPhase.OUTLINE) || RigidGpuBatchManager.hasPhase(GpuPassPhase.OUTLINE))) {
         cir.setReturnValue(true);
      }
   }

   @Inject(method = "isEmpty", at = @At("HEAD"), cancellable = true)
   private void aeterna$notEmpty(CallbackInfoReturnable<Boolean> cir) {
      if (!Aeterna.enabled || !Aeterna.gpuRetained) {
         return;
      }
      if (this.aeterna$isLevelFrame()
         && (
            GpuRegionBatchManager.hasPhase(GpuPassPhase.SOLID)
               || RigidGpuBatchManager.hasPhase(GpuPassPhase.SOLID)
               || ItemGpuBatchManager.hasPhase(GpuPassPhase.SOLID)
               || GpuRegionBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT)
               || RigidGpuBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT)
               || HologramGpuBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT)
               || ItemGpuBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT)
               || GpuRegionBatchManager.hasPhase(GpuPassPhase.OIT)
               || RigidGpuBatchManager.hasPhase(GpuPassPhase.OIT)
               || HologramGpuBatchManager.hasPhase(GpuPassPhase.OIT)
               || ItemGpuBatchManager.hasPhase(GpuPassPhase.OIT)
               || GpuRegionBatchManager.hasPhase(GpuPassPhase.WATER_MASK)
               || RigidGpuBatchManager.hasPhase(GpuPassPhase.WATER_MASK)
               || GpuRegionBatchManager.hasPhase(GpuPassPhase.OUTLINE)
               || RigidGpuBatchManager.hasPhase(GpuPassPhase.OUTLINE)
         )) {
         cir.setReturnValue(false);
      } else if (this.aeterna$isHandFrame()
         && (ItemGpuBatchManager.hasPhase(GpuPassPhase.SOLID) || ItemGpuBatchManager.hasPhase(GpuPassPhase.TRANSLUCENT))) {
         cir.setReturnValue(false);
      }
   }
}
