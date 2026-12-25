package io.github.aeterna.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.DynamicTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P01 step 1: measure a dynamic texture's pixels at each upload (skins, maps: the scan reads the bytes the upload copies)
@Mixin(DynamicTexture.class)
abstract class TextureAlphaDynamicMixin {
   @Shadow
   private NativeImage pixels;

   @Inject(method = "upload", at = @At("HEAD"))
   private void aeterna$measure(CallbackInfo ci) {
      TextureAlpha.measure(this, this.pixels);
   }
}
