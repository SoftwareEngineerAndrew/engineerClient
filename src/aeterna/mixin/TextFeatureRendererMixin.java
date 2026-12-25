package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.NameTagReplay;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.Font.GlyphVisitor;
import net.minecraft.client.renderer.feature.TextFeatureRenderer;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text;
import net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

@Mixin(TextFeatureRenderer.class)
abstract class TextFeatureRendererMixin {
   @WrapOperation(
      method = "buildGroup",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/feature/TextFeatureRenderer;renderText(Lnet/minecraft/client/gui/Font;Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$GlyphRenderer;Lnet/minecraft/client/renderer/feature/TextFeatureRenderer$Content$Text;)V"
      )
   )
   private void aeterna$replay(
      Font font,
      @Coerce GlyphVisitor glyphRenderer,
      Text text,
      Operation<Void> original,
      @Local Submit submit
   ) {
      if (!NameTagReplay.tryVisit(this, submit, text, font, glyphRenderer)) {
         try {
            original.call(font, glyphRenderer, text);
         } finally {
            NameTagReplay.finishVisit();
         }
      }
   }
}
