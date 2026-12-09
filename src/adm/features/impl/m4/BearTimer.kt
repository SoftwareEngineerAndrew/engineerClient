package com.adm.features.impl.m4

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.ServerUtils
import com.adm.utils.render.textDim
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.thorn.Thorn

object BearTimer : Module(
    name = "Bear Timer",
    category = Category.M4,
    description = "Lamps lit, the bear's spawn and the spirits alive."
) {
    private val hud by HUD("Bear Timer", "Lamps lit, the bear's spawn and the spirits alive.", false) { example ->
        if (example) return@HUD textDim("§6Bear 1: §d22/30 §7· §b41", 0, 0, Colors.WHITE)
        if (!M4.active) return@HUD 0 to 0
        textDim(label(), 0, 0, Colors.WHITE)
    }.withStateHash { if (!M4.active) 0L else EngineerHudCache.mix(EngineerHudCache.mix(1L, Thorn.version), Thorn.spawnLeft(ServerUtils.serverTicks)) }
    private val showBanked by BooleanSetting("Show Alive", true, desc = "Adds the spirits alive: 30+ when the bear dies starts the next one fast.")

    private var labelKey = Long.MIN_VALUE
    private var labelText = ""

    private fun label(): String {
        val left = Thorn.spawnLeft(ServerUtils.serverTicks)
        val key = EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, Thorn.version), left), if (showBanked) 1 else 0)
        if (key != labelKey) {
            labelKey = key
            val alive = if (!showBanked) "" else " §7· " + (if (Thorn.banked >= Thorn.lamps) "§a" else "§b") + Thorn.banked
            labelText = "§6Bear ${Thorn.kills + 1}: " + when {
                Thorn.spawning -> "§e${M4.seconds(left)}"
                Thorn.alive -> "§aAlive!$alive"
                else -> "§d${Thorn.lit}/${Thorn.lamps}$alive"
            }
        }
        return labelText
    }
}
