package io.github.aeterna.mixin;

import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// ItemAppearanceCache.classifyKind: which special renderer a SpecialModelWrapper resolves through (player heads read the skin cache).
@Mixin(SpecialModelWrapper.class)
public interface SpecialModelWrapperAccessor {
   @Accessor("specialRenderer")
   SpecialModelRenderer<?> aeterna$specialRenderer();
}
