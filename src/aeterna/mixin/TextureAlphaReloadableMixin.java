package io.github.aeterna.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.ReloadableTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P01 step 1: measure a resource texture's pixels as it uploads them (doLoad: once per load / reload, never per frame)
@Mixin(ReloadableTexture.class)
abstract class TextureAlphaReloadableMixin {
   @Inject(method = "doLoad", at = @At("HEAD"))
   private void aeterna$measure(NativeImage image, CallbackInfo ci) {
      TextureAlpha.measure(this, image);
   }
}
