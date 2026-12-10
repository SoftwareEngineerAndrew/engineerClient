package com.engineerclient.dungeon

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.ColorSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Color
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.hud.EngineerHudCache

object LagWarning : Module(
    name = "Lag Warning",
    category = Category.RENDER,
    description = "Shows how long the server has been frozen once it passes a threshold.",
    key = null,
) {
    private val color by ColorSetting("Color", Color(245, 73, 39), false, desc = "Text colour.")
    private val threshold by NumberSetting("Threshold", 500, 100..2000, 100, desc = "Shown after this long without a server tick.", unit = "ms")
    private val dungeonsOnly by BooleanSetting("Only in Dungeons", true, desc = "Only shows in dungeons.")

    @Volatile private var lastTick = System.currentTimeMillis()

    private val hud by HUD("Lag Warning", "Time since the last server tick.", false, 400, 200, 2f) { example ->
        val since = System.currentTimeMillis() - lastTick
        val shown = example || frozen(since)
        if (!shown) return@HUD 0 to 0
        val label = if (example) "567ms" else "${since}ms"
        text(label, 0, 0, color, true)
        mc.font.width(label) to mc.font.lineHeight
    }.withStateHash { EngineerHudCache.countWhile(armed() && EngineerHudCache.wallMillis() - lastTick > threshold) { 0L } }

    private fun armed() = !mc.isLocalServer && (!dungeonsOnly || DungeonUtils.inDungeons)

    private fun frozen(ms: Long) = ms > threshold && armed()

    init {
        on<TickEvent.Server> { lastTick = System.currentTimeMillis() }
        on<LevelEvent.Load> { lastTick = System.currentTimeMillis() }
    }
}
