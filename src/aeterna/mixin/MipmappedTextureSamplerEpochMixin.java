package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.MipmappedTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P01 (audit 5): MipmappedTexture overrides setSampler, writes the sampler itself and never calls super, so
// TextureSamplerEpochMixin's ReloadableTexture inject never sees it (WorldBorderRenderer's forcefield)
@Mixin(MipmappedTexture.class)
abstract class MipmappedTextureSamplerEpochMixin {
   @Inject(method = "setSampler", at = @At("RETURN"))
   private void aeterna$samplerChanged(CallbackInfo ci) {
      TextureAlpha.onSamplerChanged();
   }
}
