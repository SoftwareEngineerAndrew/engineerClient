package io.github.aeterna.mixin;

import net.minecraft.client.renderer.item.ConditionalItemModel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.properties.conditional.ItemModelPropertyTest;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Item-model decision memo (io.github.aeterna.ItemModelMemo).
@Mixin(ConditionalItemModel.class)
public interface ConditionalItemModelAccessor {
   @Accessor("property")
   ItemModelPropertyTest aeterna$property();

   @Accessor("onTrue")
   ItemModel aeterna$onTrue();

   @Accessor("onFalse")
   ItemModel aeterna$onFalse();
}
