package adm.mixin;

import adm.features.screens.HypixelItems;
import adm.features.screens.HypixelPack;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemModelResolver.class)
public class ItemModelResolverMixin {
    @WrapOperation(
        method = "appendItemLayers",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;get(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;"
        )
    )
    private Object adm$fallbackHypixelItemModel(ItemStack stack, DataComponentType<?> type, Operation<Object> original) {
        Object value = original.call(stack, type);
        if (HypixelPack.fallsBackToVanilla()
            && type == DataComponents.ITEM_MODEL
            && value instanceof Identifier id
            && "hypixel_skyblock".equals(id.getNamespace())) {
            return HypixelItems.resolveModel(stack, id);
        }
        return value;
    }
}
