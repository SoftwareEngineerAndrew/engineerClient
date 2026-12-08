package com.adm.features.impl.skyblock

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.events.MessageEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.*
import com.adm.utils.render.text
import com.adm.utils.skyblock.*
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.misc.HealthMana
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import kotlin.math.abs

enum class OverlayType { ARMOR, HEARTS, FOOD, XP, HOTBAR }

object PlayerDisplay : Module(name = "Player Display", description = "Allows to customize the player stat displays (health, defense and more).") {
    private val EXTRA_STATS = ActionBarListener.Stat.entries.filter { it >= ActionBarListener.Stat.SECRETS }
    private val hideElements by DropdownSetting("Hide Elements", desc = "Shows toggles for hiding vanilla HUD elements.")
    private val hideArmor by BooleanSetting("Hide Armor", false, desc = "Hides the armor bar.").withDependency { hideElements }; private val hideFood by BooleanSetting("Hide Food", false, desc = "Hides the food bar.").withDependency { hideElements }
    private val hideHearts by BooleanSetting("Hide Hearts", false, desc = "Hides the hearts.").withDependency { hideElements }; private val hideXP by BooleanSetting("Hide XP Level", false, desc = "Hides the XP level.").withDependency { hideElements }
    private val hideHotbar by BooleanSetting("Hide Hotbar", false, desc = "Hides the hotbar.").withDependency { hideElements }
    private val hideActionBar by DropdownSetting("Hide Action Bar Elements", desc = "Shows toggles for hiding action bar elements.")
    private val hideHealth by BooleanSetting("Hide Health", true, desc = "Hides the health bar.").withDependency { hideActionBar }; private val hideMana by BooleanSetting("Hide Mana", true, desc = "Hides the mana bar.").withDependency { hideActionBar }
    private val hideOverflow by BooleanSetting("Hide Overflow Mana", true, desc = "Hides the overflow mana bar.").withDependency { hideActionBar }; private val hideDefense by BooleanSetting("Hide Defense", true, desc = "Hides the defense bar.").withDependency { hideActionBar }
    private val hideVitality by BooleanSetting("Hide Vitality", true, desc = "Hides the vitality bar.").withDependency { hideActionBar }
    private val extraHides = EXTRA_STATS.map { registerSetting(BooleanSetting("Hide ${it.title}", false, desc = "Hides the ${it.title.lowercase()} from the action bar.").withDependency { hideActionBar }) }
    private val overflow by DropdownSetting("Overflow Mana", desc = "Shows settings for the overflow mana bar.")
    private val separateOverflow by BooleanSetting("Separate Overflow Mana", true, desc = "Separates the overflow mana from the mana bar.").withDependency { overflow }
    private val hideZeroSF by BooleanSetting("Hide 0 Overflow", true, desc = "Hides the overflow mana when it's 0.").withDependency { overflow && separateOverflow }
    private val showIcons by BooleanSetting("Show Icons", true, desc = "Shows icons indicating what the number means.")

    private val NONE = 0 to 0; private val mana = Readout(); private val overflowReadout = Readout()
    private fun statHash(v: Int, color: Color) = if (v == 0) 0L else EngineerHudCache.mix(v.toLong(), color.rgba xor (if (showIcons) 1 else 0))

