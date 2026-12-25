package io.github.aeterna.mixin;

import io.github.aeterna.SignTextMemo;
import net.minecraft.locale.Language;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P26: translatable sign lines resolve through Language.getInstance(); inject is its only setter (LanguageManager reload @100,
// every resource reload), so the memo's epoch moves exactly when, and only after, the language does.
@Mixin(Language.class)
abstract class LanguageInjectSignMemoMixin {
   @Inject(method = "inject", at = @At("TAIL"))
   private static void aeterna$signMemoEpoch(Language language, CallbackInfo ci) {
      SignTextMemo.invalidate();
   }
}
