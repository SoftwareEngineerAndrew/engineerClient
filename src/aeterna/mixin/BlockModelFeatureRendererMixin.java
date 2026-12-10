package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.aeterna.VertexReplay;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer;
import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit;
import net.minecraft.client.renderer.feature.FeatureFrameContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(BlockModelFeatureRenderer.class)
abstract class BlockModelFeatureRendererMixin {
   @Unique
   private final ArrayList<Submit> aeterna$single = new ArrayList<>(1);

   @WrapMethod(method = "buildGroup")
   private void aeterna$replayGroup(FeatureFrameContext context, List<Submit> submits, Operation<Void> original) {
      if (this.aeterna$single.isEmpty()) {
         this.aeterna$single.add(null);
      }
      for (int i = 0, n = submits.size(); i < n; i++) {
         Submit submit = submits.get(i);
         Object slot = ((io.github.aeterna.HintHolder)(Object)submit).aeterna$costSlot();
         long t0 = slot == null ? 0L : System.nanoTime();
         try {
            this.aeterna$build(context, submit, original);
         } finally {
            if (slot != null) {
               io.github.aeterna.ReplayRoute.prepared(slot, System.nanoTime() - t0);
            }
         }
      }
   }

   @Unique
   private void aeterna$build(FeatureFrameContext context, Submit submit, Operation<Void> original) {
      if (VertexReplay.beginBlockModel(this, submit)) {
         return;
      }
      this.aeterna$single.set(0, submit);
      try {
         original.call(context, this.aeterna$single);
      } finally {
         this.aeterna$single.set(0, null);
         VertexReplay.endCapture();
      }
   }
}
