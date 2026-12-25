package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// No Enchant Glint (Visibility), worn-armour half: armour never becomes ItemStackRenderState; glint = RenderTypes.armorEntityGlint() pass gated on same hasFoil(). Shorter renderLayers overload delegates here -> one injection covers both
@Mixin(EquipmentLayerRenderer.class)
public class ArmorFoilMixin {

    @Redirect(
        method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;hasFoil()Z")
    )
    private boolean ec$noArmorGlint(ItemStack stack) {
        if (Visibility.INSTANCE.hidesArmorGlint()) return false;
        return stack.hasFoil();
    }
}
