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
         if (VertexReplay.beginBlockModel(this, submit)) {
            continue;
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
}
