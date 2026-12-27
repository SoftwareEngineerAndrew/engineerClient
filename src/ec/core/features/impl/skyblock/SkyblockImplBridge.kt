@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.skyblock

import adm.ec.settings.Setting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.HudElement
import adm.features.splits.Splits as FreshSplits
import net.minecraft.client.gui.GuiGraphicsExtractor

object CommandKeybinds {
    val enabled: Boolean get() = adm.features.keybinds.Keybinds.enabled && adm.features.keybinds.Keybinds.commands
    val settings: MutableList<Setting<*>> = ArrayList()
    fun <S : Setting<*>> registerSetting(setting: S): S {
        if (settings.none { it === setting }) settings.add(setting)
        return setting
    }
}

object PetDisplay {
    val enabled: Boolean get() = adm.ec.features.player.PetDisplay.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.player.PetDisplay.settings
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.player.PetDisplay.registerSetting(setting)
    @JvmStatic fun countText(stack: net.minecraft.world.item.ItemStack, text: String?): String? =
        adm.ec.features.player.PetDisplay.countText(stack, text)
}

object Splits {
    val enabled: Boolean get() = FreshSplits.enabled
    val settings: MutableList<Setting<*>> = ArrayList()
    fun <S : Setting<*>> registerSetting(setting: S): S {
        if (settings.none { it === setting }) settings.add(setting)
        return setting
    }
    fun HUD(
        name: String,
        desc: String = "",
        toggleable: Boolean = true,
        x: Int = 10,
        y: Int = 10,
        scale: Float = 1f,
        render: GuiGraphicsExtractor.(Boolean) -> Pair<Int, Int>,
    ): HUDSetting {
        val elem = HudElement(x, y, scale, !toggleable) { g, ex -> g.render(ex) }
        return registerSetting(HUDSetting(name, elem, toggleable, desc))
    }
    var showTickTime: Boolean
        get() = FreshSplits.clock.value.contains("srv", ignoreCase = true) || FreshSplits.clock.value.equals("server", ignoreCase = true)
        set(_) {}
}
