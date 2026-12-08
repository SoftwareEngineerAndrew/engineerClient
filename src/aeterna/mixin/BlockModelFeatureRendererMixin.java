package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import io.github.aeterna.VertexReplay; import java.util.*; import net.minecraft.client.renderer.feature.*; import net.minecraft.client.renderer.feature.BlockModelFeatureRenderer.Submit; import org.spongepowered.asm.mixin.*;

@Mixin(BlockModelFeatureRenderer.class)
abstract class BlockModelFeatureRendererMixin {
   @Unique private final ArrayList<Submit> aeterna$single = new ArrayList<>(1);

   @WrapMethod(method = "buildGroup")
   private void aeterna$replayGroup(FeatureFrameContext ctx, List<Submit> submits, Operation<Void> orig) {
      if (this.aeterna$single.isEmpty()) this.aeterna$single.add(null);
      for (int i = 0, n = submits.size(); i < n; i++) {
         Submit s = submits.get(i);
         if (VertexReplay.beginBlockModel(this, s)) continue;
         this.aeterna$single.set(0, s);
         try { orig.call(ctx, this.aeterna$single); } finally { this.aeterna$single.set(0, null); VertexReplay.endCapture(); }
      }
   }
}
