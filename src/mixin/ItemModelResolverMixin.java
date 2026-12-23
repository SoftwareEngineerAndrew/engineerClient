package adm.mixin;

import adm.features.screens.HypixelItems;
import adm.features.screens.HypixelPack;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(ItemModelResolver.class)
public class ItemModelResolverMixin {
    @Redirect(
        method = "appendItemLayers",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;get(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;"
        )
    )
    private Object adm$fallbackHypixelItemModel(ItemStack stack, DataComponentType<?> type) {
        Object value = stack.get(type);
        if (HypixelPack.fallsBackToVanilla()
            && type == DataComponents.ITEM_MODEL
            && value instanceof Identifier id
            && "hypixel_skyblock".equals(id.getNamespace())) {
            return HypixelItems.resolveModel(stack, id);
        }
        return value;
    }
}
