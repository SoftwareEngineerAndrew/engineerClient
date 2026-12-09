package io.github.aeterna.mixin;

import net.minecraft.client.renderer.item.SelectItemModel;
import net.minecraft.client.renderer.item.properties.select.SelectItemModelProperty;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Item-model decision memo (io.github.aeterna.ItemModelMemo): evaluate a select node's property, pick its child.
@Mixin(SelectItemModel.class)
public interface SelectItemModelAccessor {
   @Accessor("property")
   SelectItemModelProperty<Object> aeterna$property();

   @Accessor("models")
   SelectItemModel.ModelSelector<Object> aeterna$models();
}
