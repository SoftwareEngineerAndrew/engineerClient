package adm.mixin;

import adm.features.screens.FontManagerRefresher;
import net.minecraft.client.gui.font.AtlasGlyphProvider;
import net.minecraft.client.gui.font.FontManager;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.sprite.AtlasManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Map;

@Mixin(FontManager.class)
public class FontManagerMixin implements FontManagerRefresher {
    @Shadow @Final private Map<Identifier, AtlasGlyphProvider> atlasProviders;
    @Shadow @Final private AtlasManager atlasManager;

    @Inject(method = "lambda$apply$1", at = @At("HEAD"), cancellable = true)
    private void adm$skipUninitializedAtlas(Identifier id, TextureAtlas atlas, CallbackInfo ci) {
        if (((TextureAtlasAccessor) atlas).adm$missingSprite() == null) ci.cancel();
    }

    @Override
    public void adm$refreshAtlasProviders() {
        this.atlasProviders.clear();
        this.atlasManager.forEach((id, atlas) -> {
            if (((TextureAtlasAccessor) atlas).adm$missingSprite() != null) {
                this.atlasProviders.put(id, new AtlasGlyphProvider(atlas));
            }
        });
    }
}
