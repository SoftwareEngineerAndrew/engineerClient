package adm.ec.features.player

import adm.ec.events.LevelEvent
import adm.ec.events.MessageEvent
import adm.ec.events.TickEvent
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
import adm.ec.skyblock.LocationUtils
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.noControlCodes
import adm.ec.utils.render.textDim
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.HealthMana
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.Style
import java.util.Optional
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Customizes vanilla HUD element visibility, parses Skyblock action-bar stats (both Hypixel 26.3 PUA glyphs
 * and classic Unicode icons), and renders individual or combined Skyblock stat HUDs.
 */
object PlayerDisplay : Module(
    name = "PlayerDisplay",
    category = Category.SKYBLOCK,
    description = "Hides selected vanilla HUD/action-bar bars and renders colored Skyblock player stats.",
) {
    private val EXTRA_STATS = ActionBarListener.Stat.entries.filter { it >= ActionBarListener.Stat.SECRETS }

    val hideElements by DropdownSetting("Hide Elements", false, desc = "Toggle which vanilla HUD elements are hidden.")
    val hideArmor by BooleanSetting("Hide Armor", false, desc = "Hide the vanilla armor bar.").withDependency { hideElements }
    val hideFood by BooleanSetting("Hide Food", false, desc = "Hide the vanilla hunger bar.").withDependency { hideElements }
    val hideHearts by BooleanSetting("Hide Hearts", false, desc = "Hide the vanilla health hearts.").withDependency { hideElements }
    val hideXpLevel by BooleanSetting("Hide XP Level", false, desc = "Hide the vanilla experience level and bar.").withDependency { hideElements }
    val hideHotbar by BooleanSetting("Hide Hotbar", false, desc = "Hide the vanilla hotbar.").withDependency { hideElements }

    val hideActionBarElements by DropdownSetting("Hide Action Bar Elements", false, desc = "Strip selected segments from the Skyblock action bar.")
    val hideActionHealth by BooleanSetting("Hide Health", false, desc = "Hide health segment from action bar.").withDependency { hideActionBarElements }
    val hideActionMana by BooleanSetting("Hide Mana", false, desc = "Hide mana segment from action bar.").withDependency { hideActionBarElements }
    val hideActionOverflow by BooleanSetting("Hide Overflow Mana", false, desc = "Hide overflow mana segment from action bar.").withDependency { hideActionBarElements }
    val hideActionDefense by BooleanSetting("Hide Defense", false, desc = "Hide defense segment from action bar.").withDependency { hideActionBarElements }
    val hideActionVitality by BooleanSetting("Hide Vitality", false, desc = "Hide vitality segment from action bar.").withDependency { hideActionBarElements }
    private val extraHides: List<BooleanSetting> = EXTRA_STATS.map { stat ->
        registerSetting(
            BooleanSetting("Hide ${stat.title}", false, desc = "Hide the ${stat.title.lowercase()} segment from the action bar.")
                .withDependency { hideActionBarElements }
        )
    }

    val overflowManaGroup by DropdownSetting("Overflow Mana", false, desc = "Options for formatting overflow mana display.")
    val separateOverflowMana by BooleanSetting("Separate Overflow Mana", true, desc = "Render overflow mana separately from regular mana.").withDependency { overflowManaGroup }
    val hideZeroOverflow by BooleanSetting("Hide 0 Overflow", true, desc = "Hide overflow mana when its value is zero.").withDependency { overflowManaGroup }

    val showIcons by BooleanSetting("Show Icons", true, desc = "Display Unicode stat icons beside stat values.")

    val healthHud by HUDSetting(
        "Health HUD",
        HudElement(x = 10, y = 10, scale = 1f, enabled = false, render = { g, ex -> renderHealthHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's health.",
    ).withStateHash {
        if (!inSkyblockContext() || ActionBarListener.maxHealth == 0 || HealthMana.hidesHealth()) 0L
        else {
            var h = EngineerHudCache.mix(ActionBarListener.currentHealth.toLong(), ActionBarListener.maxHealth)
            h = EngineerHudCache.mix(h, healthColor.rgba)
            h = EngineerHudCache.mix(h, HealthMana.hideThresholdHash())
            EngineerHudCache.mix(h, if (showIcons) 1 else 0)
        }
    }
    val healthColor by ColorSetting("Health Color", Colors.MINECRAFT_RED, allowAlpha = true, desc = "Color for Health display.")

    val manaHud by HUDSetting(
        "Mana HUD",
        HudElement(x = 10, y = 22, scale = 1f, enabled = false, render = { g, ex -> renderManaHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's mana.",
    ).withStateHash {
        if (!inSkyblockContext() || ActionBarListener.maxMana == 0 || HealthMana.hidesMana()) 0L
        else {
            var h = EngineerHudCache.mix(ActionBarListener.currentMana.toLong(), ActionBarListener.maxMana)
            h = EngineerHudCache.mix(h, ActionBarListener.overflowMana)
            h = EngineerHudCache.mix(h, manaColor.rgba)
            h = EngineerHudCache.mix(h, HealthMana.hideThresholdHash())
            val flags = (if (separateOverflowMana) 1 else 0) or
                (if (overflowManaHud.enabled) 2 else 0) or
                (if (showIcons) 4 else 0) or
                (if (hideZeroOverflow) 8 else 0)
            EngineerHudCache.mix(h, flags)
        }
    }
    val manaColor by ColorSetting("Mana Color", Colors.MINECRAFT_AQUA, allowAlpha = true, desc = "Color for Mana display.")

    val overflowManaHud by HUDSetting(
        "Overflow Mana HUD",
        HudElement(x = 10, y = 34, scale = 1f, enabled = false, render = { g, ex -> renderOverflowHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's overflow mana.",
    ).withStateHash {
        if (!inSkyblockContext() || !separateOverflowMana || (hideZeroOverflow && ActionBarListener.overflowMana == 0)) 0L
        else EngineerHudCache.mix(ActionBarListener.overflowMana.toLong(), overflowColor.rgba xor (if (showIcons) 1 else 0))
    }.withActiveWhen { separateOverflowMana }
    val overflowColor by ColorSetting("Overflow Mana Color", Colors.MINECRAFT_DARK_AQUA, allowAlpha = true, desc = "Color for Overflow Mana display.")

    val defenseHud by HUDSetting(
        "Defense HUD",
        HudElement(x = 10, y = 46, scale = 1f, enabled = false, render = { g, ex -> renderDefenseHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's defense.",
    ).withStateHash {
        val v = if (inSkyblockContext()) ActionBarListener.currentDefense else 0
        if (v == 0) 0L else EngineerHudCache.mix(v.toLong(), defenseColor.rgba xor (if (showIcons) 1 else 0))
    }
    val defenseColor by ColorSetting("Defense Color", Colors.MINECRAFT_GREEN, allowAlpha = true, desc = "Color for Defense display.")

    val vitalityHud by HUDSetting(
        "Vitality HUD",
        HudElement(x = 10, y = 58, scale = 1f, enabled = false, render = { g, ex -> renderVitalityHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's vitality.",
    ).withStateHash {
        if (!inSkyblockContext() || !ActionBarListener.isVitalityShown || ActionBarListener.maxVitality == 0) 0L
        else {
            val h = EngineerHudCache.mix(ActionBarListener.currentVitality.toLong(), ActionBarListener.maxVitality)
            EngineerHudCache.mix(h, vitalityColor.rgba xor (if (showIcons) 1 else 0))
        }
    }
    val vitalityColor by ColorSetting("Vitality Color", Colors.MINECRAFT_DARK_RED, allowAlpha = true, desc = "Color for Vitality display.")

    val ehpHud by HUDSetting(
        "EHP HUD",
        HudElement(x = 10, y = 70, scale = 1f, enabled = false, render = { g, ex -> renderEhpHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's effective health (EHP).",
    ).withStateHash {
        val v = if (inSkyblockContext()) ActionBarListener.effectiveHP else 0
        if (v == 0) 0L else EngineerHudCache.mix(v.toLong(), ehpColor.rgba xor (if (showIcons) 1 else 0))
    }
    val ehpColor by ColorSetting("EHP Color", Colors.MINECRAFT_DARK_GREEN, allowAlpha = true, desc = "Color for Effective HP display.")

    val speedHud by HUDSetting(
        "Speed HUD",
        HudElement(x = 10, y = 82, scale = 1f, enabled = false, render = { g, ex -> renderSpeedHud(g, ex) }),
        toggleable = true,
        desc = "Displays the player's speed.",
    ).withStateHash {
        ActionBarListener.updateSpeedFromPlayer(mc)
        val v = if (inSkyblockContext()) ActionBarListener.currentSpeed else 0
        if (v == 0) 0L else EngineerHudCache.mix(v.toLong(), speedColor.rgba xor (if (showIcons) 1 else 0))
    }
    val speedColor by ColorSetting("Speed Color", Colors.WHITE, allowAlpha = true, desc = "Color for Speed display.")

    val statsHud by HUDSetting(
        "Stats HUD",
        HudElement(x = 10, y = 180, scale = 1f, enabled = false, render = { g, ex -> renderStatsHud(g, ex) }),
        toggleable = true,
        desc = "Configurable compact HUD displaying parsed Skyblock stats.",
    ).withStateHash {
        ActionBarListener.updateSpeedFromPlayer(mc)
        if (!inSkyblockContext()) return@withStateHash 0L
        val maxHp = ActionBarListener.maxHealth
        val maxMana = ActionBarListener.maxMana
        val def = ActionBarListener.currentDefense
        val spd = ActionBarListener.currentSpeed
        if (maxHp == 0 && maxMana == 0 && def == 0 && spd == 0) return@withStateHash 0L
        var h = EngineerHudCache.mix(ActionBarListener.currentHealth.toLong(), maxHp)
        h = EngineerHudCache.mix(h, ActionBarListener.currentMana)
        h = EngineerHudCache.mix(h, maxMana)
        h = EngineerHudCache.mix(h, ActionBarListener.overflowMana)
        h = EngineerHudCache.mix(h, def)
        h = EngineerHudCache.mix(h, ActionBarListener.currentVitality)
        h = EngineerHudCache.mix(h, ActionBarListener.maxVitality)
        h = EngineerHudCache.mix(h, spd)
        val flags = (if (showIcons) 1 else 0) or
            (if (separateOverflowMana) 2 else 0) or
            (if (hideZeroOverflow) 4 else 0) or
            (if (ActionBarListener.isVitalityShown) 8 else 0)
        h = EngineerHudCache.mix(h, flags)
        h = EngineerHudCache.mix(h, healthColor.rgba)
        h = EngineerHudCache.mix(h, manaColor.rgba)
        h = EngineerHudCache.mix(h, overflowColor.rgba)
        h = EngineerHudCache.mix(h, defenseColor.rgba)
        h = EngineerHudCache.mix(h, vitalityColor.rgba)
        h = EngineerHudCache.mix(h, ehpColor.rgba)
        EngineerHudCache.mix(h, speedColor.rgba)
    }

    val extraHudsDropdown by DropdownSetting("Extra Action Bar HUDs", false, desc = "Individual HUDs for extra Skyblock action bar segments.")
    private val extraHuds: List<HUDSetting> = EXTRA_STATS.mapIndexed { i, stat ->
        registerSetting(
            HUDSetting(
                "${stat.title} HUD",
                HudElement(x = 10, y = 94 + i * 12, scale = 1f, enabled = false) { g, example ->
                    val text = if (example) extraExample(stat)
                    else if (inSkyblockContext() && ActionBarListener.shown(stat)) ActionBarListener.text(stat)
                    else null
                    if (text == null) 0 to 0 else g.textDim(text, 0, 0, Colors.WHITE, true)
                },
                toggleable = true,
                desc = "Displays the ${stat.title.lowercase()} segment from the action bar.",
            ).withStateHash {
                if (!inSkyblockContext() || !ActionBarListener.shown(stat)) 0L
                else (ActionBarListener.text(stat)?.hashCode() ?: 0).toLong()
            }.withDependency { extraHudsDropdown }
        )
    }

    private fun extraExample(stat: ActionBarListener.Stat): String = when (stat) {
        ActionBarListener.Stat.SECRETS -> "§72/5 Secrets"
        ActionBarListener.Stat.TRUE_DEFENSE -> "§f69❂"
        ActionBarListener.Stat.ARMOR_STACKS -> "§610⁑"
        ActionBarListener.Stat.TERMINATOR -> "§a§lT3!"
        ActionBarListener.Stat.SKILL_XP -> "§3+163.7 Combat (1,560,940/2,000,000)"
        ActionBarListener.Stat.MANA_USE -> "§b-42 Mana (§6Rapid-fire§b)"
        ActionBarListener.Stat.ESSENCE -> "§d+1 Undead Essence"
        ActionBarListener.Stat.ABILITY -> "§lCASTING IN 3s"
        ActionBarListener.Stat.DRILL_FUEL -> "§22,609/3k Drill Fuel"
        ActionBarListener.Stat.RIFT_TIME -> "§a10m59sф Left"
        ActionBarListener.Stat.WATER -> "§b2,400§7/3k Water"
        ActionBarListener.Stat.GECKO_COMBO -> "§a[⬛⬛⬛⬛⬛ §e§lx7 §a⬛⬛⬛⬜⬜]"
        ActionBarListener.Stat.AURORA_RUNE -> "§5§lVirtuoso"
        ActionBarListener.Stat.INVULNERABLE -> "§9§lINVULNERABLE"
        ActionBarListener.Stat.COOKIE_BITS -> "§b+250 Bits from Cookie Buff!"
        ActionBarListener.Stat.ZONE -> "§7⏣ §bVillage"
        else -> stat.title
    }

    private val HEALTH_RE = Regex("([\\d,]+)/([\\d,]+)\\s*[\\uE010❤](?:\\s*\\+[\\d,]+)?")
    private val MANA_RE = Regex("([\\d,]+)/([\\d,]+)\\s*[\\uE003✎](?:\\s*Mana)?")
    private val OVERFLOW_RE = Regex("([\\d,]+)\\s*[\\uE017ʬ]")
    private val DEFENSE_RE = Regex("([\\d,]+)\\s*[\\uE008❈](?:\\s*Defense)?")
    private val VITALITY_RE = Regex("([\\d,.]+(?:/[\\d,.]+)?)\\s*[\\uE028♨](?:\\s*Vitality)?")

    private const val HEALTH_ICON = "❤"
    private const val MANA_ICON = "✎"
    private const val OVERFLOW_ICON = "ʬ"
    private const val DEFENSE_ICON = "❈"
    private const val VITALITY_ICON = "♨"
    private const val SPEED_ICON = "✦"

    // Bit positions MUST match io.github.aeterna.gui.HudKeys.
    const val MASK_ARMOR = 1 shl 0
    const val MASK_HEARTS = 1 shl 1
    const val MASK_FOOD = 1 shl 2
    const val MASK_XP = 1 shl 3
    const val MASK_HOTBAR = 1 shl 4

    val vitality: Float get() = ActionBarListener.currentVitality.toFloat()

    init {
        on<TickEvent.End> {
            ActionBarListener.updateSpeedFromPlayer(mc)
        }
        on<LevelEvent.Load> {
            ActionBarListener.onWorldLoad()
        }
        on<MessageEvent> {
            if (!overlay) return@on
            ActionBarListener.parseComponent(message)
        }
    }

    fun inSkyblockContext(): Boolean =
        LocationUtils.isInSkyblock || ActionBarListener.hasRecentSkyblockBar()

    /** Returns a bitmask of vanilla HUD layers that should be suppressed. */
    @JvmStatic
    fun vanillaHideMask(): Int {
        if (!enabled) return 0
        var mask = 0
        if (hideArmor) mask = mask or MASK_ARMOR
        if (hideHearts) mask = mask or MASK_HEARTS
        if (hideFood) mask = mask or MASK_FOOD
        if (hideXpLevel) mask = mask or MASK_XP
        if (hideHotbar) mask = mask or MASK_HOTBAR
        return mask
    }

    private fun extraHideMask(): Int {
        var mask = 0
        for (i in EXTRA_STATS.indices) {
            if (extraHides[i].value) mask = mask or (1 shl EXTRA_STATS[i].ordinal)
        }
        return mask
    }

    private fun anyActionBarHidden(): Boolean =
        hideActionHealth || hideActionMana || hideActionOverflow || hideActionDefense || hideActionVitality || extraHideMask() != 0

    private fun hiddenRanges(plain: String): List<IntRange> {
        val ranges = ArrayList<IntRange>()
        if (hideActionHealth) HEALTH_RE.findAll(plain).forEach { ranges += it.range }
        if (hideActionMana) MANA_RE.findAll(plain).forEach { ranges += it.range }
        if (hideActionOverflow) OVERFLOW_RE.findAll(plain).forEach { ranges += it.range }
        if (hideActionDefense) DEFENSE_RE.findAll(plain).forEach { ranges += it.range }
        if (hideActionVitality) VITALITY_RE.findAll(plain).forEach { ranges += it.range }
        val extraMask = extraHideMask()
        if (extraMask != 0) ranges.addAll(ActionBarListener.extraStatRanges(plain, extraMask))
        if (ranges.isEmpty()) return emptyList()
        ranges.sortBy { it.first }
        val merged = ArrayList<IntRange>(ranges.size)
        for (r in ranges) {
            if (merged.isEmpty() || r.first > merged.last().last + 1) {
                merged += r
            } else {
                val prev = merged.removeAt(merged.lastIndex)
                merged += prev.first..maxOf(prev.last, r.last)
            }
        }
        return merged
    }

    private fun buildKeepMask(plain: String): BooleanArray? {
        val ranges = hiddenRanges(plain)
        if (ranges.isEmpty()) return null
        val keep = BooleanArray(plain.length) { true }
        for (r in ranges) {
            var start = r.first
            var end = r.last + 1
            while (start > 0 && plain[start - 1] == ' ') start--
            while (end < plain.length && plain[end] == ' ') end++
            for (i in start until end) keep[i] = false
            if (start > 0 && end < plain.length && plain[end] != ' ') {
                val gap = minOf(3, end - r.last - 1).coerceAtLeast(0)
                for (i in 0 until gap) keep[end - 1 - i] = true
            }
        }
        return keep
    }

    internal fun filterActionBarPlain(text: String): String {
        val clean = text.noControlCodes
        ActionBarListener.parsePlain(clean, text)
        if (!enabled || !anyActionBarHidden()) return text
        val keep = buildKeepMask(text) ?: return text
        val sb = StringBuilder(text.length)
        for (i in text.indices) {
            if (keep[i]) sb.append(text[i])
        }
        return sb.toString().trim()
    }

    fun filterOverlayMessage(message: Component?): Component? {
        if (message == null) return null
        // Always parse action bar stats so all features have live values even if PlayerDisplay is toggled off.
        ActionBarListener.parseComponent(message)
        if (!enabled || !anyActionBarHidden()) return message

        val runs = ArrayList<Pair<Style, String>>()
        val plainBuilder = StringBuilder()
        message.visit({ style, part ->
            if (part.isNotEmpty()) {
                runs += style to part
                plainBuilder.append(part)
            }
            Optional.empty<Unit>()
        }, Style.EMPTY)
        val plain = plainBuilder.toString()
        val keep = buildKeepMask(plain) ?: return message

        var firstKept = 0
        while (firstKept < keep.size && (!keep[firstKept] || plain[firstKept] == ' ')) firstKept++
        var lastKept = keep.lastIndex
        while (lastKept >= firstKept && (!keep[lastKept] || plain[lastKept] == ' ')) lastKept--
        if (firstKept > lastKept) return null

        val out = Component.empty()
        var pos = 0
        for ((style, part) in runs) {
            val seg = StringBuilder()
            for (ch in part) {
                if (pos in firstKept..lastKept && keep[pos]) seg.append(ch)
                pos++
            }
            if (seg.isNotEmpty()) {
                out.append(Component.literal(seg.toString()).withStyle(style))
            }
        }
        return if (out.string.isBlank()) null else out
    }

    internal fun formatGrouped(n: Int): String {
        val sb = StringBuilder(16)
        if (n < 0) sb.append('-')
        val digits = abs(n.toLong()).toString()
        val lead = digits.length % 3
        for (i in digits.indices) {
            if (i > 0 && (i - lead) % 3 == 0) sb.append(',')
            sb.append(digits[i])
        }
        return sb.toString()
    }

    private fun ratioText(current: Int, max: Int, icon: String): String =
        if (showIcons) "${formatGrouped(current)}/${formatGrouped(max)}$icon"
        else "${formatGrouped(current)}/${formatGrouped(max)}"

    private fun amountText(value: Int, icon: String): String =
        if (showIcons) "${formatGrouped(value)}$icon" else formatGrouped(value)

    private fun overflowSuffix(overflow: Int): String {
        if (hideZeroOverflow && overflow == 0) return ""
        return " +${amountText(overflow, OVERFLOW_ICON)}"
    }

    internal fun buildStatsLines(example: Boolean): List<Pair<String, Color>> {
        val hp = if (example) 2450 else ActionBarListener.currentHealth
        val maxHp = if (example) 2450 else ActionBarListener.maxHealth
        val mana = if (example) 1820 else ActionBarListener.currentMana
        val maxMana = if (example) 2000 else ActionBarListener.maxMana
        val overflow = if (example) 600 else ActionBarListener.overflowMana
        val def = if (example) 1340 else ActionBarListener.currentDefense
        val vit = if (example) 142 else ActionBarListener.currentVitality
        val maxVit = if (example) 142 else ActionBarListener.maxVitality
        val vitShown = example || ActionBarListener.isVitalityShown
        val ehp = if (maxHp > 0) (hp * (1.0 + def / 100.0)).roundToInt() else 0
        val speedPct = if (example) 400 else {
            runCatching { ActionBarListener.updateSpeedFromPlayer(mc) }
            ActionBarListener.currentSpeed
        }

        val lines = ArrayList<Pair<String, Color>>(7)
        val hpPrefix = if (showIcons) "$HEALTH_ICON " else ""
        lines += "$hpPrefix${formatGrouped(hp)}/${formatGrouped(maxHp)}" to healthColor

        val defPrefix = if (showIcons) "$DEFENSE_ICON " else ""
        lines += "$defPrefix${formatGrouped(def)} Def" to defenseColor

        val manaPrefix = if (showIcons) "$MANA_ICON " else ""
        val inlineOv = if (!separateOverflowMana) overflowSuffix(overflow) else ""
        lines += "$manaPrefix${formatGrouped(mana)}/${formatGrouped(maxMana)}$inlineOv" to manaColor

        if (separateOverflowMana && (!hideZeroOverflow || overflow > 0)) {
            val ovPrefix = if (showIcons) "$OVERFLOW_ICON " else ""
            lines += "$ovPrefix${formatGrouped(overflow)}" to overflowColor
        }
        if (vitShown && (example || maxVit > 0 || vit > 0)) {
            val vitPrefix = if (showIcons) "$VITALITY_ICON " else ""
            val vitVal = if (maxVit > 0 && maxVit != vit) "${formatGrouped(vit)}/${formatGrouped(maxVit)}" else formatGrouped(vit)
            lines += "$vitPrefix$vitVal Vit" to vitalityColor
        }
        lines += "EHP: ${formatGrouped(ehp)}" to ehpColor
        val spdPrefix = if (showIcons) "$SPEED_ICON " else ""
        lines += "$spdPrefix${formatGrouped(speedPct)}" to speedColor
        return lines
    }

    private fun renderHealthHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val (cur, max) = when {
            example -> 3000 to 4000
            !inSkyblockContext() || ActionBarListener.maxHealth == 0 || HealthMana.hidesHealth() -> return 0 to 0
            else -> ActionBarListener.currentHealth to ActionBarListener.maxHealth
        }
        return g.textDim(ratioText(cur, max, HEALTH_ICON), 0, 0, healthColor, true)
    }

    private fun renderManaHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val (cur, max, ov) = when {
            example -> Triple(2000, 20000, if (!separateOverflowMana) 333 else 0)
            !inSkyblockContext() || ActionBarListener.maxMana == 0 || HealthMana.hidesMana() -> return 0 to 0
            else -> Triple(ActionBarListener.currentMana, ActionBarListener.maxMana, ActionBarListener.overflowMana)
        }
        val base = ratioText(cur, max, MANA_ICON)
        val includeOv = example && !separateOverflowMana || (!example && !separateOverflowMana && overflowManaHud.enabled)
        val text = if (includeOv && (!hideZeroOverflow || ov > 0)) "$base ${amountText(ov, OVERFLOW_ICON)}" else base
        return g.textDim(text, 0, 0, manaColor, true)
    }

    private fun renderOverflowHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val ov = when {
            example -> 333
            !inSkyblockContext() || !separateOverflowMana -> return 0 to 0
            hideZeroOverflow && ActionBarListener.overflowMana == 0 -> return 0 to 0
            else -> ActionBarListener.overflowMana
        }
        return g.textDim(amountText(ov, OVERFLOW_ICON), 0, 0, overflowColor, true)
    }

    private fun renderDefenseHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val v = if (example) 1000 else if (inSkyblockContext()) ActionBarListener.currentDefense else 0
        if (v == 0) return 0 to 0
        return g.textDim(amountText(v, DEFENSE_ICON), 0, 0, defenseColor, true)
    }

    private fun renderVitalityHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val (cur, max) = when {
            example -> 100 to 100
            !inSkyblockContext() || !ActionBarListener.isVitalityShown || ActionBarListener.maxVitality == 0 -> return 0 to 0
            else -> ActionBarListener.currentVitality to ActionBarListener.maxVitality
        }
        val text = if (max != cur) ratioText(cur, max, VITALITY_ICON) else amountText(cur, VITALITY_ICON)
        return g.textDim(text, 0, 0, vitalityColor, true)
    }

    private fun renderEhpHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val v = if (example) 1_000_000 else if (inSkyblockContext()) ActionBarListener.effectiveHP else 0
        if (v == 0) return 0 to 0
        return g.textDim(formatGrouped(v), 0, 0, ehpColor, true)
    }

    private fun renderSpeedHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val v = if (example) 400 else {
            runCatching { ActionBarListener.updateSpeedFromPlayer(mc) }
            if (inSkyblockContext()) ActionBarListener.currentSpeed else 0
        }
        if (v == 0) return 0 to 0
        return g.textDim(amountText(v, SPEED_ICON), 0, 0, speedColor, true)
    }

    private fun renderStatsHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example) {
            if (!inSkyblockContext()) return 0 to 0
            runCatching { ActionBarListener.updateSpeedFromPlayer(mc) }
            if (ActionBarListener.maxHealth == 0 && ActionBarListener.maxMana == 0 &&
                ActionBarListener.currentDefense == 0 && ActionBarListener.currentSpeed == 0
            ) {
                return 0 to 0
            }
        }
        val lines = buildStatsLines(example)
        var maxW = 0
        var cy = 0
        for ((text, color) in lines) {
            val (w, h) = g.textDim(text, 0, cy, color, true)
            if (w > maxW) maxW = w
            cy += h + 2
        }
        return maxW to cy
    }
}
