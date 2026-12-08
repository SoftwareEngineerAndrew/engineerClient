package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import io.github.aeterna.*; import io.github.aeterna.gpu.ItemGpuBatchManager; import net.minecraft.client.renderer.feature.ModelFeatureRenderer; import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit; import org.spongepowered.asm.mixin.Mixin;

@Mixin(ModelFeatureRenderer.class)
abstract class ModelFeatureRendererMixin {
   @WrapMethod(method = "prepareModel")
   private void aeterna$replay(Submit<?> s, Operation<Void> orig) {
      if (ItemGpuBatchManager.tryBeginModel(this, s) || VertexReplay.beginModel(this, s)) return;
      if (Aeterna.enabled) Diagnostics.noteModelMiss(s.model());
      try { orig.call(s); } finally { ItemGpuBatchManager.endCapture(); VertexReplay.endCapture(); }
   }
}
