package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Enables cross-entity RenderType batching on RenderTypeFeatureRenderer$Group so consecutive draws sharing
// a RenderType consolidate instead of flushing separately. Gated off when ImmediatelyFast is installed.
@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class RenderTypeGroupReorderMixin {
   @ModifyVariable(method = "<init>", at = @At("HEAD"), argsOnly = true, ordinal = 0, require = 0)
   private static boolean aeterna$forceReorderable(boolean canReorder) {
      return Aeterna.enabled ? true : canReorder;
   }
}
