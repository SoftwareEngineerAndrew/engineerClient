package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TranslucentReorderGate;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// RenderTypeFeatureRenderer$Group(StagedVertexBuffer, boolean canReorder): vanilla passes !strictlyOrdered, so non-translucent
// phases already consolidate same-type draws. The value goes through TranslucentReorderGate: vanilla's, unless the
// "Reorder Translucent Draws" A/B switch (off by default) forces the translucent phase reorderable. Gated off when ImmediatelyFast
// is installed (AeternaMixinPlugin).
@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class RenderTypeGroupReorderMixin {
   @ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
   private static boolean aeterna$forceReorderable(boolean canReorder) {
      return TranslucentReorderGate.canReorder(canReorder);
   }
}
