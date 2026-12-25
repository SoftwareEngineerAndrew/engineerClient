@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.skyblock

import adm.ec.features.Module

object CommandKeybinds : Module("Command Keybinds")
object PetDisplay : Module("Pet Display") {
    @JvmStatic fun countText(stack: net.minecraft.world.item.ItemStack, text: String): String = text
}
object Splits : Module("Splits") {
    @JvmField var showTickTime: Boolean = false
}
