package com.engineerclient.misc

import com.adm.clickgui.settings.impl.HudElement
import com.adm.features.ModuleManager
import com.engineerclient.EngineerClient.mc

// ADM HUDs never off-screen in play: ADM clamps only in its editor; a smaller window / bigger GUI scale / wider HUD can
// push a saved position off screen. HudLayer draws each play HUD at drawX/drawY: its saved position clamped to the
// screen (as the editor would), worked out from the position, size and screen size it reads; the saved position itself
// is never touched, so it comes back once there's room. A HUD linked to a shown HUD follows where that one is drawn.
// A/B: Hook Engine > HUD Clamp Without Moving (off = old: move every off-screen HUD, draw, move back).
object OnScreen {
    @JvmField @Volatile var clampAtDraw = true

    @JvmStatic
    fun drawX(hud: HudElement, screenW: Int): Int = clampedX(hud, screenW, ModuleManager.hudSettingsCache.size)

    @JvmStatic
    fun drawY(hud: HudElement, screenH: Int): Int = clampedY(hud, screenH, ModuleManager.hudSettingsCache.size)

    // depth: link chains are acyclic (linkTo refuses cycles); bounded by the HUD count in case a config holds one anyway
    private fun clampedX(hud: HudElement, screenW: Int, depth: Int): Int {
        val x = hud.x
        val p = if (depth > 0) hud.parent()?.takeIf { it.enabled } else null
        val raw = if (p == null) x else clampedX(p, screenW, depth - 1) + (x - p.x)
        return clamp(raw, screenW - hud.scaledWidth)
    }

    private fun clampedY(hud: HudElement, screenH: Int, depth: Int): Int {
        val y = hud.y
        val p = if (depth > 0) hud.parent()?.takeIf { it.enabled } else null
        val raw = if (p == null) y else clampedY(p, screenH, depth - 1) + (y - p.y)
        return clamp(raw, screenH - hud.scaledHeight)
    }

    // = v.coerceIn(0, max.coerceAtLeast(0))
    @JvmStatic
    fun clamp(v: Int, max: Int): Int = if (v < 0 || max <= 0) 0 else if (v > max) max else v

    // -- old path (A/B off): move off-screen HUDs in place around the draw, then restore. triples (index, savedX, savedY)
    private var moved = IntArray(48)
    private var movedCount = 0

    @JvmStatic
    fun legacyMoveIn() {
        movedCount = 0
        val width = mc.window.guiScaledWidth
        val height = mc.window.guiScaledHeight
        // minimised window: size 0, leave HUDs
        if (width <= 0 || height <= 0) return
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
        movedCount = n
    }

    @JvmStatic
    fun legacyRestore() {
        val settings = ModuleManager.hudSettingsCache
        var k = 0
        while (k < movedCount) {
            val hud = settings[moved[k]].hud
            hud.x = moved[k + 1]; hud.y = moved[k + 2]
            k += 3
        }
        movedCount = 0
    }
}
