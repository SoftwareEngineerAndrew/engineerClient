package com.engineerclient.terminals

import com.adm.utils.Color
import com.adm.utils.render.roundedRect
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

object TermSpeedAids {
    val CONTRAST_N1 = Color(0xFF, 0xEE, 0x33, 1f)
    val CONTRAST_N2 = Color(0x22, 0xE5, 0xFF, 1f)
    val CONTRAST_N3 = Color(0x4D, 0x88, 0xFF, 1f)
    val CONTRAST_N4 = Color(0x7A, 0x52, 0xCC, 0.67f)
    val DARK_TEXT_RGBA = 0xFF111111.toInt()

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

    // Numbers in its fixed order, others along the handler's fastest route over the whole window.
    private fun order(t: TerminalHandler): List<Int> = if (t.type == TerminalTypes.NUMBERS) t.solution else t.route

    fun primaryFor(t: TerminalHandler, numbers: Boolean = Terminals.popOutNumbers): Int {
        if (t.type == TerminalTypes.MELODY || (t.type == TerminalTypes.NUMBERS && !numbers)) return -1
        return order(t).firstOrNull() ?: -1
    }

    // Melody pointer moves 1 col / 500 ms; cols 1..5
    internal fun melodyStepsUntilAligned(pointerCol: Int, direction: Int, targetCol: Int): Int {
        if (pointerCol !in 1..5 || targetCol !in 1..5) return -1
        if (pointerCol == targetCol) return 0
        var d = if (direction >= 0) 1 else -1
        if (pointerCol == 1 && d < 0) d = 1 else if (pointerCol == 5 && d > 0) d = -1
        var p = pointerCol
        var steps = 0
        while (p != targetCol && steps < 16) {
            p += d
            if (p == 1 || p == 5) d = -d
            steps++
        }
        return if (p == targetCol) steps else -1
    }

