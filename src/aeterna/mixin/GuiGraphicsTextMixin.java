package io.github.aeterna.mixin;

import io.github.aeterna.gui.GuiTextCache;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.FormattedCharSequence;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GuiGraphicsExtractor.class)
public abstract class GuiGraphicsTextMixin {
   @Shadow
   public abstract void text(Font font, FormattedCharSequence text, int x, int y, int color, boolean dropShadow);

   @Inject(
      method = "text(Lnet/minecraft/client/gui/Font;Ljava/lang/String;IIIZ)V",
      at = @At("HEAD"),
      cancellable = true
   )
   private void aeterna$useCachedStringOrder(
      Font font, @Nullable String text, int x, int y, int color, boolean dropShadow, CallbackInfo ci
   ) {
      if (text == null) {
         return;
      }
      FormattedCharSequence cached = GuiTextCache.getOrShapeString(text);
      if (cached != null) {
         this.text(font, cached, x, y, color, dropShadow);
         ci.cancel();
      }
   }
}
