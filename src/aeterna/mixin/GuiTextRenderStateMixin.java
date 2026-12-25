package io.github.aeterna.mixin;

import io.github.aeterna.gui.GuiTextCache;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiTextRenderState;
import net.minecraft.util.FormattedCharSequence;
import org.joml.Matrix3x2fc;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GuiTextRenderState.class)
public abstract class GuiTextRenderStateMixin {
   @Shadow
   @Final
   private Font font;
   @Shadow
   @Final
   private FormattedCharSequence text;
   @Shadow
   @Final
   public Matrix3x2fc pose;
   @Shadow
   @Final
   private int x;
   @Shadow
   @Final
   private int y;
   @Shadow
   @Final
   private int color;
   @Shadow
   @Final
   private int backgroundColor;
   @Shadow
   @Final
   private boolean dropShadow;
   @Shadow
   @Final
   private boolean includeEmpty;
   @Shadow
   @Final
   public @Nullable ScreenRectangle scissor;
   @Shadow
   private Font.@Nullable PreparedText preparedText;
   @Shadow
   private @Nullable ScreenRectangle bounds;

   @Inject(method = "ensurePrepared", at = @At("HEAD"), cancellable = true)
   private void aeterna$useCachedPreparedText(CallbackInfoReturnable<Font.PreparedText> cir) {
      if (this.preparedText != null) {
         return;
      }
      Font.PreparedText cached = GuiTextCache.getOrPrepare(
         this.font, this.text, this.x, this.y, this.color, this.dropShadow, this.includeEmpty, this.backgroundColor
      );
      if (cached == null) {
         return;
      }
      this.preparedText = cached;
      ScreenRectangle rect = cached.bounds();
      if (rect != null) {
         rect = rect.transformMaxBounds(this.pose);
         this.bounds = this.scissor != null ? this.scissor.intersection(rect) : rect;
      }
      cir.setReturnValue(cached);
   }
}
