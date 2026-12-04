package com.engineerclient.terminals

import com.adm.utils.Color
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow

/**
 * Pure computation and rendering helpers for Terminals -> Research-Backed Speed Aids.
 * All visual & audio aids work identically in real F7/M7 terminals and /termsim.
 */
object TermSpeedAids {
    val CONTRAST_N1 = Color(0xFF, 0xEE, 0x33, 1f)
    val CONTRAST_N2 = Color(0x22, 0xE5, 0xFF, 1f)
    val CONTRAST_N3 = Color(0x4D, 0x88, 0xFF, 1f)
    val CONTRAST_N4 = Color(0x7A, 0x52, 0xCC, 0.67f)
    val DARK_TEXT_RGBA = 0xFF111111.toInt()

    /** The fill of the [n]th next pane in Numbers, null for none. */
    fun contrastColor(n: Int): Color? = if (Terminals.threeNumberColors) when (n) {
        1 -> Terminals.contrast1
        2 -> Terminals.contrast2
        3 -> Terminals.contrast3
        else -> null
    } else when (n) {
        1 -> CONTRAST_N1
        2 -> CONTRAST_N2
        3 -> CONTRAST_N3
        4 -> CONTRAST_N4
        else -> null
    }

    fun darkNumber(kind: Int): Boolean {
        if (!Terminals.threeNumberColors) return kind == TerminalHandler.NUMBER_1
        return contrastColor(kind - TerminalHandler.NUMBER_1 + 1)?.let { darkReadsBetter(it.rgba) } == true
    }

    /** Whether [DARK_TEXT_RGBA] has more WCAG contrast than white on [rgba]. */
    internal fun darkReadsBetter(rgba: Int): Boolean {
        val fill = luminance(rgba) + 0.05
        return fill * fill > 1.05 * (luminance(DARK_TEXT_RGBA) + 0.05)
    }

