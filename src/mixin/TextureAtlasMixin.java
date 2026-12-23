package adm.mixin;

import adm.features.screens.FastAtlas;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(TextureAtlas.class)
public abstract class TextureAtlasMixin extends AbstractTexture {
    @Shadow private List<TextureAtlasSprite> sprites;
    @Shadow private int width;
    @Shadow private int height;
    @Shadow private int maxMipLevel;

    @Shadow private void uploadAnimationFrames() { throw new AssertionError(); }

    @Inject(method = "uploadInitialContents", at = @At("HEAD"), cancellable = true)
    private void adm$batchedUpload(CallbackInfo ci) {
        if (FastAtlas.uploadStaticBatched(this.texture, this.sprites, this.width, this.height, this.maxMipLevel)) {
            this.uploadAnimationFrames();
            ci.cancel();
        }
    }
}
