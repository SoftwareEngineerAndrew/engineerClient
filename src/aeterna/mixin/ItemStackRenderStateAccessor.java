package io.github.aeterna.mixin;

import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Item-model decision memo shadow verify: compare a memo resolution with vanilla's layer by layer.
@Mixin(ItemStackRenderState.class)
public interface ItemStackRenderStateAccessor {
   @Accessor("activeLayerCount")
   int aeterna$activeLayerCount();

   @Accessor("layers")
   ItemStackRenderState.LayerRenderState[] aeterna$layers();

   @Accessor("oversizedInGui")
   boolean aeterna$oversizedInGui();

   @Accessor("displayContext")
   void aeterna$setDisplayContext(net.minecraft.world.item.ItemDisplayContext context);
}
