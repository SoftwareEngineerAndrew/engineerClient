package io.github.aeterna.mixin;

import io.github.aeterna.gui.GuiTextCache;
import net.minecraft.client.StringSplitter;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Caches StringSplitter.stringWidth(FormattedCharSequence) directly on immutable SafeCharSequence
 * instances so repeated width queries skip StringDecomposer.feedChar iteration.
 */
@Mixin(StringSplitter.class)
abstract class StringSplitterWidthMixin {
   @Inject(method = "stringWidth(Lnet/minecraft/util/FormattedCharSequence;)F", at = @At("HEAD"), cancellable = true)
   private void aeterna$useCachedSequenceWidth(FormattedCharSequence text, CallbackInfoReturnable<Float> cir) {
      if (text instanceof GuiTextCache.SafeCharSequence safe && safe.cachedWidthSplitter == (Object)this) {
         cir.setReturnValue(safe.cachedWidth);
      }
   }

   @Inject(method = "stringWidth(Lnet/minecraft/util/FormattedCharSequence;)F", at = @At("RETURN"))
   private void aeterna$storeCachedSequenceWidth(FormattedCharSequence text, CallbackInfoReturnable<Float> cir) {
      if (text instanceof GuiTextCache.SafeCharSequence safe) {
         safe.cachedWidth = cir.getReturnValueF();
         safe.cachedWidthSplitter = this;
      }
   }
}