    internal fun dimRgba(rgba: Int): Int {
        val a = (((rgba ushr 24) and 0xFF) * 0.70f).toInt().coerceIn(0, 255)
        val r = (((rgba ushr 16) and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        val g = (((rgba ushr 8) and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        val b = ((rgba and 0xFF) * 0.45f).toInt().coerceIn(0, 255)
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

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
        centerX: (Int) -> Float,
        centerY: (Int) -> Float,
    ) {
        if (!Terminals.researchPathLines || t.type == TerminalTypes.MELODY) return
        val path = order(t)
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

    fun drawPendingOutline(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, thickness: Float = 1f) {
        val rgba = 0x66FFFFFF
        rect(g, x, y, w, thickness, rgba)
        rect(g, x, y + h - thickness, w, thickness, rgba)
        rect(g, x, y + thickness, thickness, h - thickness * 2f, rgba)
        rect(g, x + w - thickness, y + thickness, thickness, h - thickness * 2f, rgba)
    }

    fun drawMelodyApproachBar(g: GuiGraphicsExtractor, m: MelodyHandler, x: Float, y: Float, w: Float, h: Float) {
        if (!Terminals.researchMelodyApproach) return
        val frac = m.approachProgress()
        if (frac < 0f) return
        val hit = m.inClickWindow()
        val barH = 3f
        rect(g, x, y + h - barH, w, barH, 0x80000000.toInt())
        val color = if (hit) 0xFFFFFFFF.toInt() else 0xFF55FF55.toInt()
        rect(g, x, y + h - barH, w * frac, barH, color)
    }

    fun drawClickGauge(g: GuiGraphicsExtractor, centerX: Float, topY: Float) {
        if (!Terminals.researchClickGauge) return
        val budget = ClickLimit.remainingBudget()
        val refill = ClickLimit.refillProgress()
        val blocked = ClickLimit.blockedCueStrength()
        val shakeX = if (blocked > 0f) sin(blocked * 24f) * 2.5f * blocked else 0f
        val segW = 14f
        val gap = 2f
        val totalW = 5 * segW + 4 * gap
        val startX = centerX - totalW / 2f + shakeX
        val redMix = (blocked * 110f).toInt().coerceIn(0, 110)
        val bgRgba = (0x99 shl 24) or (redMix shl 16)
        rect(g, startX - 3f, topY - 2f, totalW + 6f, 11.5f, bgRgba)
        if (blocked > 0f) {
            val borderRgba = (((blocked * 220f).toInt().coerceIn(0, 220)) shl 24) or 0xFF4444
            rect(g, startX - 3f, topY - 2f, totalW + 6f, 1f, borderRgba)
            rect(g, startX - 3f, topY + 8.5f, totalW + 6f, 1f, borderRgba)
            rect(g, startX - 3f, topY - 1f, 1f, 9.5f, borderRgba)
            rect(g, startX + totalW + 2f, topY - 1f, 1f, 9.5f, borderRgba)
        }
        val activeColor = when {
            budget >= 3 -> 0xFF55FF55.toInt()
            budget == 2 -> 0xFFFFFF55.toInt()
            else -> 0xFFFF5555.toInt()
        }
        val nextFillColor = (activeColor and 0x00FFFFFF) or 0xAA000000.toInt()
        for (i in 0 until 5) {
            val sx = startX + i * (segW + gap)
            if (i < budget) {
                rect(g, sx, topY, segW, 4f, activeColor)
            } else {
                rect(g, sx, topY, segW, 4f, 0x55444444)
                if (i == budget && refill > 0f) {
                    rect(g, sx, topY, segW * refill, 4f, nextFillColor)
                }
            }
        }
        val barY = topY + 5.5f
        val barH = 2.5f
        rect(g, startX, barY, totalW, barH, 0x55333333)
        val barFrac = if (budget >= 5) 1f else refill
        val barColor = if (blocked > 0f) 0xFFFF6666.toInt() else activeColor
        if (barFrac > 0f) rect(g, startX, barY, totalW * barFrac, barH, barColor)
    }

    private const val DONE_SINGLE = "§aDone §7— waiting on server..."
    private const val DONE_TOP = "§aDone"
    private const val DONE_BOT = "§7waiting on server..."

    fun showsDoneWaiting(t: TerminalHandler): Boolean = showsDoneWaiting(t, Terminals.doneWaitingOverlay)

    internal fun showsDoneWaiting(t: TerminalHandler, enabled: Boolean): Boolean = enabled && t.awaitingServerClose

    fun drawDoneWaitingOverlay(g: GuiGraphicsExtractor, x: Float, y: Float, w: Float, h: Float, roundness: Float = 0f) {
        if (roundness > 0f) {
            g.roundedRect(x.toInt(), y.toInt(), (x + w).toInt(), (y + h).toInt(), 0x88000000.toInt(), roundness)
        } else {
            rect(g, x, y, w, h, 0x88000000.toInt())
        }
        val font = com.engineerclient.EngineerClient.mc.font
        val singleW = font.width(DONE_SINGLE)
        val twoLine = singleW + 16f > w
        val pillW = if (twoLine) maxOf(font.width(DONE_TOP), font.width(DONE_BOT)) + 14f else singleW + 14f
        val pillH = if (twoLine) font.lineHeight * 2 + 12f else font.lineHeight + 10f
        val cx = x + w / 2f
        val cy = y + h / 2f
        val px = cx - pillW / 2f
        val py = cy - pillH / 2f
        rect(g, px, py, pillW, pillH, 0xCC11161C.toInt())
        val border = 0xAA55FF55.toInt()
        rect(g, px, py, pillW, 1f, border)
        rect(g, px, py + pillH - 1f, pillW, 1f, border)
        rect(g, px, py + 1f, 1f, pillH - 2f, border)
        rect(g, px + pillW - 1f, py + 1f, 1f, pillH - 2f, border)
        if (twoLine) {
            g.centeredText(font, DONE_TOP, cx.toInt(), (py + 5f).toInt(), -1)
            g.centeredText(font, DONE_BOT, cx.toInt(), (py + 7f + font.lineHeight).toInt(), -1)
        } else {
            g.centeredText(font, DONE_SINGLE, cx.toInt(), (cy - font.lineHeight / 2f).toInt(), -1)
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
