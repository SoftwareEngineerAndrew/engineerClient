package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import io.github.aeterna.VertexReplay; import io.github.aeterna.gpu.ItemGpuBatchManager; import net.minecraft.client.renderer.feature.ItemFeatureRenderer; import net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit; import org.spongepowered.asm.mixin.Mixin;

@Mixin(ItemFeatureRenderer.class)
abstract class ItemFeatureRendererMixin {
   @WrapMethod(method = "prepareMainSubmit")
   private void aeterna$replay(Submit s, Operation<Void> orig) {
      if (ItemGpuBatchManager.tryBeginItem(this, s) || VertexReplay.beginItem(this, s)) return;
      try { orig.call(s); } finally { ItemGpuBatchManager.endCapture(); VertexReplay.endCapture(); }
   }
}
