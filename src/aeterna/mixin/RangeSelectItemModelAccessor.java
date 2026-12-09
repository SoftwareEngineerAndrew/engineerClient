package io.github.aeterna.mixin;

import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.RangeSelectItemModel;
import net.minecraft.client.renderer.item.properties.numeric.RangeSelectItemModelProperty;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Item-model decision memo (io.github.aeterna.ItemModelMemo).
@Mixin(RangeSelectItemModel.class)
public interface RangeSelectItemModelAccessor {
   @Accessor("property")
   RangeSelectItemModelProperty aeterna$property();

   @Accessor("scale")
   float aeterna$scale();

   @Accessor("thresholds")
   float[] aeterna$thresholds();

   @Accessor("models")
   ItemModel[] aeterna$models();

   @Accessor("fallback")
   ItemModel aeterna$fallback();
}
