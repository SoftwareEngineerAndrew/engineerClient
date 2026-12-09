package io.github.aeterna.mixin;

import io.github.aeterna.TextLayoutCache;
import io.github.aeterna.gui.GuiTextCache;
import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.gui.font.FontManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Font sets rebuilt (resource apply, or Force Unicode / Japanese Glyph Variants via updateOptions without a reload): cached
// PreparedText and HUD captures hold glyphs of the old sets. Render thread, rare.
@Mixin(FontManager.class)
abstract class FontGenerationMixin {
   @Inject(method = {"apply", "updateOptions"}, at = @At("RETURN"))
   private void aeterna$fontsRebuilt(CallbackInfo ci) {
      GuiTextCache.clear();
      TextLayoutCache.clear();
      RetainedHudCache.invalidateAll();
   }
}
