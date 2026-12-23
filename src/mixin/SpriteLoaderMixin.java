package adm.mixin;

import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(SpriteLoader.class)
public class SpriteLoaderMixin {
    @Inject(method = "lambda$stitch$2", at = @At("HEAD"), cancellable = true)
    private static void adm$parallelMipmaps(Map<?, TextureAtlasSprite> regions, int mipLevel, CallbackInfo ci) {
        if (regions.size() < 16) return;
        ci.cancel();
        regions.values().parallelStream().forEach(sprite -> sprite.contents().increaseMipLevel(mipLevel));
    }
}
