package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.aeterna.NameTagReplay;
import net.minecraft.client.gui.Font.DisplayMode;
import net.minecraft.client.gui.font.TextRenderable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.client.renderer.feature.TextFeatureRenderer$GlyphRenderer")
abstract class TextGlyphRendererMixin {
   @Shadow
   private DisplayMode displayMode;

   @ModifyVariable(method = "acceptRenderable", at = @At("STORE"), ordinal = 0)
   private VertexConsumer aeterna$noteBuffer(VertexConsumer consumer, @Local(argsOnly = true) TextRenderable renderable) {
      if (NameTagReplay.isCapturing()) {
         NameTagReplay.beginWrite(renderable.renderType(this.displayMode), consumer);
      } else if (!NameTagReplay.IFAST_LOADED) {
         NameTagReplay.noteDirectWrite();
      }
      return consumer;
   }

   @Inject(method = "acceptRenderable", at = @At("RETURN"))
   private void aeterna$noteVertices(TextRenderable renderable, CallbackInfo ci) {
      if (NameTagReplay.isCapturing()) {
         NameTagReplay.endWrite();
      }
   }
}
