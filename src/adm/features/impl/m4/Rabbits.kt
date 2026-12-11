package com.adm.features.impl.m4

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.ServerUtils
import com.adm.utils.render.drawText
import com.adm.utils.render.textDim
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.thorn.Thorn
import kotlin.math.max

object Rabbits : Module(
    name = "Rabbits",
    category = Category.M4,
    description = "M4: time until rabbits spawn, and how many sit in each hutch."
) {
    private val rabbitHud by HUD("Rabbit Countdown", "M4: time until rabbits spawn, once the first bear starts spawning, with the air and ground spirits alive.", true, 10, 40) { example ->
        if (!example && !counting()) return@HUD 0 to 0
        var width = textDim(if (example) "§bRabbits in 31.50s" else "§bRabbits in ${M4.seconds(Thorn.rabbitsLeft(ServerUtils.serverTicks))}", 0, 0, Colors.WHITE).first
        var y = 9
        val air = if (example) 3 else Thorn.counts[Thorn.CHICKEN] + Thorn.counts[Thorn.BAT]
        val ground = if (example) 7 else Thorn.banked - air
        if (air > 0) { width = max(width, textDim("§fAir: §e$air", 0, y, Colors.WHITE).first); y += 9 }
        if (ground > 0) { width = max(width, textDim("§fGround: §e$ground", 0, y, Colors.WHITE).first); y += 9 }
        width to y - 1
    }.withStateHash { EngineerHudCache.serverTickWhile(counting()) }
    val hutches by BooleanSetting("Hutches", true, desc = "How many rabbits sit in each hutch.")

    private val HUTCH_HIGH = Array(M4.HUTCHES.size) { M4.HUTCHES[it].add(0.0, 0.5, 0.0) }

    private fun counting() = M4.active && Thorn.starts > 0 && Thorn.rabbitsLeft(ServerUtils.serverTicks) > 0

    init {
        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.BOSS) { // gate: M4.active is only true between M4.enterBoss and clearEntities (SubscribeWhile on floor 4 && inBoss), no side effects before
            if (!hutches || !M4.active) return@on
            for (i in M4.HUTCHES.indices) {
                val text = M4.hutchText[i] ?: continue
                val n = M4.hutchCounts[i]
                if (n < 5) drawText(text, M4.HUTCHES[i], 2f, true) else if (n < 10) drawText(text, M4.HUTCHES[i], 3f, true) else drawText(text, HUTCH_HIGH[i], 5f, true)
            }
        }
    }
}
