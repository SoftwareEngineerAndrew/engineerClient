package com.engineerclient.misc

import com.engineerclient.EngineerClient.mc
import com.adm.features.ModuleManager

// HudOnScreenMixin wraps ADM's in-play HUD draw. ADM clamps only in its editor; in play smaller window/bigger GUI scale/wider HUD can go off screen.
// Draw clamped (as editor would), then restore saved positions: back in place once there's room.
object OnScreen {

    // triples (index, savedX, savedY) of HUDs moved this draw
    // triples (index, savedX, savedY) of HUDs moved this draw
    private var moved = IntArray(48)

    @JvmStatic
    fun hudsOnScreen(draw: Runnable) {
        val width = mc.window.guiScaledWidth
        val height = mc.window.guiScaledHeight
        // minimised window: size 0, leave HUDs
        if (width <= 0 || height <= 0) return draw.run()
        val settings = ModuleManager.hudSettingsCache
        var n = 0
        for (i in settings.indices) {
            val setting = settings[i]
            if (!setting.isEnabled) continue
            val hud = setting.hud
            val x = hud.x.coerceIn(0, (width - hud.scaledWidth).coerceAtLeast(0))
            val y = hud.y.coerceIn(0, (height - hud.scaledHeight).coerceAtLeast(0))
            if (x == hud.x && y == hud.y) continue
            if (n + 3 > moved.size) moved = moved.copyOf(moved.size * 2)
            moved[n] = i; moved[n + 1] = hud.x; moved[n + 2] = hud.y
            n += 3
            hud.x = x; hud.y = y
        }
        try {
            draw.run()
        } finally {
            var k = 0
            while (k < n) {
                val hud = settings[moved[k]].hud
                hud.x = moved[k + 1]; hud.y = moved[k + 2]
                k += 3
            }
        }
    }
}
