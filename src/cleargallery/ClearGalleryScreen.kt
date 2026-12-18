package com.engineerclient.cleargallery

import com.adm.AdmMod.mc
import com.engineerclient.EngineerClient
import com.engineerclient.adr.ADR
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import java.nio.file.Files
import kotlin.math.max
import kotlin.math.min

class ClearGalleryScreen(private val previous: Screen?) : Screen(Component.literal("Clear Gallery")) {
    private enum class Tab(val label: String, val size: Int) { SOLO("Solo", 1), DUO("Duo", 2), TRIO("Trio", 3) }
    private enum class Sort(val label: String) { NEWEST("Newest"), FASTEST("Fastest") }

    private var all: List<Clear>? = null
    private var shown: List<Clear> = emptyList()
    private var floors: List<String> = emptyList()
    private var tab = Tab.SOLO
    private var floor: String? = null
    private var sort = Sort.NEWEST
    private var scroll = 0
    private val maps = HashMap<String, ClearMap>()
    private var loading = false
    private val uploading = HashSet<String>()

    private val winW get() = min(580, width - 20)
    private val winH get() = min(330, height - 20)
    private val winX get() = (width - winW) / 2
    private val winY get() = (height - winH) / 2
    private val gridX get() = winX + 10
    private val gridY get() = winY + 32
    private val gridW get() = winW - 20
    private val gridH get() = winH - 40
    private val cols get() = max(1, (gridW + GAP) / (CARD_W + GAP))
    private val rowsH get() = (shown.size + cols - 1) / cols * (CARD_H + GAP)

    override fun init() {
        if (all == null && !loading) { loading = true; ClearStore.load { list ->
            loading = false
            all = list
            for (c in list) runCatching { ClearMap(c) }.onSuccess { maps[c.recording] = it }
            // M7, F7, M6, F6 ... E: floor desc, MM before normal.
            floors = list.map { it.floor }.distinct().sortedWith(compareByDescending<String> { it.drop(1).toIntOrNull() ?: 0 }.thenBy { it.first() != 'M' })
            floor = list.firstOrNull()?.floor
            fill()
        } }
    }

    private fun fill() {
        val list = all ?: return
        shown = list.filter { it.size == tab.size && (floor == null || it.floor == floor) }
            .let { if (sort == Sort.FASTEST) it.sortedBy { c -> c.timeMs } else it }
        scroll = 0
    }

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        val x = winX; val y = winY; val w = winW; val h = winH
        graphics.fill(x, y, x + w, y + h, 0xE0101014.toInt())

        var tx = x + 10
        for (t in Tab.entries) {
            val tw = font.width(t.label) + 16
            val over = mouseX in tx until tx + tw && mouseY in y + 8 until y + 24
            graphics.fill(tx, y + 8, tx + tw, y + 24, if (t == tab) ACCENT_DIM else if (over) 0x30FFFFFF else 0x12FFFFFF)
            graphics.centeredText(font, t.label, tx + tw / 2, y + 12, -1)
            tx += tw + 4
        }
        button(graphics, sortX(), sort.label + " ▾", mouseX, mouseY)
        button(graphics, floorX(), (floor ?: "All") + " ▾", mouseX, mouseY)

