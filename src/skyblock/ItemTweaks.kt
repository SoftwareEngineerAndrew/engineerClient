package com.engineerclient.skyblock

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.features.*
import com.adm.features.impl.dungeon.SecretClicked
import com.adm.utils.*
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.fabricmc.fabric.api.client.screen.v1.*
import net.minecraft.ChatFormatting
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.core.component.*
import net.minecraft.network.chat.*
import net.minecraft.tags.ItemTags
import net.minecraft.util.Unit as McUnit
import net.minecraft.world.item.*
import java.util.*

object CloseChestOnKey {
    private val dropdown = DropdownSetting("Chests", desc = "Closing secret chests.")
    private val on = BooleanSetting("Close Chest On Key", false, desc = "Closes a secret chest when you press a movement or sneak key.").withDependency { dropdown.value }
    private val closeOnMove = ScreenKeyboardEvents.AllowKeyPress { _, key ->
        val mc = Minecraft.getInstance(); val o = mc.options
        val move = o.keyUp.matches(key) || o.keyLeft.matches(key) || o.keyDown.matches(key) || o.keyRight.matches(key) || o.keyShift.matches(key)
        !(SecretClicked.enabled && on.value && DungeonUtils.inDungeons && move && (mc.player?.closeContainer() != null || true))
    }
    fun install() {
        SecretClicked.registerSetting(dropdown); SecretClicked.registerSetting(on)
        ScreenEvents.AFTER_INIT.register { _, screen, _, _ ->
            if (screen is AbstractContainerScreen<*> && (screen.title.string == "Chest" || screen.title.string == "Large Chest"))
                ScreenKeyboardEvents.allowKeyPress(screen).register(closeOnMove)
        }
    }
}

object ItemTweaks : Module("Item Tweaks", null, Category.SKYBLOCK, "Small item and tooltip tweaks.") {
    private val removeGearScore by BooleanSetting("Remove Gear Score", false, desc = "Drops the Gear Score line from dungeon item tooltips.")
    private val noPearlCooldown by BooleanSetting("Disable Ender Pearl Cooldown", false, desc = "Ender pearls never show or wait on the vanilla cooldown.")
    private val itemQuality by BooleanSetting("Item Quality", true, desc = "Adds a dungeon item's stat boost and floor to its tooltip.")
    private val oldPlayerHead by BooleanSetting("Old Player Head Size", true, desc = "Draws player heads in slots and in hand at their smaller 1.8 size.")
    private val hideVanillaEnchants by BooleanSetting("Hide Vanilla Enchants", true, desc = "Drops the vanilla enchantment lines above SkyBlock lore.")
    private val noHotbarScroll by BooleanSetting("Disable Hotbar Scroll", true, desc = "The scroll wheel no longer changes your hotbar slot.")
    private val oldMasterStars by BooleanSetting("Old Master Stars", false, desc = "Master stars as red stars instead of a number.")
    private val hideCooldowns by BooleanSetting("Hide Item Cooldowns", false, desc = "No cooldown overlay on any item.")
    private val shovelPath by BooleanSetting("No Shovel Paths", true, desc = "Shovels don't make dirt paths in dungeons.")
    private val qualityStyle by SelectorSetting("Item Quality Style", QualityStyle.FRACTION, desc = "Stat boost out of 50, or as a percent of the best.")

    enum class QualityStyle(private val label: String) { FRACTION("Out of 50"), PERCENT("Percent"); override fun toString() = label }
    private const val CIRCLED = "➊➋➌➍➎"
    private val hoverNames = IdentityHashMap<Component, Component>()

    init {
        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            if (!enabled) return@register
            if (removeGearScore) { var i = 0; while (i < lines.size) if (GearScorePrefix.matches(lines[i])) lines.removeAt(i) else i++ }
            if (itemQuality) {
                val data = stack.customData; val boost = data.getInt("baseStatBoostPercentage").orElse(null) ?: return@register
                val tier = data.getInt("item_tier").orElse(null) ?: return@register
                val req = data.getString("dungeon_skill_req").orElse("")
                val level = if (req.startsWith("CATACOMBS:")) req.substring(10).toIntOrNull() ?: 0 else 0
                val floor = when { tier <= 0 -> "E"; tier >= 8 -> "M${tier - 3}"; tier >= 4 && level - tier > 19 -> "M${tier - 3}"; else -> "F$tier" }
                lines.add(Component.literal("§4Stat boost: ${if (qualityStyle == QualityStyle.PERCENT) "${boost * 2}%" else "$boost/50"} req: $floor"))
            }
        }
    }

    fun redStarsOn() = enabled && oldMasterStars
    @JvmStatic fun hoverName(name: Component): Component {
        if (!enabled || !oldMasterStars) return name
        if (!mc.isSameThread) return redStars(name) ?: name
        return hoverNames[name] ?: (redStars(name) ?: name).also { if (hoverNames.size >= 512) hoverNames.clear(); hoverNames[name] = it }
    }

    private fun redStars(name: Component): Component? {
        val chars = StringBuilder(); val styles = ArrayList<Style>()
        name.visit(FormattedText.StyledContentConsumer<McUnit> { style, piece -> for (c in piece) { chars.append(c); styles.add(style) }; Optional.empty() }, Style.EMPTY)
        val digit = chars.indexOfFirst { it in CIRCLED }; if (digit < 0) return null
        val master = CIRCLED.indexOf(chars[digit]) + 1; var start = digit
        while (start > 0 && chars[start - 1] == '✪') start--
        if (digit - start < master) return null
        val red = styles[start].withColor(ChatFormatting.RED)
        for (i in start until start + master) styles[i] = red
        chars.deleteCharAt(digit); styles.removeAt(digit)
        val out = Component.empty(); var i = 0
        while (i < chars.length) { var j = i; while (j < chars.length && styles[j] == styles[i]) j++; out.append(Component.literal(chars.substring(i, j)).setStyle(styles[i])); i = j }
        return out
    }

    private object GearScorePrefix : FormattedText.ContentConsumer<McUnit> {
        private const val PREFIX = "Gear Score: "; private var seen = 0
        fun matches(line: Component): Boolean { seen = 0; line.visit(this); return seen == PREFIX.length }
        override fun accept(piece: String): Optional<McUnit> {
            val take = minOf(PREFIX.length - seen, piece.length)
            if (!piece.regionMatches(0, PREFIX, seen, take)) { seen = -1; return FormattedText.STOP_ITERATION }
            seen += take; return if (seen == PREFIX.length) FormattedText.STOP_ITERATION else Optional.empty()
        }
    }

    fun noPearlCooldown() = enabled && noPearlCooldown
    @JvmStatic fun hidesCooldowns() = enabled && hideCooldowns
    @JvmStatic fun smallHead(stack: ItemStack) = enabled && oldPlayerHead && stack.`is`(Items.PLAYER_HEAD)
    @JvmStatic fun hidesVanillaTooltip(type: DataComponentType<*>, stack: ItemStack) =
        enabled && hideVanillaEnchants && (type === DataComponents.ENCHANTMENTS || type === DataComponents.STORED_ENCHANTMENTS) && (LocationUtils.isInSkyblock || stack.itemId.isNotEmpty())
    @JvmStatic fun lockHotbarWheel() = enabled && noHotbarScroll
    @JvmStatic fun noShovelPath(stack: ItemStack) = enabled && shovelPath && DungeonUtils.inDungeons && stack.`is`(ItemTags.SHOVELS)
}
