package com.engineerclient.misc

import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.HUDSetting
import adm.ec.settings.impl.HudElement
import adm.ec.settings.impl.NumberSetting
import adm.ec.features.impl.skyblock.PlayerDisplay
import adm.ec.utils.Color
import adm.ec.utils.Color.Companion.withAlpha
import adm.ec.utils.Colors
import adm.ec.skyblock.ActionBarListener
import adm.ec.skyblock.LocationUtils
import net.minecraft.client.gui.GuiGraphicsExtractor

// bar versions of ADM Health/Mana HUDs (colours from ADM Player Display), each own HUD; bar stays at 0 (empty).
// + option to hide ADM text HUDs and bars until stat runs low
object HealthMana {
    private val dropdown = DropdownSetting("Health & Mana Bars", desc = "Shows settings for the health and mana bars.")
    private val hideUnlessLowSetting = BooleanSetting("Hide Health/Mana Above %", false, desc = "Hides the health and mana HUDs and bars until the stat drops below the threshold.").withDependency { dropdown.value }
    private val thresholdSetting = NumberSetting("Threshold", 50, 1..100, 1, desc = "Shown once the stat drops below this percent of max.", unit = "%").withDependency { dropdown.value && hideUnlessLowSetting.value }
    private val hideUnlessLow get() = hideUnlessLowSetting.value
    private val threshold get() = thresholdSetting.value

    private fun hudSetting(
        name: String,
        desc: String,
        toggleable: Boolean,
        x: Int,
        y: Int,
        scale: Float,
        render: GuiGraphicsExtractor.(Boolean) -> Pair<Int, Int>,
    ): HUDSetting = HUDSetting(name, HudElement(x, y, scale, true) { g, ex -> g.render(ex) }, toggleable, desc)

    private val healthBar = hudSetting("Health Bar HUD", "Your health as a filled bar, in ADM's Player Display Health Color.", true, 434, 501, 1.6f) { example ->
        val (current, max) = when {
            example -> 3000 to 4000
            !adm.ec.features.player.PlayerDisplay.inSkyblockContext() || ActionBarListener.maxHealth == 0 -> return@hudSetting 0 to 0
            aboveThreshold(ActionBarListener.currentHealth, ActionBarListener.maxHealth) -> return@hudSetting 0 to 0
            else -> ActionBarListener.currentHealth to ActionBarListener.maxHealth
        }
        statBar(current, max, playerDisplayColor("Health Color", Colors.MINECRAFT_RED), healthBarWidth.value, healthBarHeight.value)
    }.withStateHash {
        if (!adm.ec.features.player.PlayerDisplay.inSkyblockContext() || ActionBarListener.maxHealth == 0 || aboveThreshold(ActionBarListener.currentHealth, ActionBarListener.maxHealth)) 0L
        else {
            var h = com.engineerclient.hud.EngineerHudCache.mix(ActionBarListener.currentHealth.toLong(), ActionBarListener.maxHealth)
            h = com.engineerclient.hud.EngineerHudCache.mix(h, playerDisplayColor("Health Color", Colors.MINECRAFT_RED).rgba)
            h = com.engineerclient.hud.EngineerHudCache.mix(h, healthBarWidth.value)
            com.engineerclient.hud.EngineerHudCache.mix(h, healthBarHeight.value)
        }
    }.withDependency { dropdown.value }
    private val healthBarWidth = NumberSetting("Health Bar Width", 60, 20..200, 5, desc = "Width of the health bar.").withDependency { dropdown.value }
    private val healthBarHeight = NumberSetting("Health Bar Height", 8, 2..30, 1, desc = "Height of the health bar.").withDependency { dropdown.value }

