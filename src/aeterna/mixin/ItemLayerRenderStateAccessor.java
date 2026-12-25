package io.github.aeterna.mixin;

import it.unimi.dsi.fastutil.ints.IntList;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Item-model decision memo shadow verify: compare a memo resolution with vanilla's layer by layer.
@Mixin(ItemStackRenderState.LayerRenderState.class)
public interface ItemLayerRenderStateAccessor {
   @Accessor("quads")
   ItemQuads aeterna$quads();

   @Accessor("usesBlockLight")
   boolean aeterna$usesBlockLight();

   @Accessor("itemTransform")
   ItemTransform aeterna$itemTransform();

   @Accessor("foilType")
   ItemStackRenderState.FoilType aeterna$foilType();

   @Accessor("tintLayers")
   @Nullable IntList aeterna$tintLayers();

   @Accessor("specialRenderer")
   @Nullable SpecialModelRenderer<Object> aeterna$specialRenderer();

   @Accessor("argumentForSpecialRendering")
   @Nullable Object aeterna$argumentForSpecialRendering();
}
