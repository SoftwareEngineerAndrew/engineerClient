package com.engineerclient.skyblock

import adm.ec.settings.RenderableSetting.Companion.red
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.utils.customData
import adm.ec.utils.itemId
import adm.ec.utils.loreString
import adm.ec.utils.noControlCodes
import adm.ec.skyblock.LocationUtils
import com.engineerclient.gui.SlotPlan
import io.github.aeterna.gui.TooltipCache
import net.fabricmc.fabric.api.client.item.v1.ItemTooltipCallback
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen
import net.minecraft.world.inventory.Slot
import net.minecraft.core.component.DataComponentType
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.ChatFormatting
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.util.Unit as McUnit
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import java.util.IdentityHashMap
import java.util.Optional

object ItemTweaks : Module(
    name = "Item Tweaks",
    category = Category.SKYBLOCK,
    description = "Small item and tooltip tweaks, including Duplex/SE/FT/Rend bow badges and tooltips.",
    key = null,
    toggled = true,
) {
    private val removeGearScore by BooleanSetting("Remove Gear Score", false, desc = "Drops the Gear Score line from dungeon item tooltips.")
    private val noPearlCooldown by BooleanSetting("Disable Ender Pearl Cooldown", false, desc = "Ender pearls never show or wait on the vanilla cooldown on SkyBlock. Server-visible packet behavior.").red()
    private val itemQuality by BooleanSetting("Item Quality", true, desc = "Adds a dungeon item's stat boost and floor to its tooltip.")
    private val oldPlayerHead by BooleanSetting("Old Player Head Size", true, desc = "Draws player heads in slots and in hand at their smaller 1.8 size.")
    private val hideVanillaEnchants by BooleanSetting("Hide Vanilla Enchants", true, desc = "Drops the vanilla enchantment lines above SkyBlock lore.")
    private val noHotbarScroll by BooleanSetting("Disable Hotbar Scroll", false, desc = "The scroll wheel no longer changes your hotbar slot.")
    private val oldMasterStars by BooleanSetting("Old Master Stars", false, desc = "Master stars as red stars instead of a number.")
    private val hideCooldowns by BooleanSetting("Hide Item Cooldowns", false, desc = "No cooldown overlay on any item.")
    private val shovelPath by BooleanSetting("No Shovel Paths", true, desc = "Shovels don't make dirt paths in SkyBlock dungeons (allows AOTV on grass blocks).")
    private val qualityStyle by SelectorSetting("Item Quality Style", QualityStyle.FRACTION, desc = "Stat boost out of 50, or as a percent of the best.")
    private val termEnchantTag by BooleanSetting("Terminator Enchant Tag", true, desc = "Adds a colored Duplex / Soul Eater / Fatal Tempo / Rend / Inferno / Swarm tooltip and corner badge to SkyBlock bows in inventory and hotbar.")

    private val TERM_ULT_PATTERNS = listOf(
        "ultimate_reiterate" to ("Duplex" to "§c"),
        "ultimate_duplex" to ("Duplex" to "§c"),
        "ultimate_soul_eater" to ("Soul Eater" to "§d"),
        "ultimate_fatal_tempo" to ("Fatal Tempo" to "§6"),
        "ultimate_rend" to ("Rend" to "§e"),
        "ultimate_inferno" to ("Inferno" to "§4"),
        "ultimate_swarm" to ("Swarm" to "§a"),
    )
    private val TERM_ULT_BADGES = mapOf(
        "ultimate_reiterate" to "§cDP",
        "ultimate_duplex" to "§cDP",
        "ultimate_soul_eater" to "§dSE",
        "ultimate_fatal_tempo" to "§6FT",
        "ultimate_rend" to "§eRD",
        "ultimate_inferno" to "§4IF",
        "ultimate_swarm" to "§aSW",
    )

    private fun boldBadge(badge: String): String =
        if (badge.length >= 2 && badge[0] == '§' && !badge.contains("§l")) {
            "${badge.substring(0, 2)}§l${badge.substring(2)}"
        } else {
            "§l$badge"
        }
    private val BOW_ITEM_IDS = setOf(
        "TERMINATOR",
        "JUJU_SHORTBOW",
        "LAST_BREATH",
        "ARTISANAL_SHORTBOW",
        "MOSQUITO_BOW",
        "SPIRIT_SHORTBOW",
        "BONEMERANG",
        "SAVANNA_BOW",
        "RUNAANS_BOW",
        "DRAGON_SHORTBOW",
        "MAGMA_BOW",
        "VENOMS_TOUCH",
    )
    private val TERM_LORE_RE = Regex("""\b(Duplex|Soul Eater|Fatal Tempo|Rend|Inferno|Swarm)\s+([IVXLCDM]+|\d+)\b""", RegexOption.IGNORE_CASE)

    init {
        ItemTooltipCallback.EVENT.register { stack, _, _, lines ->
            if (!enabled) return@register
            if (removeGearScore) dropGearScore(lines)
            if (termEnchantTag) {
                terminatorUltimate(stack)?.let { (tooltipLine, _) ->
                    val plainTag = tooltipLine.noControlCodes
                    if (lines.none { it.string.noControlCodes == plainTag }) {
                        val comp = Component.literal(tooltipLine)
                        if (lines.size >= 1) lines.add(1, comp) else lines.add(comp)
                    }
                }
            }
            if (itemQuality) {
                val data = stack.customData
                val boost = data.getInt("baseStatBoostPercentage").orElse(null) ?: return@register
                val tier = data.getInt("item_tier").orElse(null) ?: return@register
                val floor = floorOf(tier, data.getString("dungeon_skill_req").orElse(""))
                val shown = if (qualityStyle == QualityStyle.PERCENT) "${boost * 2}%" else "$boost/50"
                lines.add(Component.literal("§4Stat boost: $shown req: $floor"))
            }
        }
        SlotPlan.register(object : SlotPlan.Provider {
            override val name = "ItemTweaksTerm"
            override fun epoch(screen: AbstractContainerScreen<*>): Long =
                if (enabled && termEnchantTag) 1L else 0L

            override fun decorate(
                screen: AbstractContainerScreen<*>,
                slot: Slot,
                stack: ItemStack,
                out: SlotPlan.Deco,
            ) {
                if (!enabled || !termEnchantTag || stack.isEmpty) return
                val (_, badge) = terminatorUltimate(stack) ?: return
                out.textOver(boldBadge(badge), 0.5f, 0.5f, 0.68f, 0xFFFFFFFF.toInt())
            }
        })
    }

    internal fun isBowLike(itemId: String, displayName: String, isVanillaBow: Boolean = false): Boolean {
        if (isVanillaBow) return true
        if (itemId.uppercase() in BOW_ITEM_IDS) return true
        val clean = displayName.noControlCodes
        return clean.contains("Terminator", ignoreCase = true) ||
            clean.contains("Shortbow", ignoreCase = true) ||
            clean.contains("Last Breath", ignoreCase = true) ||
            clean.contains("Bonemerang", ignoreCase = true) ||
            clean.contains("Bow", ignoreCase = true)
    }

    internal fun terminatorUltimateFromMeta(
        itemId: String,
        displayName: String,
        enchantLevels: Map<String, Int>,
        loreLines: List<String>,
        isVanillaBow: Boolean = false,
    ): Pair<String, String>? {
        if (!isBowLike(itemId, displayName, isVanillaBow)) return null
        for ((key, info) in TERM_ULT_PATTERNS) {
            val lvl = enchantLevels[key] ?: continue
            if (lvl > 0) {
                val (label, color) = info
                val roman = toRoman(lvl)
                return "$color§l[$label $roman]" to (TERM_ULT_BADGES[key] ?: "$color${label.take(2).uppercase()}")
            }
        }
        for (line in loreLines) {
            val m = TERM_LORE_RE.find(line.noControlCodes) ?: continue
            val name = m.groupValues[1].lowercase()
            val lvl = m.groupValues[2].uppercase()
            val key = when (name) {
                "duplex" -> "ultimate_duplex"
                "soul eater" -> "ultimate_soul_eater"
                "fatal tempo" -> "ultimate_fatal_tempo"
                "rend" -> "ultimate_rend"
                "inferno" -> "ultimate_inferno"
                "swarm" -> "ultimate_swarm"
                else -> continue
            }
            val (label, color) = TERM_ULT_PATTERNS.first { it.first == key }.second
            return "$color§l[$label $lvl]" to (TERM_ULT_BADGES[key] ?: "$color${label.take(2).uppercase()}")
        }
        return null
    }

    internal fun terminatorUltimate(stack: ItemStack): Pair<String, String>? {
        if (stack.isEmpty) return null
        val id = stack.itemId
        val name = stack.hoverName.string
        val isVanillaBow = stack.`is`(Items.BOW) || stack.`is`(Items.CROSSBOW)
        if (!isBowLike(id, name, isVanillaBow)) return null
        val data = stack.customData
        var enchObj = data.getCompoundOrEmpty("enchantments")
        if (enchObj.isEmpty) {
            enchObj = data.getCompoundOrEmpty("ExtraAttributes").getCompoundOrEmpty("enchantments")
        }
        val enchMap = HashMap<String, Int>(6)
        for ((key, _) in TERM_ULT_PATTERNS) {
            enchObj.getInt(key).ifPresent { enchMap[key] = it }
        }
        return terminatorUltimateFromMeta(id, name, enchMap, stack.loreString, isVanillaBow)
    }

    @JvmStatic
    fun drawHotbarBadge(graphics: net.minecraft.client.gui.GuiGraphicsExtractor, stack: ItemStack, x: Int, y: Int) {
        if (!enabled || !termEnchantTag || stack.isEmpty) return
        val (_, badge) = terminatorUltimate(stack) ?: return
        val font = mc.font
        graphics.pose().pushMatrix()
        try {
            graphics.pose().translate(x + 0.5f, y + 0.5f)
            graphics.pose().scale(0.68f, 0.68f)
            graphics.text(font, boldBadge(badge), 0, 0, 0xFFFFFFFF.toInt(), true)
        } finally {
            graphics.pose().popMatrix()
        }
    }

    private fun toRoman(n: Int): String = when (n) {
        1 -> "I"
        2 -> "II"
        3 -> "III"
        4 -> "IV"
        5 -> "V"
        else -> n.toString()
    }

    enum class QualityStyle(private val label: String) { FRACTION("Out of 50"), PERCENT("Percent"); override fun toString() = label }

    // MM drops share item_tier 4-7 w/ F4-F7; Catacombs requirement distinguishes
    private fun floorOf(tier: Int, req: String): String {
        if (tier <= 0) return "E"
        if (tier >= 8) return "M${tier - 3}"
        val level = if (req.startsWith("CATACOMBS:")) req.substring(10).toIntOrNull() ?: 0 else 0
        return if (tier >= 4 && level - tier > 19) "M${tier - 3}" else "F$tier"
    }

    private const val CIRCLED = "➊➋➌➍➎"

    fun redStarsOn(): Boolean = enabled && oldMasterStars

    private val hoverNames = IdentityHashMap<Component, Component>()

    // hot path: every item name; cache rewrite per name
    @JvmStatic
    fun hoverName(name: Component): Component {
        if (!enabled || !oldMasterStars) return name
        if (!mc.isSameThread) return redStars(name) ?: name
        hoverNames[name]?.let { return it }
        val shown = redStars(name) ?: name
        if (hoverNames.size >= 512) hoverNames.clear()
        hoverNames[name] = shown
        return shown
    }

    // "✪✪✪✪✪➋" old look: first two stars red, no number
    private fun redStars(name: Component): Component? {
        val chars = StringBuilder()
        val styles = ArrayList<Style>()
        name.visit(FormattedText.StyledContentConsumer<McUnit> { style, piece ->
            for (c in piece) { chars.append(c); styles.add(style) }
            Optional.empty()
        }, Style.EMPTY)
        val digit = chars.indexOfFirst { it in CIRCLED }
        if (digit < 0) return null
        val master = CIRCLED.indexOf(chars[digit]) + 1
        var start = digit
        while (start > 0 && chars[start - 1] == '✪') start--
        if (digit - start < master) return null
        val red = styles[start].withColor(ChatFormatting.RED)
        for (i in start until start + master) styles[i] = red
        chars.deleteCharAt(digit)
        styles.removeAt(digit)
        val out = Component.empty()
        var i = 0
        while (i < chars.length) {
            var j = i
            while (j < chars.length && styles[j] == styles[i]) j++
            out.append(Component.literal(chars.substring(i, j)).setStyle(styles[i]))
            i = j
        }
        return out
    }

    private fun dropGearScore(lines: MutableList<Component>) {
        var i = 0
        while (i < lines.size) {
            if (GearScorePrefix.matches(lines[i])) lines.removeAt(i) else i++
        }
    }

    private object GearScorePrefix : FormattedText.ContentConsumer<McUnit> {
        private const val PREFIX = "Gear Score: "
        private var seen = 0

        fun matches(line: Component): Boolean {
            seen = 0
            line.visit(this)
            return seen == PREFIX.length
        }

        override fun accept(piece: String): Optional<McUnit> {
            val take = minOf(PREFIX.length - seen, piece.length)
            if (!piece.regionMatches(0, PREFIX, seen, take)) {
                seen = -1
                return FormattedText.STOP_ITERATION
            }
            seen += take
            return if (seen == PREFIX.length) FormattedText.STOP_ITERATION else Optional.empty()
        }
    }

    fun noPearlCooldown(): Boolean = enabled && noPearlCooldown && LocationUtils.isInSkyblock

    @JvmStatic
    fun hidesCooldowns(): Boolean = enabled && hideCooldowns

    @JvmStatic
    fun smallHead(stack: ItemStack): Boolean = enabled && oldPlayerHead && stack.`is`(Items.PLAYER_HEAD)

    @JvmStatic
    fun hidesVanillaTooltip(type: DataComponentType<*>, stack: ItemStack): Boolean =
        enabled && hideVanillaEnchants && (type === DataComponents.ENCHANTMENTS || type === DataComponents.STORED_ENCHANTMENTS) &&
            (LocationUtils.isInSkyblock || stack.itemId.isNotEmpty())

    @JvmStatic
    fun lockHotbarWheel(): Boolean = enabled && noHotbarScroll

    // dungeons: shovel (AOTV etc) right-click on grass makes no client path; click still sent
    @JvmStatic
    fun noShovelPath(stack: net.minecraft.world.item.ItemStack): Boolean =
        enabled && shovelPath && LocationUtils.isInSkyblock && adm.ec.skyblock.DungeonUtils.inDungeons && stack.`is`(net.minecraft.tags.ItemTags.SHOVELS)
}