    private val manaBar = hudSetting("Mana Bar HUD", "Your mana as a filled bar, in ADM's Player Display Mana Color.", true, 434, 480, 1.6f) { example ->
        val (current, max) = when {
            example -> 2000 to 20000
            !adm.ec.features.player.PlayerDisplay.inSkyblockContext() || ActionBarListener.maxMana == 0 -> return@hudSetting 0 to 0
            aboveThreshold(ActionBarListener.currentMana, ActionBarListener.maxMana) -> return@hudSetting 0 to 0
            else -> ActionBarListener.currentMana to ActionBarListener.maxMana
        }
        statBar(current, max, playerDisplayColor("Mana Color", Colors.MINECRAFT_AQUA), manaBarWidth.value, manaBarHeight.value)
    }.withStateHash {
        if (!adm.ec.features.player.PlayerDisplay.inSkyblockContext() || ActionBarListener.maxMana == 0 || aboveThreshold(ActionBarListener.currentMana, ActionBarListener.maxMana)) 0L
        else {
            var h = com.engineerclient.hud.EngineerHudCache.mix(ActionBarListener.currentMana.toLong(), ActionBarListener.maxMana)
            h = com.engineerclient.hud.EngineerHudCache.mix(h, playerDisplayColor("Mana Color", Colors.MINECRAFT_AQUA).rgba)
            h = com.engineerclient.hud.EngineerHudCache.mix(h, manaBarWidth.value)
            com.engineerclient.hud.EngineerHudCache.mix(h, manaBarHeight.value)
        }
    }.withDependency { dropdown.value }
    private val manaBarWidth = NumberSetting("Mana Bar Width", 60, 20..200, 5, desc = "Width of the mana bar.").withDependency { dropdown.value }
    private val manaBarHeight = NumberSetting("Mana Bar Height", 8, 2..30, 1, desc = "Height of the mana bar.").withDependency { dropdown.value }

    private var installed = false

    fun install() {
        if (installed) return
        installed = true
        healthBar.value.enabled = false
        manaBar.value.enabled = false
        for (s in listOf(dropdown, hideUnlessLowSetting, thresholdSetting, healthBar, healthBarWidth, healthBarHeight, manaBar, manaBarWidth, manaBarHeight)) {
            PlayerDisplay.registerSetting(s)
        }
    }

    fun hidesHealth(): Boolean =
        PlayerDisplay.enabled && hideUnlessLow && aboveThreshold(ActionBarListener.currentHealth, ActionBarListener.maxHealth)

    fun hidesMana(): Boolean =
        PlayerDisplay.enabled && hideUnlessLow && aboveThreshold(ActionBarListener.currentMana, ActionBarListener.maxMana)

    // read by CoreHuds for every ADM HUD element; only Health/Mana HUD ever skipped
    fun hidesCoreHud(hud: HudElement): Boolean {
        if (!PlayerDisplay.enabled || !hideUnlessLow) return false
        return when {
            hud === (PlayerDisplay.settings.firstOrNull { it.name == "Health HUD" } as? HUDSetting)?.value -> hidesHealth()
            hud === (PlayerDisplay.settings.firstOrNull { it.name == "Mana HUD" } as? HUDSetting)?.value -> hidesMana()
            else -> false
        }
    }

    internal fun hideThresholdHash(): Int = if (hideUnlessLow) (threshold shl 1) or 1 else 0

    private fun aboveThreshold(current: Int, max: Int): Boolean =
        hideUnlessLow && max > 0 && current.toFloat() / max >= threshold / 100f

    private fun playerDisplayColor(name: String, fallback: Color): Color =
        (PlayerDisplay.settings.firstOrNull { it.name.equals(name, ignoreCase = true) } as? ColorSetting)?.value ?: fallback

    private fun GuiGraphicsExtractor.statBar(current: Int, max: Int, color: Color, width: Int, height: Int): Pair<Int, Int> {
        val pct = if (max <= 0) 0f else (current.toFloat() / max).coerceIn(0f, 1f)
        fill(0, 0, width, height, Colors.BLACK.withAlpha(0.6f).rgba)
        val filled = (width * pct).toInt().let { if (pct > 0f) it.coerceAtLeast(1) else it }
        fill(0, 0, filled, height, color.rgba)
        return width to height
    }
}
