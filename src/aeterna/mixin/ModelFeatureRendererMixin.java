package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import org.spongepowered.asm.mixin.Mixin;

@Mixin(ModelFeatureRenderer.class)
abstract class ModelFeatureRendererMixin {
   @WrapMethod(method = "prepareModel")
   private void aeterna$replay(Submit<?> submit, Operation<Void> original) {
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
   private void aeterna$prepare(Submit<?> submit, Operation<Void> original) {
      if (ItemGpuBatchManager.tryBeginModel(this, submit)) {
         return;
      }
      io.github.aeterna.gpu.RetainedModelEngine.beforeReplay(this, submit.renderType());
      if (VertexReplay.beginModel(this, submit)) {
         // replayed vertices landed in the submit's draw slot: an order-sensitive slot must not get instanced records after them
         io.github.aeterna.gpu.RetainedModelEngine.noteVanillaWrite(submit.renderType());
         return;
      }

      if (io.github.aeterna.Aeterna.enabled) {
         io.github.aeterna.Diagnostics.noteModelMiss(submit.model());
      }
      try {
         original.call(submit);
      } finally {
         ItemGpuBatchManager.endCapture();
         VertexReplay.endCapture();
      }
   }
}
