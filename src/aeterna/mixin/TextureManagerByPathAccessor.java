package io.github.aeterna.mixin;

import java.util.Map;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// P01 step 1: a registered texture by location WITHOUT getTexture's load-on-miss side effect
@Mixin(TextureManager.class)
public interface TextureManagerByPathAccessor {
   @Accessor("byPath")
   Map<Identifier, AbstractTexture> aeterna$byPath();
}
