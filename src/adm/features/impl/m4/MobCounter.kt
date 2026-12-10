package com.adm.features.impl.m4

import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.textDim
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.thorn.Thorn
import kotlin.math.max

object MobCounter : Module(
    name = "Mob Counter",
    category = Category.M4,
    description = "Spirits alive by kind, and the kills that counted for nothing."
) {
    val mobHud by HUD("Mob Counter", "Spirits alive by kind, those under Thorn and rabbits in the middle.", true, 10, 55) { example ->
        if (!example && !M4.active) return@HUD 0 to 0
        var width = textDim("Mobs: ${if (example) 0 else Thorn.banked}", 0, 0, Colors.WHITE).first
        for (i in 0 until Thorn.KINDS) width = max(width, textDim("${M4.NAMES[i]}: ${if (example) 0 else Thorn.counts[i]}", 0, (i + 1) * 9, M4.COLORS[i]).first)
        width = max(width, textDim("Under Thorn: ${if (example) 0 else M4.underThorn}", 0, 63, Colors.MINECRAFT_RED).first)
        width = max(width, textDim("Rabbits in Mid: ${if (example) 0 else M4.rabbitsMid}", 0, 72, M4.COLORS[Thorn.RABBIT]).first)
        width to 80
    }.withStateHash { if (M4.active) EngineerHudCache.mix(EngineerHudCache.mix(EngineerHudCache.mix(1L, Thorn.version), M4.underThorn), M4.rabbitsMid) else 0L }
    private val overkillHud by HUD("Overkill Counter", "Spirits killed while the bear spawns or is alive, by kind: kills that count for nothing.", true, 10, 150) { example ->
        if (!example && !M4.active) return@HUD 0 to 0
        var width = textDim("Overkill: ${if (example) 0 else Thorn.overkillTotal}", 0, 0, Colors.WHITE).first
        for (i in 0 until Thorn.KINDS) width = max(width, textDim("${M4.NAMES[i]}: ${if (example) 0 else Thorn.overkill[i]}", 0, (i + 1) * 9, M4.COLORS[i]).first)
        width to 62
    }.withStateHash { if (M4.active) EngineerHudCache.mix(1L, Thorn.overkillTotal) else 0L }
}
