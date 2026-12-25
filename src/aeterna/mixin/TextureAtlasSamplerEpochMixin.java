package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P01 (audit 4): TextureAtlas.upload replaces the atlas sampler (see TextureSamplerEpochMixin)
@Mixin(TextureAtlas.class)
abstract class TextureAtlasSamplerEpochMixin {
   @Inject(method = "upload", at = @At("RETURN"))
   private void aeterna$samplerChanged(CallbackInfo ci) {
      TextureAlpha.onSamplerChanged();
   }
}
