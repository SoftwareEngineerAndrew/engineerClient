package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.aeterna.NameTagReplay;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.gui.font.TextRenderable;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Legacy name tag capture (NameTagReplay): note the buffer a glyph is written to, then copy what it wrote. Both hooks run per
// vanilla glyph, so neither allocates: no CallbackInfo (was @Inject RETURN), no Operation (WrapWithCondition calls the original).
// ImmediatelyFast redirects the getVertexBuilder call in the same method, not the render call: no overlap.
@Mixin(targets = "net.minecraft.client.renderer.feature.TextFeatureRenderer$GlyphRenderer")
abstract class TextGlyphRendererMixin {
   @Shadow
   private DisplayMode displayMode;

   @ModifyVariable(method = "acceptRenderable", at = @At("STORE"), ordinal = 0)
   private VertexConsumer aeterna$noteBuffer(VertexConsumer consumer, @Local(argsOnly = true) TextRenderable renderable) {
      if (NameTagReplay.isCapturing()) {
         NameTagReplay.beginWrite(renderable.renderType(this.displayMode), consumer);
      }
      return consumer;
   }

   @WrapWithCondition(
      method = "acceptRenderable",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/font/TextRenderable;render(Lorg/joml/Matrix4fc;Lcom/mojang/blaze3d/vertex/VertexConsumer;IZ)V")
   )
   private boolean aeterna$noteVertices(TextRenderable renderable, Matrix4fc pose, VertexConsumer buffer, int light, boolean flat) {
      if (!NameTagReplay.isCapturing()) {
         return true;
      }
      renderable.render(pose, buffer, light, flat);
      NameTagReplay.endWrite();
      return false;
   }
}
