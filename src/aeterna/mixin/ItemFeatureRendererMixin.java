package io.github.aeterna.mixin;

import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer.Submit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Replay / GPU-batch routing around each item prepare. P19: a Redirect of prepareSubmit's call (26.3 javap @17:
// prepareMainSubmit is private, prepareSubmit its only caller) instead of a per-submit-allocating WrapMethod. The original runs
// as a plain call, so injections inside prepareMainSubmit (Polydium MixinItemVertexBuilderReuse) still apply.
@Mixin(ItemFeatureRenderer.class)
abstract class ItemFeatureRendererMixin {
   @Shadow
   private void prepareMainSubmit(Submit submit) {
      throw new AssertionError();
   }

   @Redirect(method = "prepareSubmit", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer;prepareMainSubmit(Lnet/minecraft/client/renderer/feature/ItemFeatureRenderer$Submit;)V"))
   private void aeterna$replay(ItemFeatureRenderer self, Submit submit) {
      Object slot = ((io.github.aeterna.HintHolder)(Object)submit).aeterna$costSlot();
      if (slot == null) {
         this.aeterna$prepare(submit);
         return;
      }
      long t0 = System.nanoTime();
      try {
         this.aeterna$prepare(submit);
      } finally {
         io.github.aeterna.ReplayRoute.prepared(slot, System.nanoTime() - t0);
      }
   }

   @org.spongepowered.asm.mixin.Unique
   private void aeterna$prepare(Submit submit) {
      if (ItemGpuBatchManager.tryBeginItem(this, submit)) {
         return;
      }
      if (VertexReplay.beginItem(this, submit)) {
         return;
      }

      try {
         this.prepareMainSubmit(submit);
      } finally {
         ItemGpuBatchManager.endCapture();
         VertexReplay.endCapture();
      }
   }
}