    private fun luminance(rgba: Int): Double {
        fun linear(shift: Int): Double {
            val c = ((rgba ushr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(16) + 0.7152 * linear(8) + 0.0722 * linear(0)
    }

    /** Computes up to [maxLen] target slots for path-line lookahead. */
    internal fun computePath(slots: List<Int>, ordered: Boolean, anchorSlot: Int, maxLen: Int = 3): IntArray {
        if (slots.isEmpty() || maxLen <= 0) return IntArray(0)
        if (ordered) {
            val out = ArrayList<Int>(minOf(maxLen, slots.size))
            for (s in slots) {
                if (s !in out) {
                    out += s
                    if (out.size >= maxLen) break
                }
            }
            return out.toIntArray()
        }
        val remaining = LinkedHashSet<Int>(slots.size).apply { addAll(slots) }
        val out = ArrayList<Int>(minOf(maxLen, remaining.size))
        fun dist(a: Int, b: Int) = hypot(((a % 9) - (b % 9)).toDouble(), ((a / 9) - (b / 9)).toDouble())
        var cur = if (anchorSlot >= 0 && anchorSlot in remaining) {
            anchorSlot
        } else if (anchorSlot >= 0) {
            remaining.minBy { dist(anchorSlot, it) }
        } else {
            // Grid center (row 2, col 4 -> slot 22) when no cursor/lastClicked anchor exists.
            remaining.minBy { dist(22, it) }
        }
        out += cur
        remaining.remove(cur)
        while (out.size < maxLen && remaining.isNotEmpty()) {
            val next = remaining.minBy { dist(cur, it) }
            out += next
            remaining.remove(next)
            cur = next
        }
        return out.toIntArray()
    }

    /** Primary highlighted slot for Hick-Hyman pop-out: never fights the player's hovered valid target. */
    internal fun primaryTarget(slots: List<Int>, ordered: Boolean, hoveredSlot: Int, lastClicked: Int): Int {
        if (slots.isEmpty()) return -1
        if (!ordered && hoveredSlot >= 0 && hoveredSlot in slots) return hoveredSlot
        val anchor = if (hoveredSlot >= 0) hoveredSlot else lastClicked
        return computePath(slots, ordered, anchor, 1).firstOrNull() ?: -1
    }

    fun primaryFor(t: TerminalHandler, hoveredSlot: Int): Int {
        if (t.type == TerminalTypes.NUMBERS || t.type == TerminalTypes.MELODY) return -1
        val ordered = t is RubixHandler && t.orderedRoute().isNotEmpty()
        val slots = if (t is RubixHandler && t.orderedRoute().isNotEmpty()) t.orderedRoute() else t.solution
        return primaryTarget(slots, ordered, hoveredSlot, t.lastClicked)
    }

    /** Number of 500ms Melody steps until pointer (1..5) reaches [targetCol] (1..5). */
    internal fun melodyStepsUntilAligned(pointerCol: Int, direction: Int, targetCol: Int): Int {
        if (pointerCol !in 1..5 || targetCol !in 1..5) return -1
        if (pointerCol == targetCol) return 0
        val dir = if (direction >= 0) 1 else -1
        var p = pointerCol
        var d = dir
        var steps = 0
        while (p != targetCol && steps < 16) {
            p += d
            if (p == 1 || p == 5) d = -d
            steps++
        }
        return if (p == targetCol) steps else -1
    }

    /** Scales RGB down and slightly reduces alpha to dim future targets cleanly. */
    internal fun dimRgba(rgba: Int): Int {
        val a = (((rgba ushr 24) and 0xFF) * 0.70f).toInt().coerceIn(0, 255)
        val r = (((rgba ushr 16) and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        val g = (((rgba ushr 8) and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        val b = ((rgba and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** Pitch curve for Rising Progress Click Pitch, peaking with a crisp 1.9f chime at 1 click left. */
    internal fun risingPitch(remainingAfterClick: Int, totalClicks: Int): Float {
        if (remainingAfterClick == 1) return 1.9f
        val done = (totalClicks - remainingAfterClick).coerceAtLeast(0)
        val frac = if (totalClicks > 1) (done.toFloat() / (totalClicks - 1)).coerceIn(0f, 1f) else 1f
        return 0.85f + 0.70f * frac
    }

    fun drawBackgroundDim(g: GuiGraphicsExtractor, width: Int, height: Int) {
        if (Terminals.researchBgDim) g.fill(0, 0, width, height, 0xA6000000.toInt())
    }

    private fun drawLine(g: GuiGraphicsExtractor, x1: Float, y1: Float, x2: Float, y2: Float, thickness: Float, rgba: Int) {
        val dx = x2 - x1
        val dy = y2 - y1
        val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
        if (len < 0.5f) return
        g.pose().pushMatrix()
        g.pose().translate(x1, y1)
        g.pose().rotate(atan2(dy.toDouble(), dx.toDouble()).toFloat())
        g.pose().translate(0f, -thickness / 2f)
        g.pose().scale(len, thickness)
        g.fill(0, 0, 1, 1, rgba)
        g.pose().popMatrix()
    }

    fun drawPathOverlay(
        g: GuiGraphicsExtractor,
        t: TerminalHandler,
        hoveredSlot: Int,
        centerX: (Int) -> Float,
        centerY: (Int) -> Float,
    ) {
        if (!Terminals.researchPathLines || t.type == TerminalTypes.MELODY) return
        val ordered = t.type == TerminalTypes.NUMBERS || (t is RubixHandler && t.orderedRoute().isNotEmpty())
        val slots = if (t is RubixHandler && t.orderedRoute().isNotEmpty()) t.orderedRoute() else t.solution
        val anchor = if (hoveredSlot >= 0) hoveredSlot else t.lastClicked
        val path = computePath(slots, ordered, anchor, 3)
        if (path.size < 2) return
        if (path.size >= 3) {
            drawLine(g, centerX(path[1]), centerY(path[1]), centerX(path[2]), centerY(path[2]), Terminals.pathLineWidth * 2f / 3f, Terminals.pathLineColor2.rgba)
        }
        drawLine(g, centerX(path[0]), centerY(path[0]), centerX(path[1]), centerY(path[1]), Terminals.pathLineWidth, Terminals.pathLineColor.rgba)
    }

    fun drawHoverOutline(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, thickness: Float = 1.5f) {
        if (!Terminals.researchHoverOutline) return
        val rgba = Terminals.hoverOutlineColor.rgba
        rect(g, x, y, w, thickness, rgba)
        rect(g, x, y + h - thickness, w, thickness, rgba)
        rect(g, x, y + thickness, thickness, h - thickness * 2f, rgba)
        rect(g, x + w - thickness, y + thickness, thickness, h - thickness * 2f, rgba)
    }

    fun drawRubixAccent(g: GuiGraphicsExtractor, kind: Int, x: Float, y: Float, w: Float, h: Float) {
        if (!Terminals.researchRubixSymbols) return
        when (kind) {
            TerminalHandler.RUBIX_1, TerminalHandler.RUBIX_2 -> rect(g, x, y, 2f, h, 0xFF55FF55.toInt())
            TerminalHandler.RUBIX_M1, TerminalHandler.RUBIX_M2 -> rect(g, x + w - 2f, y, 2f, h, 0xFFFF5555.toInt())
        }
    }

    fun drawMelodyApproachBar(g: GuiGraphicsExtractor, m: MelodyHandler, x: Float, y: Float, w: Float, h: Float) {
        if (!Terminals.researchMelodyApproach) return
        val steps = m.stepsUntilAligned()
        if (steps < 0) return
        val frac = ((4 - steps).coerceIn(0, 4)) / 4f
        val barH = 3f
        rect(g, x, y + h - barH, w, barH, 0x80000000.toInt())
        val color = if (steps == 0) 0xFFFFFFFF.toInt() else 0xFF55FF55.toInt()
        rect(g, x, y + h - barH, w * frac, barH, color)
    }

    fun drawClickGauge(g: GuiGraphicsExtractor, centerX: Float, topY: Float) {
        if (!Terminals.researchClickGauge) return
        val budget = ClickLimit.remainingBudget()
        val segW = 14f
        val gap = 2f
        val totalW = 5 * segW + 4 * gap
        val startX = centerX - totalW / 2f
        rect(g, startX - 3f, topY - 2f, totalW + 6f, 8f, 0x99000000.toInt())
        val activeColor = when {
            budget >= 3 -> 0xFF55FF55.toInt()
            budget == 2 -> 0xFFFFFF55.toInt()
            else -> 0xFFFF5555.toInt()
        }
        for (i in 0 until 5) {
            val rgba = if (i < budget) activeColor else 0x55444444
            rect(g, startX + i * (segW + gap), topY, segW, 4f, rgba)
        }
    }

    private fun rect(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, rgba: Int) {
        g.pose().pushMatrix()
        g.pose().translate(x, y)
        g.pose().scale(w, h)
        g.fill(0, 0, 1, 1, rgba)
        g.pose().popMatrix()
    }
}
