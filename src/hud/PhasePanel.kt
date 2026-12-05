package com.engineerclient.hud

import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor

/** The HUD editor's "show during" panel for one HUD's phases. */
class PhasePanel(textWidth: (String) -> Int, private val get: () -> Int, private val set: (Int) -> Unit) {
    var x = 0
    var y = 0

    private val col = maxOf(
        HudPhaseRules.PRESETS.maxOf { textWidth(it.first) } + 6,
        HudPhase.entries.maxOf { textWidth(it.label) } + BOX + 4,
    )
    val width = PAD * 2 + COLS * col
    val height = PAD * 2 + ROW + ROWS * ROW

    /** Beside its HUD, on the left if the right is off screen, kept on screen. */
    fun place(hudX: Int, hudY: Int, hudW: Int, screenW: Int, screenH: Int) {
        val right = hudX + hudW + GAP
        x = (if (right + width <= screenW) right else hudX - GAP - width).coerceIn(0, maxOf(0, screenW - width))
        y = hudY.coerceIn(0, maxOf(0, screenH - height))
    }

    fun cell(i: Int): Pair<Int, Int> = x + PAD + i % COLS * col to y + PAD + ROW + i / COLS * ROW

    private fun at(mx: Int, my: Int): Int {
        val cx = mx - x - PAD
        val cy = my - y - PAD - ROW
        if (cx < 0 || cy < 0 || cx >= COLS * col || cy >= ROWS * ROW) return -1
        return cy / ROW * COLS + cx / col
    }

    fun contains(mx: Int, my: Int) = mx >= x && my >= y && mx < x + width && my < y + height

    /** Whether the click was the panel's. */
    fun click(mx: Int, my: Int): Boolean {
        if (!contains(mx, my)) return false
        val i = at(mx, my)
        when {
            i < 0 -> {}
            i < PRESET_CELLS -> set(HudPhaseRules.PRESETS[i].second)
            else -> set(get() xor HudPhase.entries[i - PRESET_CELLS].bit)
        }
        return true
    }

    fun draw(g: GuiGraphicsExtractor, font: Font) {
        val rule = get()
        g.fill(x, y, x + width, y + height, BACK)
        g.text(font, "Show during:", x + PAD, y + PAD, WHITE, true)
        for ((i, preset) in HudPhaseRules.PRESETS.withIndex()) {
            val (cx, cy) = cell(i)
            if (rule == preset.second) g.fill(cx - 1, cy - 1, cx + col - 3, cy + ROW - 2, PICKED)
            g.text(font, preset.first, cx + 2, cy + 1, WHITE, true)
        }
        for (p in HudPhase.entries) {
            val (cx, cy) = cell(PRESET_CELLS + p.ordinal)
            g.fill(cx, cy + 1, cx + BOX, cy + 1 + BOX, OUTLINE)
            g.fill(cx + 1, cy + 2, cx + BOX - 1, cy + BOX, if (rule and p.bit != 0) ON else BACK)
            g.text(font, p.label, cx + BOX + 3, cy + 1, WHITE, true)
        }
    }

    enum class Action { Panel, Close, Open, Pass }

    companion object {
        /** What a click does: [open] is the HUD whose panel is up, [onPanel] whether the click is on it, [hit] the HUD under it. */
        fun action(open: Any?, onPanel: Boolean, hit: Any?, right: Boolean): Action = when {
            right && open != null && (onPanel || hit === open || hit == null) -> Action.Close
            right -> if (hit != null) Action.Open else Action.Pass
            onPanel -> Action.Panel
            open != null -> Action.Close
            else -> Action.Pass
        }

        // Both change which HUDs are picked, so the panel would be left on the old one.
        fun closesOn(key: Int, ctrl: Boolean) = key == InputConstants.KEY_TAB || key == InputConstants.KEY_T && ctrl

        const val PRESET_CELLS = 4
        private const val COLS = 4
        private const val ROWS = 4
        private const val ROW = 12
        private const val PAD = 4
        private const val BOX = 8
        private const val GAP = 2
        private const val WHITE = -1
        private const val BACK = 0xE0101010.toInt()
        private const val PICKED = 0xFF3A6EA5.toInt()
        private const val OUTLINE = 0xFFAAAAAA.toInt()
        private const val ON = 0xFF55FF55.toInt()
    }
}
