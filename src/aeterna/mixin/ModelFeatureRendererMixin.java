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
      if (ItemGpuBatchManager.tryBeginModel(this, submit)) {
         return;
      }
      if (VertexReplay.beginModel(this, submit)) {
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
