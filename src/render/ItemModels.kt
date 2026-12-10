package com.engineerclient.render

import net.minecraft.core.component.DataComponents
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack

// The item model vanilla resolves: ItemModelMixin and every Aeterna item cache read it here, so a cache keys the model actually drawn
object ItemModels {
    @JvmStatic
    fun of(stack: ItemStack): Identifier? = swap(stack, stack.get(DataComponents.ITEM_MODEL))

    @JvmStatic
    fun swap(stack: ItemStack, model: Any?): Identifier? = (CustomTextures.model(stack) ?: PackDisabler.model(stack, model)) as Identifier?
}
