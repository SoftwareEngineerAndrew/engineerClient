package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import io.github.aeterna.gpu.*; import net.minecraft.client.renderer.SubmitNodeStorage; import net.minecraft.client.renderer.feature.*; import net.minecraft.client.renderer.feature.FeatureRenderDispatcher.PreparedFrame; import org.spongepowered.asm.mixin.Mixin;

@Mixin(FeatureRenderDispatcher.class)
abstract class FeatureRenderDispatcherMixin {
   @WrapMethod(method = "prepareFrameWithContext")
   private PreparedFrame aeterna$prepareGpuFrame(FeatureFrameContext ctx, SubmitNodeStorage storage, Operation<PreparedFrame> orig) {
      boolean isLevel = GpuRegionBatchManager.isActiveLevelStorage(storage), isHand = !isLevel && ItemGpuBatchManager.isActiveHandStorage(storage);
      if (isLevel) { GpuRegionBatchManager.prepareFrame(); RigidGpuBatchManager.prepareFrame(); }
      boolean prevLevel = GpuRegionBatchManager.setPreparingLevelFrame(isLevel), prevHand = ItemGpuBatchManager.setPreparingHandFrame(isHand);
      try {
         PreparedFrame frame = orig.call(ctx, storage);
         if (isLevel) HologramGpuBatchManager.prepareFrame();
         if (isLevel || isHand) ItemGpuBatchManager.prepareFrame();
         return frame;
      } finally {
         GpuRegionBatchManager.setPreparingLevelFrame(prevLevel);
         ItemGpuBatchManager.setPreparingHandFrame(prevHand);
      }
   }
}