    private fun amountHud(name: String, desc: String, icon: String, exVal: Int, color: () -> Color, get: () -> Int): HUDSetting {
        val r = Readout()
        return HUD(name, desc) { ex -> val v = if (ex) exVal else if (LocationUtils.isInSkyblock) get() else 0; if (v == 0) NONE else r.amount(this, v, icon, true, color()) }.withStateHash { statHash(if (LocationUtils.isInSkyblock) get() else 0, color()) }
    }
    private fun ratioHud(name: String, desc: String, icon: String, exA: Int, exB: Int, color: () -> Color, hashExtra: () -> Int, cur: () -> Int, max: () -> Int): HUDSetting {
        val r = Readout()
        return HUD(name, desc) { ex ->
            if (ex) r.ratio(this, exA, exB, icon, color()) else if (!LocationUtils.isInSkyblock || (cur() == 0 && icon == "❤") || max() == 0) NONE else r.ratio(this, cur(), max(), icon, color())
        }.withStateHash {
            val c = cur(); val m = max()
            if (!LocationUtils.isInSkyblock || (c == 0 && icon == "❤") || m == 0) 0L else EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(c.toLong(), m), color().rgba), hashExtra() xor (if (showIcons) 1 else 0))
        }
    }

    private val healthHud by ratioHud("Health HUD", "Displays the player's health.", "❤", 3000, 4000, { healthColor }, { HealthMana.hideThresholdHash() }, { ActionBarListener.currentHealth }, { ActionBarListener.maxHealth })
    private val healthColor by ColorSetting("Health Color", Colors.MINECRAFT_RED, true, "The color of the health text.")
    private val manaHud by HUD("Mana HUD", "Displays the player's mana.") { ex ->
        val b = ActionBarListener; if (ex) mana.mana(this, 2000, 20000, !separateOverflow) else if (!LocationUtils.isInSkyblock || b.maxMana == 0) NONE else mana.mana(this, b.currentMana, b.maxMana, !separateOverflow && overflowManaHud.enabled)
    }.withStateHash {
        if (!LocationUtils.isInSkyblock || ActionBarListener.maxMana == 0) 0L
        else EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(ActionBarListener.currentMana.toLong(), ActionBarListener.maxMana), ActionBarListener.overflowMana), manaColor.rgba), HealthMana.hideThresholdHash() xor ((if (separateOverflow) 1 else 0) or (if (overflowManaHud.enabled) 2 else 0) or (if (showIcons) 4 else 0)))
    }
    private val manaColor by ColorSetting("Mana Color", Colors.MINECRAFT_AQUA, true, "The color of the mana text.")
    private val overflowManaHud by HUD("Overflow Mana HUD", "Displays the player's overflow mana.") { ex ->
        if (ex) overflowReadout.amount(this, 333, "ʬ", hideZeroSF, overflowManaColor) else if (!LocationUtils.isInSkyblock || !separateOverflow) NONE else overflowReadout.amount(this, ActionBarListener.overflowMana, "ʬ", hideZeroSF, overflowManaColor)
    }.withStateHash { if (!LocationUtils.isInSkyblock || !separateOverflow || (hideZeroSF && ActionBarListener.overflowMana == 0)) 0L else statHash(ActionBarListener.overflowMana, overflowManaColor) }
    private val overflowManaColor by ColorSetting("Overflow Mana Color", Colors.MINECRAFT_DARK_AQUA, true, desc = "The color of the overflow mana text.")
    private val defenseHud by amountHud("Defense HUD", "Displays the player's defense.", "❈", 1000, { defenseColor }) { ActionBarListener.currentDefense }
    private val defenseColor by ColorSetting("Defense Color", Colors.MINECRAFT_GREEN, true, desc = "The color of the defense text.")
    private val vitalityHud by ratioHud("Vitality HUD", "Displays the player's vitality.", "♨", 100, 100, { vitalityColor }, { 0 }, { ActionBarListener.currentVitality }, { if (ActionBarListener.isVitalityShown) ActionBarListener.maxVitality else 0 })
    private val vitalityColor by ColorSetting("Vitality Color", Colors.MINECRAFT_DARK_RED, true, "The color of the vitality text.")
    private val ehpHud by amountHud("EHP HUD", "Displays the player's effective health (EHP).", "", 1000000, { ehpColor }) { ActionBarListener.effectiveHP }
    private val ehpColor by ColorSetting("EHP color", Colors.MINECRAFT_DARK_GREEN, true, "The color of the effective health text.")
    private val speedHud by amountHud("Speed HUD", "Displays the player's speed buff.", "✦", 100, { speedColor }) { ActionBarListener.currentSpeed }
    private val speedColor by ColorSetting("Speed color", Colors.WHITE, true, "The color of the speed text.")

    private val EXAMPLES = mapOf(
        ActionBarListener.Stat.SECRETS to "§72/5 Secrets", ActionBarListener.Stat.TRUE_DEFENSE to "§f69", ActionBarListener.Stat.ARMOR_STACKS to "§610⁑", ActionBarListener.Stat.TERMINATOR to "§a§lT3!",
        ActionBarListener.Stat.SKILL_XP to "§3+163.7 Combat (1,560,940/2,000,000)", ActionBarListener.Stat.MANA_USE to "§b-42 Mana (§6Rapid-fire§b)", ActionBarListener.Stat.ESSENCE to "§d+1 Undead Essence", ActionBarListener.Stat.ABILITY to "§lCASTING IN 3s",
        ActionBarListener.Stat.DRILL_FUEL to "§22,609/3k Drill Fuel", ActionBarListener.Stat.RIFT_TIME to "§a10m59sф Left", ActionBarListener.Stat.WATER to "§b2,400§7/3k Water", ActionBarListener.Stat.GECKO_COMBO to "§a[⬛⬛⬛⬛⬛ §e§lx7 §a⬛⬛⬛⬜⬜]",
        ActionBarListener.Stat.AURORA_RUNE to "§5§lVirtuoso", ActionBarListener.Stat.INVULNERABLE to "§9§lINVULNERABLE", ActionBarListener.Stat.COOKIE_BITS to "§b+250 Bits from Cookie Buff!", ActionBarListener.Stat.ZONE to "§7 §bVillage"
    )
    private val extraHuds = EXTRA_STATS.mapIndexed { i, stat ->
        var cached: String? = null; var size = 0 to 0
        registerSetting(HUD("${stat.title} HUD", "Displays the ${stat.title.lowercase()} from the action bar.", true, 10, 10 + i * 12) { ex ->
            val t = if (ex) EXAMPLES[stat] ?: stat.title else if (LocationUtils.isInSkyblock && ActionBarListener.shown(stat)) ActionBarListener.text(stat) else null
            if (t == null) NONE else { if (t !== cached) { cached = t; size = mc.font.width(t) to mc.font.lineHeight }; text(t, 0, 0, Colors.WHITE, true); size }
        }.withStateHash { if (!LocationUtils.isInSkyblock || !ActionBarListener.shown(stat)) 0L else EngineerHudCache.mix(1L, ActionBarListener.text(stat)?.hashCode() ?: 0) })
    }

    private class Readout {
        private var a = 0; private var b = 0; private var c = 0; private var flags = -1; private var text = ""; private var size = 0 to 0
        fun ratio(g: GuiGraphicsExtractor, cur: Int, max: Int, icon: String, color: Color): Pair<Int, Int> {
            val f = if (showIcons) 1 else 0; if (flags != f || a != cur || b != max) remember(cur, max, 0, f, StringBuilder().appendRatio(cur, max, icon).toString())
            return size.also { g.text(text, 0, 0, color, true) }
        }
        fun amount(g: GuiGraphicsExtractor, v: Int, icon: String, hideZero: Boolean, color: Color): Pair<Int, Int> {
            val f = (if (showIcons) 1 else 0) or (if (hideZero) 2 else 0); if (flags != f || a != v) remember(v, 0, 0, f, StringBuilder().appendAmount(v, icon, hideZero).toString())
            return size.also { g.text(text, 0, 0, color, true) }
        }
        fun mana(g: GuiGraphicsExtractor, cur: Int, max: Int, withOv: Boolean): Pair<Int, Int> {
            val ov = ActionBarListener.overflowMana; val f = (if (showIcons) 1 else 0) or (if (hideZeroSF) 2 else 0) or (if (withOv) 4 else 0)
            if (flags != f || a != cur || b != max || c != ov) { val sb = StringBuilder().appendRatio(cur, max, "✎"); if (withOv) sb.append(' ').appendAmount(ov, "ʬ", hideZeroSF); remember(cur, max, ov, f, sb.toString()) }
            return size.also { g.text(text, 0, 0, manaColor, true) }
        }
        private fun remember(a: Int, b: Int, c: Int, flags: Int, text: String) {
            this.a = a; this.b = b; this.c = c; this.flags = flags; if (text != this.text || size.second == 0) { this.text = text; size = mc.font.width(text) to mc.font.lineHeight }
        }
    }

    private fun StringBuilder.appendRatio(cur: Int, max: Int, icon: String) = appendGrouped(cur).append('/').appendGrouped(max).apply { if (showIcons) append(icon) }
    private fun StringBuilder.appendAmount(v: Int, icon: String, hideZero: Boolean) = apply { if (!hideZero || v != 0) { appendGrouped(v); if (showIcons) append(icon) } }
    private fun StringBuilder.appendGrouped(n: Int): StringBuilder {
        if (n < 0) append('-'); val d = abs(n.toLong()).toString(); val lead = d.length % 3
        for (i in d.indices) { if (i > 0 && (i - lead) % 3 == 0) append(','); append(d[i]) }; return this
    }

    private val HIDDEN_PARTS = arrayOf(Regex("[\\d|,]+/[\\d|,]+\\uE010"), Regex("[\\d|,]+/[\\d|,]+\\uE003( Mana)?"), Regex("§?[\\d|,]+\\uE017"), Regex("[\\d|,]+(§.)?\\uE008( Defense)?"), Regex("[\\d.,]+/[\\d.,]+(§.)?\\uE028"))
    private val MARKERS = charArrayOf('', '', '', '', '')
    private var lastIn: String? = null; private var lastMask = -1; private var lastOut: Component? = null

    init {
        on<MessageEvent.ModifyOverlay> {
            val orig = component.string; var extra = 0; for (i in EXTRA_STATS.indices) if (extraHides[i].value) extra = extra or (1 shl EXTRA_STATS[i].ordinal)
            var mask = extra; val hides = booleanArrayOf(hideHealth, hideMana, hideOverflow, hideDefense, hideVitality)
            for (i in MARKERS.indices) if (hides[i]) mask = mask or (1 shl (31 - i))
            if (orig != lastIn || mask != lastMask) {
                var text = ActionBarListener.without(orig, extra)
                for (i in MARKERS.indices) if (hides[i] && text.indexOf(MARKERS[i]) >= 0) text = HIDDEN_PARTS[i].replace(text, "")
                lastIn = orig; lastMask = mask; lastOut = if (text != orig) Component.literal(text.trim()) else null
            }
            lastOut?.let { component = it }
        }
    }

    @JvmStatic fun shouldCancelOverlay(type: OverlayType) = enabled && LocationUtils.isInSkyblock && when (type) {
        OverlayType.ARMOR -> hideArmor; OverlayType.HEARTS -> hideHearts; OverlayType.FOOD -> hideFood; OverlayType.XP -> hideXP; OverlayType.HOTBAR -> hideHotbar
    }
    @JvmStatic fun vanillaHideMask() = if (!enabled || !LocationUtils.isInSkyblock) 0 else
        (if (hideArmor) 1 else 0) or (if (hideHearts) 2 else 0) or (if (hideFood) 4 else 0) or (if (hideXP) 8 else 0) or (if (hideHotbar) 16 else 0)
}
