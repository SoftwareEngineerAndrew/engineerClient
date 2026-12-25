package adm.ec.features.player

import adm.ec.events.MessageEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.HudElement
import adm.ec.skyblock.ActionBarListener
import adm.ec.utils.Colors
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.textDim
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.roundToInt

/**
 * Customizes vanilla HUD element visibility, parses Skyblock action-bar stats, and renders a configurable status HUD.
 */
object PlayerDisplay : Module(
    name = "PlayerDisplay",
    category = Category.SKYBLOCK,
    description = "Hides selected vanilla HUD/action-bar bars and renders colored Skyblock player stats.",
) {
    val hideElements by DropdownSetting("Hide Elements", false, desc = "Toggle which vanilla HUD elements are hidden.")
    val hideArmor by BooleanSetting("Armor", false, desc = "Hide the vanilla armor bar.").withDependency { hideElements }
    val hideFood by BooleanSetting("Food", false, desc = "Hide the vanilla hunger bar.").withDependency { hideElements }
    val hideHearts by BooleanSetting("Hearts", false, desc = "Hide the vanilla health hearts.").withDependency { hideElements }
    val hideXpLevel by BooleanSetting("XP Level", false, desc = "Hide the vanilla experience level and bar.").withDependency { hideElements }
    val hideHotbar by BooleanSetting("Hotbar", false, desc = "Hide the vanilla hotbar.").withDependency { hideElements }

    val hideActionBarElements by DropdownSetting("Hide Action Bar Elements", false, desc = "Strip selected segments from the Skyblock action bar.")
    val hideActionHealth by BooleanSetting("Action Bar Health", false, desc = "Hide health segment from action bar.").withDependency { hideActionBarElements }
    val hideActionMana by BooleanSetting("Action Bar Mana", false, desc = "Hide mana segment from action bar.").withDependency { hideActionBarElements }
    val hideActionOverflow by BooleanSetting("Action Bar Overflow Mana", false, desc = "Hide overflow mana segment from action bar.").withDependency { hideActionBarElements }
    val hideActionDefense by BooleanSetting("Action Bar Defense", false, desc = "Hide defense segment from action bar.").withDependency { hideActionBarElements }
    val hideActionVitality by BooleanSetting("Action Bar Vitality", false, desc = "Hide vitality segment from action bar.").withDependency { hideActionBarElements }

    val overflowManaGroup by DropdownSetting("Overflow Mana", false, desc = "Options for formatting overflow mana display.")
    val separateOverflowMana by BooleanSetting("Separate Overflow Mana", false, desc = "Render overflow mana separately from regular mana.").withDependency { overflowManaGroup }
    val hideZeroOverflow by BooleanSetting("Hide 0 Overflow", true, desc = "Hide overflow mana when its value is zero.").withDependency { overflowManaGroup }
    val showIcons by BooleanSetting("Show Icons", true, desc = "Display Unicode stat icons beside stat values.").withDependency { overflowManaGroup }

    val healthColor by ColorSetting("Health Color", Colors.MINECRAFT_RED, allowAlpha = false, desc = "Color for Health display.")
    val manaColor by ColorSetting("Mana Color", Colors.MINECRAFT_AQUA, allowAlpha = false, desc = "Color for Mana display.")
    val overflowColor by ColorSetting("Overflow Color", Colors.MINECRAFT_DARK_AQUA, allowAlpha = false, desc = "Color for Overflow Mana display.")
    val defenseColor by ColorSetting("Defense Color", Colors.MINECRAFT_GREEN, allowAlpha = false, desc = "Color for Defense display.")
    val vitalityColor by ColorSetting("Vitality Color", Colors.MINECRAFT_DARK_RED, allowAlpha = false, desc = "Color for Vitality display.")
    val ehpColor by ColorSetting("EHP Color", Colors.MINECRAFT_GOLD, allowAlpha = false, desc = "Color for Effective HP display.")
    val speedColor by ColorSetting("Speed Color", Colors.WHITE, allowAlpha = false, desc = "Color for Speed display.")

    val statsHud by HUDSetting(
        "Stats HUD",
        HudElement(x = 10, y = 180, scale = 1f, enabled = false, render = { g, ex -> renderStatsHud(g, ex) }),
        toggleable = true,
        desc = "Configurable compact HUD displaying parsed Skyblock stats.",
    )

    private val HEALTH_RE = Regex("([\\d,]+)/([\\d,]+)❤")
    private val MANA_RE = Regex("([\\d,]+)/([\\d,]+)✎")
    private val OVERFLOW_RE = Regex("([\\d,]+)ʬ")
    private val DEFENSE_RE = Regex("([\\d,]+)❈\\s*Defense")
    private val VITALITY_RE = Regex("([\\d,.]+)♨")

    const val MASK_ARMOR = 1 shl 0
    const val MASK_FOOD = 1 shl 1
    const val MASK_HEARTS = 1 shl 2
    const val MASK_XP = 1 shl 3
    const val MASK_HOTBAR = 1 shl 4

    @Volatile var vitality: Float = 0f
        private set

    init {
        on<MessageEvent> {
            if (!overlay) return@on
            val clean = text.noControlCodes
            ActionBarListener.lastLine = clean
            parseActionBar(clean)
        }
    }

    /** Returns a bitmask of vanilla HUD layers that should be suppressed. */
    fun vanillaHideMask(): Int {
        if (!enabled) return 0
        var mask = 0
        if (hideArmor) mask = mask or MASK_ARMOR
        if (hideFood) mask = mask or MASK_FOOD
        if (hideHearts) mask = mask or MASK_HEARTS
        if (hideXpLevel) mask = mask or MASK_XP
        if (hideHotbar) mask = mask or MASK_HOTBAR
        return mask
    }

    private fun parseActionBar(clean: String) {
        HEALTH_RE.find(clean)?.let {
            ActionBarListener.currentHealth = it.groupValues[1].replace(",", "").toIntOrNull() ?: 0
            ActionBarListener.maxHealth = it.groupValues[2].replace(",", "").toIntOrNull() ?: 0
        }
        MANA_RE.find(clean)?.let {
            ActionBarListener.currentMana = it.groupValues[1].replace(",", "").toIntOrNull() ?: 0
            ActionBarListener.maxMana = it.groupValues[2].replace(",", "").toIntOrNull() ?: 0
        }
        OVERFLOW_RE.find(clean)?.let {
            ActionBarListener.overflowMana = it.groupValues[1].replace(",", "").toIntOrNull() ?: 0
        } ?: run {
            ActionBarListener.overflowMana = 0
        }
        DEFENSE_RE.find(clean)?.let {
            ActionBarListener.currentDefense = it.groupValues[1].replace(",", "").toIntOrNull() ?: 0
        }
        VITALITY_RE.find(clean)?.let {
            vitality = it.groupValues[1].replace(",", "").toFloatOrNull() ?: 0f
        }
    }

    private fun HudElement.renderStatsHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val hp = if (example) 2450 else ActionBarListener.currentHealth
        val maxHp = if (example) 2450 else ActionBarListener.maxHealth
        val mana = if (example) 1820 else ActionBarListener.currentMana
        val maxMana = if (example) 2000 else ActionBarListener.maxMana
        val overflow = if (example) 600 else ActionBarListener.overflowMana
        val def = if (example) 1340 else ActionBarListener.currentDefense
        val vit = if (example) 142f else vitality
        val ehp = if (maxHp > 0) (hp * (1.0 + def / 100.0)).roundToInt() else 0
        val speedPct = ((mc.player?.abilities?.walkingSpeed ?: 0.1f) * 1000f).roundToInt()

        val lines = ArrayList<Pair<String, adm.ec.utils.Color>>()
        if (!hideActionHealth) {
            val icon = if (showIcons) "❤ " else ""
            lines += "$icon$hp/$maxHp" to healthColor
        }
        if (!hideActionDefense) {
            val icon = if (showIcons) "❈ " else ""
            lines += "$icon$def Def" to defenseColor
        }
        if (!hideActionMana) {
            val icon = if (showIcons) "✎ " else ""
            val ov = if (!separateOverflowMana && !hideActionOverflow && (!hideZeroOverflow || overflow > 0)) " +${overflow}ʬ" else ""
            lines += "$icon$mana/$maxMana$ov" to manaColor
        }
        if (separateOverflowMana && !hideActionOverflow && (!hideZeroOverflow || overflow > 0)) {
            val icon = if (showIcons) "ʬ " else ""
            lines += "$icon$overflow" to overflowColor
        }
        if (!hideActionVitality && (example || vit > 0f)) {
            val icon = if (showIcons) "♨ " else ""
            lines += "$icon${vit.roundToInt()} Vit" to vitalityColor
        }
        lines += "EHP: $ehp" to ehpColor
        lines += "✦ $speedPct" to speedColor

        var maxW = 0
        var cy = y
        for ((text, color) in lines) {
            val (w, h) = g.textDim(text, x, cy, color, true)
            if (w > maxW) maxW = w
            cy += h + 2
        }
        return maxW to (cy - y)
    }
}
