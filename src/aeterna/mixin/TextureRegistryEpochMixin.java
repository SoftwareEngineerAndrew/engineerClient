package io.github.aeterna.mixin;

import io.github.aeterna.gpu.TextureAlpha;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// P01 (audit 4): the texture behind a path changes only through register / release (the byPath writers): render types
// re-derive their order class from the texture now registered
@Mixin(TextureManager.class)
abstract class TextureRegistryEpochMixin {
   @Inject(method = {"register", "release", "close"}, at = @At("RETURN"))
   private void aeterna$registryChanged(CallbackInfo ci) {
      TextureAlpha.onRegistryChanged();
   }
}
