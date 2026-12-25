package io.github.aeterna.mixin;

import java.util.function.Supplier;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// empty extents (NO_EXTENTS_SUPPLIER, modded models) = unknown bounds, never batched without the scissor
@Mixin(ItemStackRenderState.LayerRenderState.class)
public interface ItemLayerExtentsAccessor {
   @Accessor("extents")
   Supplier<Vector3fc[]> aeterna$extents();
}
