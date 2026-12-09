package com.engineerclient.render

import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.itemId
import net.minecraft.resources.Identifier
import net.minecraft.world.item.ItemStack

// Fragged = STARRED_ id. PackDisabler mod's id table has no STARRED_TERMINATOR -> it kept the fragged texture.
object PackDisabler : Module(
    name = "Pack Disabler",
    category = Category.RENDER,
    description = "Terminators, fragged too, use the vanilla bow texture.",
    key = null,
) {
    private val BOW = Identifier.withDefaultNamespace("bow")

    fun swaps(id: String) = id.removePrefix("STARRED_") == "TERMINATOR"

    // ItemModelMixin: ITEM_MODEL read in ItemModelResolver.appendItemLayers
    @JvmStatic
    fun model(stack: ItemStack, model: Any?): Any? =
        if (enabled && model != null && swaps(stack.itemId)) BOW else model
}
