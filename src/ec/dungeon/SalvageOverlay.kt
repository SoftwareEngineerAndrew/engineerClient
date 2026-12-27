package com.engineerclient.dungeon

import adm.ec.events.ScreenCloseEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.skyblock.LocationUtils
import adm.ec.utils.Color
import adm.ec.utils.customData
import adm.ec.utils.itemId
import com.engineerclient.gui.SlotPlan
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.player.Inventory
import net.minecraft.world.inventory.Slot
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.component.CustomData
import java.util.IdentityHashMap

/**
 * Highlights salvageable dungeon mob drops and optional vendor-menu junk items inside containers.
 */
object SalvageOverlay : Module(
    name = "Salvage Overlay",
    category = Category.DUNGEON,
    description = "Highlights salvageable dungeon drops and optional junk items in container menus.",
    key = null,
) {
    val salvageTint by ColorSetting(
        "Salvageable Tint",
        Color(0x9938BDF8.toInt()),
        allowAlpha = true,
        desc = "Slot highlight for salvageable dungeon mob drops.",
    )
    val topRollTint by ColorSetting(
        "Max Quality Tint",
        Color(0x99F43F5E.toInt()),
        allowAlpha = true,
        desc = "Slot highlight for 50/50 top-stat dungeon drops.",
    )
    val ignoreStarred by BooleanSetting(
        "Ignore Starred Gear",
        true,
        desc = "Do not highlight starred or upgraded dungeon items.",
    )
    val skipTopRoll by BooleanSetting(
        "Skip Max Quality",
        false,
        desc = "Leave 50/50 top-stat drops unhighlighted.",
    )
    val junkEnabled by BooleanSetting(
        "Mark Dungeon Junk",
        false,
        desc = "Highlights common dungeon junk items in sellable vendor menus.",
    )
    val junkTint by ColorSetting(
        "Dungeon Junk Tint",
        Color(0x99F59E0B.toInt()),
        allowAlpha = true,
        desc = "Slot highlight for dungeon junk items.",
    ).withDependency { junkEnabled }

    internal enum class Tag { NONE, SALVAGE, TOP_ROLL, JUNK }

    private val ARMOR_SLOTS = arrayOf(
        EquipmentSlot.HEAD,
        EquipmentSlot.CHEST,
        EquipmentSlot.LEGS,
        EquipmentSlot.FEET,
    )
    private val PROTECTED_DROP_IDS = setOf(
        "ICE_SPRAY_WAND",
        "STARRED_ICE_SPRAY_WAND",
        "BONZO_STAFF",
        "SPIRIT_BOW",
        "LIVID_DAGGER",
        "SHADOW_FURY",
        "GIANT_SWORD",
        "DARK_CLAYMORE",
        "LAST_BREATH",
        "FELTHORN_REAPER",
        "BOUQUET_OF_LIES",
    )
    private val VENDOR_TITLES = setOf("Trades", "Booster Cookie", "Ophelia")
    private val JUNK_ITEMS = setOf(
        "Defuse Kit",
        "Lever",
        "Torch",
        "Stone Button",
        "Tripwire Hook",
        "Journal Entry",
        "Training Weights",
        "Mimic Fragment",
        "Healing VIII Splash Potion",
        "Premium Flesh",
        "Decoy",
        "Trap",
        "Inflatable Jerry",
    )
    private val STACK_COUNT_RE = Regex("\\s+x\\d+$")

    private class CachedSlot(
        val customData: CustomData?,
        val name: Component,
        val ignoreStarred: Boolean,
        val skipTopRoll: Boolean,
        val dropTag: Tag,
        val isJunk: Boolean,
    )

    private val slotCache = IdentityHashMap<ItemStack, CachedSlot>()
    private var lastScreen: Screen? = null
    private var lastVendorFlag = false

    internal fun isDungeonJunkName(displayName: String): Boolean {
        val base = STACK_COUNT_RE.replace(displayName.trim(), "")
        return base in JUNK_ITEMS
    }

    internal fun classifyDrop(
        itemId: String,
        displayName: String,
        statBoost: Int?,
        upgradeLevel: Int,
        ignoreStarred: Boolean,
        skipTopRoll: Boolean,
    ): Tag {
        if (statBoost == null) return Tag.NONE
        if (itemId in PROTECTED_DROP_IDS) return Tag.NONE
        if (ignoreStarred && (upgradeLevel > 0 || displayName.contains('✪'))) return Tag.NONE
        return if (statBoost >= 50) {
            if (skipTopRoll) Tag.NONE else Tag.TOP_ROLL
        } else {
            Tag.SALVAGE
        }
    }

    private fun lookupSlot(stack: ItemStack): CachedSlot {
        val data = stack.get(DataComponents.CUSTOM_DATA)
        val name = stack.hoverName
        val starFlag = ignoreStarred
        val skipTop = skipTopRoll
        val hit = slotCache[stack]
        if (hit != null && hit.customData === data && hit.name === name &&
            hit.ignoreStarred == starFlag && hit.skipTopRoll == skipTop
        ) {
            return hit
        }

        val tag = stack.customData
        val boost = tag.getInt("baseStatBoostPercentage").orElse(null)
        val upgrades = tag.getInt("upgrade_level").orElse(0)
        val text = name.string
        val dropTag = classifyDrop(stack.itemId, text, boost, upgrades, starFlag, skipTop)
        val isJunk = isDungeonJunkName(text)

        if (slotCache.size >= 1024) slotCache.clear()
        return CachedSlot(data, name, starFlag, skipTop, dropTag, isJunk).also { slotCache[stack] = it }
    }

    private fun isVendorScreen(screen: Screen): Boolean {
        if (screen !== lastScreen) {
            lastScreen = screen
            lastVendorFlag = screen.title.string in VENDOR_TITLES
        }
        return lastVendorFlag
    }

    private fun wornArmorSignature(): Long {
        val player = mc.player ?: return 0L
        var sig = 17L
        for (slot in ARMOR_SLOTS) {
            sig = sig * 31L + System.identityHashCode(player.getItemBySlot(slot))
        }
        return sig
    }

    init {
        on<ScreenCloseEvent> {
            slotCache.clear()
            lastScreen = null
            lastVendorFlag = false
        }

        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "Salvage Overlay"

            override fun epoch(screen: AbstractContainerScreen<*>): Long {
                if (!enabled || !LocationUtils.isInSkyblock) return 0L
                var h = 11L
                h = h * 31L + salvageTint.rgba
                h = h * 31L + topRollTint.rgba
                h = h * 31L + junkTint.rgba
                h = h * 31L + (if (ignoreStarred) 1L else 0L)
                h = h * 31L + (if (skipTopRoll) 2L else 0L)
                h = h * 31L + (if (junkEnabled && isVendorScreen(screen)) 4L else 0L)
                return h * 31L + wornArmorSignature()
            }

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || !LocationUtils.isInSkyblock || stack.isEmpty) return
                val cached = lookupSlot(stack)
                if (junkEnabled && cached.isJunk && slot.container is Inventory && isVendorScreen(screen)) {
                    out.fill(0, 0, 16, 16, junkTint.rgba)
                    return
                }
                if (cached.dropTag == Tag.NONE) return
                val player = mc.player ?: return
                if (ARMOR_SLOTS.any { player.getItemBySlot(it) === stack }) return
                val tint = if (cached.dropTag == Tag.TOP_ROLL) topRollTint else salvageTint
                out.fill(0, 0, 16, 16, tint.rgba)
            }
        })
    }
}
