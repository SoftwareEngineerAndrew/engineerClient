package com.engineerclient.mixin;

import com.engineerclient.render.CustomTextures;
import com.engineerclient.render.PackDisabler;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

@Mixin(ItemModelResolver.class)
public class ItemModelMixin {

    @WrapOperation(method = "appendItemLayers", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;get(Lnet/minecraft/core/component/DataComponentType;)Ljava/lang/Object;"))
    private Object ec$packDisabler(ItemStack stack, DataComponentType<?> type, Operation<Object> original) {
        Object model = original.call(stack, type);
        // the one ItemStack.get in appendItemLayers reads ITEM_MODEL today; a second one must pass through untouched
        if (type != DataComponents.ITEM_MODEL) return model;
        Object custom = CustomTextures.model(stack);
        return custom != null ? custom : PackDisabler.model(stack, model);
    }
}
