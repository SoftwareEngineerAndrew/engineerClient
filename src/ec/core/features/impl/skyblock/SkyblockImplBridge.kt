@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.skyblock

import adm.ec.features.Module
import adm.features.splits.Splits as FreshSplits

object CommandKeybinds : Module("Command Keybinds")
object PetDisplay : Module("Pet Display") {
    @JvmStatic fun countText(stack: net.minecraft.world.item.ItemStack, text: String): String =
        adm.ec.features.player.PetDisplay.countText(stack, text)
}
object Splits : Module("Splits") {
    var showTickTime: Boolean
        get() = FreshSplits.clock.value.contains("srv", ignoreCase = true) || FreshSplits.clock.value.equals("server", ignoreCase = true)
        set(_) {}
}
