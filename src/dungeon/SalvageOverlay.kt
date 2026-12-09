package com.engineerclient.dungeon

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.events.GuiEvent
import com.adm.events.ScreenCloseEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.customData
import com.adm.utils.itemId
import com.adm.utils.skyblock.LocationUtils
import net.minecraft.client.gui.screens.Screen
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.Inventory

import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.util.IdentityHashMap

object SalvageOverlay : Module(
    name = "Salvage Overlay",
    category = Category.DUNGEON,
    description = "Highlights dungeon gear worth salvaging in your inventory and containers.",
    key = null,
) {
    private val lowColor by ColorSetting("Highlight Color", Color(0, 255, 255, 160 / 255f), true, desc = "Gear under 50% quality.")
    private val maxColor by ColorSetting("50% Stats Color", Color(255, 0, 0, 160 / 255f), true, desc = "Gear at 50% quality.")
    private val junkOn by BooleanSetting("Highlight Junk", false, desc = "Highlights common dungeon junk in the Trades, Booster Cookie and Ophelia menus.")
    private val junkColor by ColorSetting("Junk Color", Color(255, 170, 0, 160 / 255f), true, desc = "Color of junk items.").withDependency { junkOn }

    private val blacklist = setOf("ICE_SPRAY_WAND", "STARRED_ICE_SPRAY_WAND")
    private val ARMOR = listOf(EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET)

    private val JUNK = setOf(
        "Defuse Kit", "Lever", "Torch", "Stone Button", "Tripwire Hook", "Journal Entry", "Training Weights",
        "Mimic Fragment", "Healing VIII Splash Potion", "Premium Flesh", "Decoy", "Trap", "Inflatable Jerry",
    )
    private val JUNK_MENUS = setOf("Trades", "Booster Cookie", "Ophelia")

    private class Decision(val data: CustomData?, val name: Component, val boost: Int, val junk: Boolean)
    private val decisions = IdentityHashMap<ItemStack, Decision>()

    // boost MIN_VALUE = not highlighted; cached until stack's CUSTOM_DATA or name component instance changes
    private fun decisionOf(stack: ItemStack): Decision {
        val data = stack.get(DataComponents.CUSTOM_DATA)
        val name = stack.hoverName
        decisions[stack]?.let { if (it.data === data && it.name === name) return it }
        val text = name.string
        val boost = stack.customData.getInt("baseStatBoostPercentage").orElse(null)
            ?.takeUnless { stack.itemId in blacklist || text.contains('✪') } ?: Int.MIN_VALUE
        if (decisions.size >= 1024) decisions.clear()
        return Decision(data, name, boost, junkName(text) in JUNK).also { decisions[stack] = it }
    }

    private fun junkName(name: String): String {
        val x = name.lastIndexOf(" x")
        if (x < 0 || x + 2 == name.length) return name
        for (i in x + 2 until name.length) if (!name[i].isDigit()) return name
        return name.substring(0, x)
    }

    private var menuScreen: Screen? = null
    private var junkMenu = false

    private fun junkMenu(screen: Screen): Boolean {
        if (screen !== menuScreen) {
            menuScreen = screen
            junkMenu = screen.title.string in JUNK_MENUS
        }
        return junkMenu
    }

    // worn-armor identities are an input (worn pieces aren't highlighted): part of the plan epoch, no per-frame scan
    private fun armorEpoch(): Long {
        val me = mc.player ?: return 0L
        var e = 1L
        for (i in ARMOR.indices) e = e * 31 + System.identityHashCode(me.getItemBySlot(ARMOR[i]))
        return e
    }

    init {
        // Cache only lives while a screen is open: old stacks and the screen aren't held after.
        on<ScreenCloseEvent> { decisions.clear(); menuScreen = null }

        // highlights planned per slot (SlotPlan) when the stack or settings/armor change; replayed as fills each frame
        com.engineerclient.gui.SlotPlan.register(object : com.engineerclient.gui.SlotPlan.Provider {
            override val name = "Salvage Overlay"
            override fun epoch(screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>): Long {
                if (!enabled || !LocationUtils.isInSkyblock) return 0L
                var e = (if (junkOn) 2L else 1L)
                e = e * 31 + junkColor.rgba
                e = e * 31 + maxColor.rgba
                e = e * 31 + lowColor.rgba
                e = e * 31 + (if (junkMenu(screen)) 1 else 0)
                return e * 31 + armorEpoch()
            }

            override fun decorate(
                screen: net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<*>,
                slot: net.minecraft.world.inventory.Slot, stack: ItemStack, out: com.engineerclient.gui.SlotPlan.Deco,
            ) {
                if (!enabled || !LocationUtils.isInSkyblock || stack.isEmpty) return
                val decision = decisionOf(stack)
                if (decision.junk && junkOn && slot.container is Inventory && junkMenu(screen)) {
                    out.fill(0, 0, 16, 16, junkColor.rgba)
                    return
                }
                val boost = decision.boost
                if (boost == Int.MIN_VALUE) return
                val me = mc.player ?: return
                if (ARMOR.any { me.getItemBySlot(it) === stack }) return
                val color = if (boost >= 50) maxColor else lowColor
                out.fill(0, 0, 16, 16, color.rgba)
            }
        })
    }
}
