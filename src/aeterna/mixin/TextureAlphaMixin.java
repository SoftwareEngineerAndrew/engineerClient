package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// P01 step 1: each texture's measured alpha (TextureAlpha), UNKNOWN until its pixels were seen at upload
@Mixin(AbstractTexture.class)
abstract class TextureAlphaMixin implements TextureAlpha.Holder {
   @Unique
   private int aeterna$alphaMaxBelowOpaque = TextureAlpha.UNKNOWN;

   @Override
   public int aeterna$alphaMaxBelowOpaque() {
      return this.aeterna$alphaMaxBelowOpaque;
   }

   @Override
   public void aeterna$setAlphaMaxBelowOpaque(int value) {
      this.aeterna$alphaMaxBelowOpaque = value;
   }
}
