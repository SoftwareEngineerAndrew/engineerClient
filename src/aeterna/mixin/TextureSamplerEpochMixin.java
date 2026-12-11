package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.ReloadableTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P01 (audit 4): a resource texture's sampler (mcmeta blur / clamp) is replaced after construction only here, in
// MipmappedTexture.setSampler (overrides without super: its own mixin) and in TextureAtlas.upload: the cached order class of every render type re-derives (load / reload only, never per frame)
@Mixin(ReloadableTexture.class)
abstract class TextureSamplerEpochMixin {
   @Inject(method = "setSampler", at = @At("RETURN"))
   private void aeterna$samplerChanged(CallbackInfo ci) {
      TextureAlpha.onSamplerChanged();
   }
}
