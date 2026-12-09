package com.engineerclient.cleargallery

import com.adm.AdmMod.mc
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ClearHeatScreen(private val previous: Screen, private val clear: Clear, all: List<Clear>, private val replay: (Clear) -> Unit) :
    Screen(Component.literal("Clear Heatmap")) {
    private val map = ClearMap(clear)
    private val average = HeatScale.averages(all, clear)
    private val rooms = clear.heat.sortedByDescending { it.ticks }
    private val byName = clear.heat.associateBy { it.name }
    private var selected: RoomHeat? = null
    private var dwell: FloatArray? = null
    private var scroll = 0

    private val winW get() = min(520, width - 20)
    private val winH get() = min(300, height - 20)
    private val winX get() = (width - winW) / 2
    private val winY get() = (height - winH) / 2
    private val mapSize get() = min(winH - 40, winW - LIST_W - 30)
    private val mapX get() = winX + 10
    private val mapY get() = winY + 30
    private val listX get() = mapX + mapSize + 10
    private val listW get() = winX + winW - 10 - listX
    private val listY get() = mapY
    private val listH get() = winH - 40 - DETAIL_H

    private fun tint(h: RoomHeat): Int = when (HeatScale.band(h.ticks, average[h.name])) {
        HeatScale.Band.FAST -> 0x7040E040
        HeatScale.Band.NORMAL -> 0x70E0E040
        HeatScale.Band.SLOW -> 0x80E04040.toInt()
        HeatScale.Band.NEW -> 0x30FFFFFF
    }

    private fun textColor(h: RoomHeat): Int = when (HeatScale.band(h.ticks, average[h.name])) {
        HeatScale.Band.FAST -> 0xFF55FF55.toInt()
        HeatScale.Band.NORMAL -> 0xFFFFFF55.toInt()
        HeatScale.Band.SLOW -> 0xFFFF5555.toInt()
        HeatScale.Band.NEW -> -1
    }

    private fun versus(h: RoomHeat): String {
        val avg = average[h.name] ?: return ""
        if (avg <= 0) return ""
        val pct = ((h.ticks / avg - 1) * 100).roundToInt()
        return if (pct >= 0) "+$pct%" else "$pct%"
    }

    override fun extractRenderState(g: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        val x = winX; val y = winY; val w = winW; val h = winH
        g.fill(x, y, x + w, y + h, 0xE0101014.toInt())
        val total = clear.heat.sumOf { it.ticks }
        g.text(font, "${clear.floor} · ${time(clear.timeMs)} · rooms ${HeatScale.time(total)}", x + 10, y + 12, -1)
        button(g, replayX(), "Replay", mouseX, mouseY)

        val tints = clear.heat.associate { it.name to tint(it) }
        val sel = selected
        map.drawHeat(g, mapX, mapY, mapSize, tints, sel?.path.orEmpty(), dwell)
        for (r in clear.heat) {
            val (cx, cy) = map.centre(r.name, mapX, mapY, mapSize) ?: continue
            val label = HeatScale.time(r.ticks)
            val pose = g.pose()
            pose.pushMatrix()
            pose.translate(cx.toFloat(), cy.toFloat())
            pose.scale(LABEL)
            g.centeredText(font, label, 0, -4, if (r === sel) 0xFFFFFFFF.toInt() else 0xFFE8E8E8.toInt())
            pose.popMatrix()
        }

        g.enableScissor(listX, listY, listX + listW, listY + listH)
        for ((i, r) in rooms.withIndex()) {
            val ry = listY + i * ROW - scroll
            if (ry + ROW < listY || ry > listY + listH) continue
            val over = mouseX in listX until listX + listW && mouseY in ry until ry + ROW && mouseY in listY until listY + listH
            if (r === sel || over) g.fill(listX, ry, listX + listW, ry + ROW, if (r === sel) ACCENT_DIM else 0x20FFFFFF)
            val right = HeatScale.time(r.ticks) + versus(r).let { if (it.isEmpty()) "" else " $it" }
            val nameW = listW - 6 - font.width(right) - 4
            val name = if (font.width(r.name) <= nameW) r.name else font.plainSubstrByWidth(r.name, nameW - font.width("..")) + ".."
            g.text(font, name, listX + 3, ry + 3, -1)
            g.text(font, right, listX + listW - 3 - font.width(right), ry + 3, textColor(r))
        }
        g.disableScissor()

        val dy = listY + listH + 4
        g.fill(listX, dy, listX + listW, dy + DETAIL_H - 4, 0x14FFFFFF)
        if (sel == null) g.text(font, "Click a room for its last 2 secrets", listX + 4, dy + 4, GREY)
        else detail(sel).forEachIndexed { i, line -> g.text(font, line, listX + 4, dy + 4 + i * 10, if (i == 0) -1 else GREY) }

        super.extractRenderState(g, mouseX, mouseY, a)
        map.roomAt(mouseX.toDouble(), mouseY.toDouble(), mapX, mapY, mapSize)?.let { byName[it] }?.let { tooltip(g, detail(it), mouseX, mouseY) }
    }

    private fun detail(r: RoomHeat): List<String> {
        val lines = ArrayList<String>(4)
        lines += r.name
        val avg = average[r.name]?.let { " (avg ${HeatScale.time(it.toInt())}, ${versus(r)})" } ?: ""
        lines += "Time ${HeatScale.time(r.ticks)}$avg"
        lines += "Visits ${r.visits} · secrets ${r.found}"
        lines += r.lastTwoTicks?.let { "Last 2 secrets ${HeatScale.time(it)}" } ?: "Last 2 secrets: under 3 found"
        return lines
    }

    private fun tooltip(g: GuiGraphicsExtractor, lines: List<String>, mx: Int, my: Int) {
        val w = lines.maxOf { font.width(it) } + 8
        val h = lines.size * 10 + 6
        val tx = min(mx + 10, width - w - 2)
        val ty = min(my + 10, height - h - 2)
        g.fill(tx, ty, tx + w, ty + h, 0xF0181820.toInt())
        lines.forEachIndexed { i, s -> g.text(font, s, tx + 4, ty + 4 + i * 10, if (i == 0) -1 else GREY) }
    }

    private fun replayX() = winX + winW - 10 - BUTTON_W

    private fun button(g: GuiGraphicsExtractor, bx: Int, label: String, mouseX: Int, mouseY: Int) {
        val over = mouseX in bx until bx + BUTTON_W && mouseY in winY + 8 until winY + 24
        g.fill(bx, winY + 8, bx + BUTTON_W, winY + 24, if (over) 0x30FFFFFF else 0x12FFFFFF)
        g.centeredText(font, label, bx + BUTTON_W / 2, winY + 12, -1)
    }

    private fun select(r: RoomHeat?) {
        selected = if (r === selected) null else r
        dwell = selected?.path?.let(HeatScale::dwell)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        if (event.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(event, doubleClick)
        val mx = event.x().toInt(); val my = event.y().toInt()
        if (mx in replayX() until replayX() + BUTTON_W && my in winY + 8 until winY + 24) { replay(clear); return true }
        map.roomAt(event.x(), event.y(), mapX, mapY, mapSize)?.let { byName[it] }?.let { select(it); return true }
        if (mx in listX until listX + listW && my in listY until listY + listH) {
            rooms.getOrNull((my - listY + scroll) / ROW)?.let { select(it); return true }
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontal: Double, vertical: Double): Boolean {
        scroll = (scroll - (vertical * 20).toInt()).coerceIn(0, max(0, rooms.size * ROW - listH))
        return true
    }

    override fun isPauseScreen() = false

    override fun onClose() { mc.gui.setScreen(previous) }

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    private companion object {
        const val LIST_W = 170
        const val DETAIL_H = 48
        const val ROW = 14
        const val BUTTON_W = 70
        const val LABEL = 0.6f
        const val ACCENT_DIM = 0x6455AAFF
        const val GREY = 0xFFA0A0A0.toInt()
    }
}
