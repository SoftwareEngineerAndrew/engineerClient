package com.adm.features.impl.boss

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.textDim
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.AdmMod.mc
import com.engineerclient.hud.EngineerHudCache

object StormLastBreath : Module(
    name = "Storm Last Breath",
    description = "M7: times a Last Breath so its Duplex arrows hit Storm as Purple crushes him."
) {
    private val ding by BooleanSetting("Release Ding", true, desc = "Dings when to release with your current aim and draw.")
    private val marker by BooleanSetting("Aim Marker", true, desc = "Where to aim at Storm for your draw.")
    private val color by ColorSetting("Marker Color", Colors.MINECRAFT_DARK_PURPLE, true, desc = "Colour of the aim marker.")
    private val countdown by HUD("Storm Last Breath Countdown", "Seconds to release, ping included.", true, 400, 280, 3f) { example ->
        if (example) return@HUD textDim("§e1.25 §725t", 0, 0, Colors.WHITE)
        StormRelease.countdownText()?.let { textDim(it, 0, 0, Colors.WHITE) } ?: (0 to 0)
    }.withStateHash { EngineerHudCache.tickWhile(StormRelease.aiming) }

    private fun inM7() = DungeonUtils.inBoss && DungeonUtils.floor?.let { it.isMM && it.floorNumber == 7 } == true

    private val tick = Runnable { StormRelease.tick(ding && inM7(), inM7()) }

    init {
        on<TickEvent.Server> { mc.execute(tick) }
        on<RenderExtractEvent> { if (marker) StormRelease.render(this, color) }
    }
}
