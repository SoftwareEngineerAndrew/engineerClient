package io.github.aeterna.mixin;

import io.github.aeterna.VertexReplay;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Replay / GPU-batch routing around each model prepare. P19: a Redirect of buildGroup's call (26.3 javap @30: prepareModel is
// private, buildGroup its only caller) instead of a WrapMethod, whose Operation lambda + Object[] were allocated per submit
// (1.77 MB/s in 151716). The original runs as a plain call, so injections inside prepareModel (ModelInstancingMixin) still apply.
@Mixin(ModelFeatureRenderer.class)
abstract class ModelFeatureRendererMixin {
   @Shadow
   private <S> void prepareModel(Submit<S> submit) {
      throw new AssertionError();
   }

   @Redirect(method = "buildGroup", at = @At(value = "INVOKE",
      target = "Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer;prepareModel(Lnet/minecraft/client/renderer/feature/ModelFeatureRenderer$Submit;)V"))
   private void aeterna$replay(ModelFeatureRenderer self, Submit<?> submit) {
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
   private void aeterna$prepare(Submit<?> submit) {
      if (ItemGpuBatchManager.tryBeginModel(this, submit)) {
         return;
      }
      io.github.aeterna.gpu.RetainedModelEngine.beforeReplay(this, submit.renderType());
      if (VertexReplay.beginModel(this, submit)) {
         // replayed vertices landed in the submit's draw slot: an order-sensitive slot must not get instanced records after them
         io.github.aeterna.gpu.RetainedModelEngine.noteVanillaWrite(submit.renderType());
         return;
      }

      try {
         this.prepareModel(submit);
      } finally {
         ItemGpuBatchManager.endCapture();
         VertexReplay.endCapture();
      }
   }
}
