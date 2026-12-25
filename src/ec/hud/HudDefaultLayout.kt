package com.engineerclient.hud

import adm.ec.settings.impl.HudElement
import adm.ec.features.ModuleManager
import adm.ec.AdmMod.mc
import io.github.aeterna.Tunables

// D53. Where a HUD the player never placed is drawn. Module defaults are positions in the layout they were drawn in
// (Tunables.hudDesignW x hudDesignH, inferred: every default fits 960x540 = GUI scale 2 at 1080p). They were used as raw GUI
// pixels, so at a smaller GUI (scale Auto on 1080p = 480x270) 16 started at or past the edge, and 40 shared (10,10).
// Here each default maps proportionally onto the current GUI, enabled HUDs sharing one point are stacked (registration
// order, wrapping into columns) instead of drawn on top of each other, and every box is kept on screen once measured.
// Recomputed only when the GUI size, the enabled set (HudVersions.settings), a measured size or a placement changes.
object HudDefaultLayout {
    class Entry(val designX: Int, val designY: Int, val width: Int, val height: Int, val stacks: Boolean) {
        var x = 0
        var y = 0
    }

    private var stampSettings = Int.MIN_VALUE
    private var stampW = -1
    private var stampH = -1
    private var stampSizes = -1
    private var stampDesignW = -1
    private var stampDesignH = -1
    private var stampGap = -1
    @JvmField var relayouts = 0L
    @JvmField var movedRelayouts = 0L
    @JvmField var layoutEpoch = 0
    @JvmField var layoutSizeEpoch = 0

    fun x(hud: HudElement): Int { ensure(); return hud.laidX }
    fun y(hud: HudElement): Int { ensure(); return hud.laidY }

    private fun ensure() {
        // mc.window is null until the game window exists (mod init registers HUDs before it). Read through elvis: a plain
        // `val window = mc.window` gets a Kotlin not-null check (the getter is @NonNull) that threw at startup in cp20.
        val w = mc.window?.guiScaledWidth ?: 0
        val h = mc.window?.guiScaledHeight ?: 0
        // no window yet (mod init, ModuleManager may still be initialising) or minimised: keep the last answer
        // (laidX/laidY start as the design position)
        if (w <= 0 || h <= 0) return
        val settings = io.github.aeterna.gui.HudVersions.settings
        if (settings == stampSettings && w == stampW && h == stampH && layoutSizeEpoch == stampSizes &&
            Tunables.hudDesignW == stampDesignW && Tunables.hudDesignH == stampDesignH && Tunables.hudDefaultGap == stampGap) return
        stampSettings = settings; stampW = w; stampH = h; stampSizes = layoutSizeEpoch
        stampDesignW = Tunables.hudDesignW; stampDesignH = Tunables.hudDesignH; stampGap = Tunables.hudDefaultGap
        relayouts++
        val settingsList = ModuleManager.hudSettingsCache
        val huds = ArrayList<HudElement>(settingsList.size)
        val entries = ArrayList<Entry>(settingsList.size)
        for (s in settingsList) {
            val hud = s.hud
            huds += hud
            entries += Entry(hud.defaultX, hud.defaultY, (hud.width * hud.scale).toInt(), (hud.height * hud.scale).toInt(), s.hud.enabled && hud.x == hud.defaultX && hud.y == hud.defaultY)
        }
        layout(entries, w, h, Tunables.hudDesignW, Tunables.hudDesignH, Tunables.hudDefaultGap)
        var moved = false
        for (i in huds.indices) {
            val hud = huds[i]; val e = entries[i]
            if (hud.laidX != e.x || hud.laidY != e.y) { hud.laidX = e.x; hud.laidY = e.y; moved = true }
        }
        // a stacked neighbour can move when another HUD's size changed mid-draw: the retained HUD layers key on layoutEpoch
        if (moved) { layoutEpoch++; movedRelayouts++ }
    }

    // pure: tested directly. w/h 0 (no window yet) = the design position unchanged
    fun layout(entries: List<Entry>, w: Int, h: Int, designW: Int, designH: Int, gap: Int) {
        if (w <= 0 || h <= 0 || designW <= 0 || designH <= 0) {
            for (e in entries) { e.x = e.designX; e.y = e.designY }
            return
        }
        // per design point: next free y, the current column's left offset and width
        val cursor = HashMap<Long, IntArray>()
        for (e in entries) {
            val baseX = Math.round(e.designX.toDouble() * w / designW).toInt()
            val baseY = Math.round(e.designY.toDouble() * h / designH).toInt()
            if (!e.stacks) {
                e.x = clamp(baseX, w - e.width)
                e.y = clamp(baseY, h - e.height)
                continue
            }
            val c = cursor.getOrPut((e.designX.toLong() shl 32) or (e.designY.toLong() and 0xFFFFFFFFL)) { intArrayOf(baseY, 0, 0) }
            if (c[0] > baseY && c[0] + e.height > h) { c[1] += c[2] + gap; c[0] = baseY; c[2] = 0 }
            e.x = clamp(baseX + c[1], w - e.width)
            e.y = clamp(c[0], h - e.height)
            if (e.height > 0) c[0] += e.height + gap
            c[2] = maxOf(c[2], e.width)
        }
    }

    private fun clamp(v: Int, max: Int): Int = if (v < 0 || max <= 0) 0 else if (v > max) max else v

    fun line(): String = "default layout ${Tunables.hudDesignW}x${Tunables.hudDesignH} gap ${Tunables.hudDefaultGap} (Tuning) relayouts $relayouts moved $movedRelayouts"
}
