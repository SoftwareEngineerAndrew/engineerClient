package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ItemFeatureRenderer.class)
abstract class ItemFeatureRendererMixin {
   @WrapMethod(method = "prepareMainSubmit")
   private void aeterna$replay(Submit submit, Operation<Void> original) {
      Object slot = ((io.github.aeterna.HintHolder)(Object)submit).aeterna$costSlot();
      if (slot == null) {
         this.aeterna$prepare(submit, original);
         return;
      }
      long t0 = System.nanoTime();
      try {
         this.aeterna$prepare(submit, original);
      } finally {
         io.github.aeterna.ReplayRoute.prepared(slot, System.nanoTime() - t0);
      }
   }

   @org.spongepowered.asm.mixin.Unique
   private void aeterna$prepare(Submit submit, Operation<Void> original) {
      if (ItemGpuBatchManager.tryBeginItem(this, submit)) {
         return;
      }
      if (VertexReplay.beginItem(this, submit)) {
         return;
      }

      try {
         original.call(submit);
      } finally {
         ItemGpuBatchManager.endCapture();
         VertexReplay.endCapture();
      }
   }
}