        val list = all
        if (list == null) {
            graphics.centeredText(font, "Loading...", x + w / 2, y + h / 2, GREY)
        } else if (shown.isEmpty()) {
            graphics.centeredText(font, "No clears yet", x + w / 2, y + h / 2 - 6, GREY)
        } else {
            graphics.enableScissor(gridX, gridY, gridX + gridW, gridY + gridH)
            val c = cols
            val first = max(0, scroll / (CARD_H + GAP)) * c
            val last = min(shown.size, first + (gridH / (CARD_H + GAP) + 2) * c)
            for (i in first until last) {
                val cx = gridX + (i % c) * (CARD_W + GAP)
                val cy = gridY - scroll + (i / c) * (CARD_H + GAP)
                card(graphics, shown[i], cx, cy, mouseX, mouseY)
            }
            graphics.disableScissor()
            if (rowsH > gridH) {
                val barX = x + w - 6
                val thumbH = max(24, gridH * gridH / rowsH)
                val thumbY = gridY + (gridH - thumbH) * scroll / (rowsH - gridH)
                graphics.fill(barX, gridY, barX + 3, gridY + gridH, 0x18FFFFFF)
                graphics.fill(barX, thumbY, barX + 3, thumbY + thumbH, ACCENT)
            }
        }
        if (list != null && !ADR.enabled) graphics.centeredText(font, "New clears need ADR on", x + w / 2, y + h - 12, GREY)
        super.extractRenderState(graphics, mouseX, mouseY, a)
        open?.let { m ->
            val labels = m.labels()
            val top = winY + 25
            graphics.fill(m.x() - 1, top - 1, m.x() + BUTTON_W + 1, top + labels.size * ROW + 1, 0xFF3A3A44.toInt())
            graphics.fill(m.x(), top, m.x() + BUTTON_W, top + labels.size * ROW, 0xF0181820.toInt())
            for ((i, label) in labels.withIndex()) {
                val ry = top + i * ROW
                val over = mouseX in m.x() until m.x() + BUTTON_W && mouseY in ry until ry + ROW
                if (over || i == m.selected()) graphics.fill(m.x(), ry, m.x() + BUTTON_W, ry + ROW, if (over) 0x30FFFFFF else ACCENT_DIM)
                graphics.centeredText(font, label, m.x() + BUTTON_W / 2, ry + 3, -1)
            }
        }
    }

    private enum class Menu { FLOOR, SORT }
    private var open: Menu? = null

    private fun Menu.x() = if (this == Menu.FLOOR) floorX() else sortX()
    private fun Menu.labels(): List<String> = if (this == Menu.FLOOR) listOf("All") + floors else Sort.entries.map { it.label }
    private fun Menu.selected(): Int = if (this == Menu.FLOOR) floor?.let { floors.indexOf(it) + 1 } ?: 0 else sort.ordinal
    private fun Menu.pick(i: Int) {
        if (this == Menu.FLOOR) floor = if (i == 0) null else floors[i - 1] else sort = Sort.entries[i]
        fill()
    }

    private fun card(g: GuiGraphicsExtractor, c: Clear, x: Int, y: Int, mouseX: Int, mouseY: Int) {
        val over = open == null && mouseX in x until x + CARD_W && mouseY in y until y + CARD_H && mouseY in gridY until gridY + gridH
        g.fill(x, y, x + CARD_W, y + CARD_H, if (over) 0x28FFFFFF else 0x10FFFFFF)
        maps[c.recording]?.draw(g, x + (CARD_W - MAP) / 2, y + 4, MAP)
        var line = time(c.timeMs)
        if (floor == null) line = "${c.floor} · $line"
        if (c.paul) line += " · Paul"
        g.centeredText(font, line, x + CARD_W / 2, y + MAP + 8, -1)
        if (c.heat.isNotEmpty()) g.text(font, "heat", x + CARD_W - 3 - font.width("heat"), y + 3, ACCENT)
        if (c.skipped.isNotEmpty()) {
            val text = "skipped " + c.skipped.joinToString(", ")
            val fit = if (font.width(text) <= CARD_W - 4) text else font.plainSubstrByWidth(text, CARD_W - 4 - font.width("...")) + "..."
            g.centeredText(font, fit, x + CARD_W / 2, y + MAP + 19, GREY)
        }
    }

    private fun sortX() = winX + winW - 10 - BUTTON_W
    private fun floorX() = sortX() - 4 - BUTTON_W

    private fun button(g: GuiGraphicsExtractor, bx: Int, label: String, mouseX: Int, mouseY: Int) {
        val over = mouseX in bx until bx + BUTTON_W && mouseY in winY + 8 until winY + 24
        g.fill(bx, winY + 8, bx + BUTTON_W, winY + 24, if (over) 0x30FFFFFF else 0x12FFFFFF)
        g.centeredText(font, label, bx + BUTTON_W / 2, winY + 12, -1)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val left = event.button() == InputConstants.MOUSE_BUTTON_LEFT
        val right = event.button() == InputConstants.MOUSE_BUTTON_RIGHT
        if (!left && !right) return super.mouseClicked(event, doubleClick)
        val mx = event.x().toInt(); val my = event.y().toInt()
        open?.let { m ->
            open = null
            val i = (my - (winY + 25)) / ROW
            if (mx in m.x() until m.x() + BUTTON_W && my >= winY + 25 && i in m.labels().indices) m.pick(i)
            if (mx in m.x() until m.x() + BUTTON_W && my in winY + 8 until winY + 24) return true
            if (mx !in floorX() until sortX() + BUTTON_W || my !in winY + 8 until winY + 24) return true
        }
        if (my in winY + 8 until winY + 24) {
            var tx = winX + 10
            for (t in Tab.entries) {
                val tw = font.width(t.label) + 16
                if (mx in tx until tx + tw) { tab = t; fill(); return true }
                tx += tw + 4
            }
            if (left && mx in sortX() until sortX() + BUTTON_W) { open = Menu.SORT; return true }
            if (left && mx in floorX() until floorX() + BUTTON_W) { open = Menu.FLOOR; return true }
        }
        if (left && mx in gridX until gridX + gridW && my in gridY until gridY + gridH) {
            val col = (mx - gridX) / (CARD_W + GAP)
            val row = (my - gridY + scroll) / (CARD_H + GAP)
            val inCard = (mx - gridX) % (CARD_W + GAP) < CARD_W && (my - gridY + scroll) % (CARD_H + GAP) < CARD_H
            if (col < cols && inCard) shown.getOrNull(row * cols + col)?.let { pick(it); return true }
        }
        return super.mouseClicked(event, doubleClick)
    }

    private fun pick(c: Clear) {
        if (c.heat.isEmpty()) { open(c); return }
        mc.gui.setScreen(ClearHeatScreen(this, c, all.orEmpty()) { open(it) })
    }

    private fun open(c: Clear) {
        // Links to runs run out, so one uploaded before is picked from the list.
        if (c.viewer != null) { ADR.openMine(); return }
        val file = ClearStore.runsDir.resolve(c.recording)
        if (!Files.exists(file)) { EngineerClient.msg("§cThis clear's replay isn't available."); return }
        if (!uploading.add(c.recording)) return
        EngineerClient.msg("§7Clear Gallery: uploading the run, it opens when it's up...")
        ADR.uploadNow(file) { id ->
            uploading.remove(c.recording)
            if (id == null) { EngineerClient.msg("§cClear Gallery: the upload didn't go through. /adr lists your runs."); return@uploadNow }
            if (id.isEmpty()) { ADR.openMine(); return@uploadNow }
            all = all?.map { if (it.recording == c.recording) it.copy(viewer = id) else it }
            fill()
            com.engineerclient.adr.OnlineLink.browse(ADR.runUrl(id))
        }
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontal: Double, vertical: Double): Boolean {
        scroll = (scroll - (vertical * 30).toInt()).coerceIn(0, max(0, rowsH - gridH))
        return true
    }

    override fun isPauseScreen() = false

    override fun onClose() { mc.gui.setScreen(previous) }

    private fun time(ms: Long): String {
        val s = ms / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }

    private companion object {
        const val MAP = 96
        const val CARD_W = 108
        const val CARD_H = MAP + 32
        const val GAP = 8
        const val BUTTON_W = 70
        const val ROW = 14
        const val ACCENT = 0xFF55AAFF.toInt()
        const val ACCENT_DIM = 0x6455AAFF
        const val GREY = 0xFFA0A0A0.toInt()
    }
}
