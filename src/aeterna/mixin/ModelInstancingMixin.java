package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.aeterna.gpu.RetainedModelEngine;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Project J: vanilla has selected the draw slot (getVertexBuilder) and posed the model (setupAnim); instead of compiling every cube,
// RetainedModelEngine records one instance per drawn part on that slot. Condition false = vanilla's compile is skipped for this submit.
@Mixin(ModelFeatureRenderer.class)
abstract class ModelInstancingMixin {
   @WrapWithCondition(
      method = "prepareModel",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/model/Model;renderToBuffer(Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;III)V"
      )
   )
   private boolean aeterna$instanceParts(
      Model<?> model, PoseStack poseStack, VertexConsumer buffer, int light, int overlay, int color,
      @Local(argsOnly = true) ModelFeatureRenderer.Submit<?> submit
   ) {
      return RetainedModelEngine.renderVanilla(model, poseStack, buffer, light, overlay, color, submit.renderType());
   }
}
