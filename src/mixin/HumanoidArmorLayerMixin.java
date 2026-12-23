package adm.mixin;

import adm.features.screens.HypixelPack;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.Equippable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

@Mixin(HumanoidArmorLayer.class)
public class HumanoidArmorLayerMixin {
    @Redirect(
        method = "renderArmorPiece",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/world/item/ItemStack;get(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;"
        )
    )
    private Object adm$fallbackHypixelArmorAsset(ItemStack stack, DataComponentType<?> type) {
        Object value = stack.get(type);
        if (HypixelPack.fallsBackToVanilla()
            && type == DataComponents.EQUIPPABLE
            && value instanceof Equippable eq
            && eq.assetId().isPresent()
            && "hypixel_skyblock".equals(eq.assetId().get().identifier().getNamespace())) {
            Equippable vanilla = stack.getItem().components().get(DataComponents.EQUIPPABLE);
            if (vanilla != null) return vanilla;
        }
        return value;
    }
}
