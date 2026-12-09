package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(FeatureRenderDispatcher.class)
abstract class FeatureRenderDispatcherMixin {
   // Project J: the level frame's instanced records are finished while vanilla's staged upload is still ahead, so a failed upload
   // can still put them into the staged buffer the vanilla way (RetainedModelEngine.finishRecords; no-op outside the level frame).
   @Inject(
      method = "prepareFrameWithContext",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;upload()V")
   )
   private void aeterna$finishModelRecords(FeatureFrameContext context, SubmitNodeStorage storage, CallbackInfoReturnable<PreparedFrame> cir) {
      io.github.aeterna.gpu.RetainedModelEngine.finishRecords();
   }

   @WrapMethod(method = "prepareFrameWithContext")
   private PreparedFrame aeterna$prepareGpuFrame(
      FeatureFrameContext context, SubmitNodeStorage storage, Operation<PreparedFrame> original
   ) {
      boolean isLevel = GpuRegionBatchManager.isActiveLevelStorage(storage);
      boolean isHand = !isLevel && ItemGpuBatchManager.isActiveHandStorage(storage);
      if (isLevel) {
         GpuRegionBatchManager.prepareFrame();
         RigidGpuBatchManager.prepareFrame();
      }
      boolean prevLevel = GpuRegionBatchManager.setPreparingLevelFrame(isLevel);
      boolean prevHand = ItemGpuBatchManager.setPreparingHandFrame(isHand);
      // Project J: model submits of the level frame record instanced parts on vanilla's draw slots of this staged buffer
      boolean prevModels = io.github.aeterna.gpu.RetainedModelEngine.beginPrepare(context.stagedVertexBuffer(), isLevel);
      try {
         PreparedFrame frame = original.call(context, storage);
         if (isLevel) {
            io.github.aeterna.gpu.RetainedModelEngine.endPrepare();
            HologramGpuBatchManager.prepareFrame();
            ItemGpuBatchManager.prepareFrame();
            io.github.aeterna.gpu.OverlayGpuBatchManager.prepareFrame();
         } else if (isHand) {
            ItemGpuBatchManager.prepareFrame();
         }
         return frame;
      } finally {
         GpuRegionBatchManager.setPreparingLevelFrame(prevLevel);
         ItemGpuBatchManager.setPreparingHandFrame(prevHand);
         io.github.aeterna.gpu.RetainedModelEngine.restorePreparing(prevModels);
      }
   }
}
