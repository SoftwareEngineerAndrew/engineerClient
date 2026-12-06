package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/**
 * Caches bounds() on Font$PreparedTextBuilder so cached PreparedText instances
 * (from Polydium PreparedTextCache or Aeterna GuiTextCache) do not recompute glyph bounds every frame.
 */
@Mixin(targets = "net.minecraft.client.gui.Font$PreparedTextBuilder")
abstract class PreparedTextBoundsMixin {
   @Unique
   private boolean aeterna$boundsKnown;

   @Unique
   private @Nullable ScreenRectangle aeterna$cachedBounds;

   @WrapMethod(method = "bounds")
   private @Nullable ScreenRectangle aeterna$cacheBounds(Operation<ScreenRectangle> original) {
      if (!this.aeterna$boundsKnown) {
         this.aeterna$cachedBounds = original.call();
         this.aeterna$boundsKnown = true;
      }
      return this.aeterna$cachedBounds;
   }
}
