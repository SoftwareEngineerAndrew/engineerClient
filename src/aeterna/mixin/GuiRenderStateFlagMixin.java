package io.github.aeterna.mixin;

import io.github.aeterna.gui.GuiRenderStateFlag;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Tracks O(1) submitted-elements state and tight GUI-coordinate bounding box on GuiRenderState
 * so empty layers skip flushes and retained HUD blits skip transparent fullscreen overdraw.
 */
@Mixin(GuiRenderState.class)
abstract class GuiRenderStateFlagMixin implements GuiRenderStateFlag {
   @Unique
   private boolean aeterna$hasSubmitted;

   @Unique
   private boolean aeterna$hasUnbounded;

   @Unique
   private int aeterna$minX = Integer.MAX_VALUE;

   @Unique
   private int aeterna$minY = Integer.MAX_VALUE;

   @Unique
   private int aeterna$maxX = Integer.MIN_VALUE;

   @Unique
   private int aeterna$maxY = Integer.MIN_VALUE;

   @Override
   public boolean aeterna$hasSubmittedElements() {
      return this.aeterna$hasSubmitted;
   }

   @Override
   public boolean aeterna$hasTightBounds() {
      return this.aeterna$hasSubmitted
         && !this.aeterna$hasUnbounded
         && this.aeterna$minX < this.aeterna$maxX
         && this.aeterna$minY < this.aeterna$maxY;
   }

   @Override
   public int aeterna$minX() {
      return this.aeterna$minX;
   }

   @Override
   public int aeterna$minY() {
      return this.aeterna$minY;
   }

   @Override
   public int aeterna$maxX() {
      return this.aeterna$maxX;
   }

   @Override
   public int aeterna$maxY() {
      return this.aeterna$maxY;
   }

   @Inject(
      method = {
         "addItem",
         "addText",
         "addGuiElement",
         "addPicturesInPictureState",
         "addBlitToCurrentLayer",
         "addGlyphToCurrentLayer"
      },
      at = @At("HEAD")
   )
   private void aeterna$markSubmitted(CallbackInfo ci) {
      this.aeterna$hasSubmitted = true;
   }

   @Inject(method = "findAppropriateNode", at = @At("RETURN"))
   private void aeterna$recordElementBounds(ScreenArea area, CallbackInfoReturnable<Boolean> cir) {
      if (!cir.getReturnValueZ()) {
         return;
      }
      ScreenRectangle rect = area.bounds();
      if (rect == null) {
         this.aeterna$hasUnbounded = true;
         return;
      }
      int l = rect.left();
      int t = rect.top();
      int r = rect.right();
      int b = rect.bottom();
      if (l < r && t < b) {
         if (l < this.aeterna$minX) {
            this.aeterna$minX = l;
         }
         if (t < this.aeterna$minY) {
            this.aeterna$minY = t;
         }
         if (r > this.aeterna$maxX) {
            this.aeterna$maxX = r;
         }
         if (b > this.aeterna$maxY) {
            this.aeterna$maxY = b;
         }
      }
   }

   @Inject(method = "reset", at = @At("HEAD"))
   private void aeterna$clearSubmitted(CallbackInfo ci) {
      this.aeterna$hasSubmitted = false;
      this.aeterna$hasUnbounded = false;
      this.aeterna$minX = Integer.MAX_VALUE;
      this.aeterna$minY = Integer.MAX_VALUE;
      this.aeterna$maxX = Integer.MIN_VALUE;
      this.aeterna$maxY = Integer.MIN_VALUE;
   }
}
