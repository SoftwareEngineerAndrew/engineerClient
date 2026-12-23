package adm.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.MipmapStrategy;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(SpriteContents.class)
public interface SpriteContentsAccessor {
    @Accessor("byMipLevel") NativeImage[] adm$byMipLevel();
    @Accessor("mipmapStrategy") MipmapStrategy adm$mipmapStrategy();
    @Accessor("alphaCutoffBias") float adm$alphaCutoffBias();
}
