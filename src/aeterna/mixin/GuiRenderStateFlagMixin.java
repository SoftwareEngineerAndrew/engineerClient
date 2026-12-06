package io.github.aeterna.mixin;

import io.github.aeterna.gui.GuiRenderStateFlag;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Sets an O(1) submitted-elements flag on GuiRenderState so empty HUD layer passes
 * (such as THIRD_PARTY_MOD_HUDS with no active third-party HUDs) avoid GPU clears and flushes.
 */
@Mixin(GuiRenderState.class)
abstract class GuiRenderStateFlagMixin implements GuiRenderStateFlag {
   @Unique
   private boolean aeterna$hasSubmitted;

   @Override
   public boolean aeterna$hasSubmittedElements() {
      return this.aeterna$hasSubmitted;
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

   @Inject(method = "reset", at = @At("HEAD"))
   private void aeterna$clearSubmitted(CallbackInfo ci) {
      this.aeterna$hasSubmitted = false;
   }
}
