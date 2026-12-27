package com.engineerclient.visual

import adm.ec.AdmMod.mc
import adm.ec.features.ModuleManager
import adm.kit.menu.MenuHost
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.EditBox
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.sounds.SoundEvent
import net.minecraft.sounds.SoundEvents
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Native EngineerClient per-sound Audio Mixer using the active MenuHost theme.
 */
class SoundManagerScreen(private val previous: Screen?) : Screen(Component.literal("Audio Mixer")) {
    internal enum class Filter(val label: String) {
        ALL("All"),
        HEARD("Heard"),
        EDITED("Edited"),
        BLOCKS("Blocks"),
        MOBS("Mobs"),
        WORLD("World"),
        ITEMS("Items"),
        UI_OTHER("UI & Other"),
    }

    private class SoundRow(val id: String, val path: String, val title: String, val filter: Filter, val event: SoundEvent) {
        val searchBlob = "$id $title".lowercase()
        var cachedW = -1
        var cachedTitle = title
    }

    private val visible = ArrayList<SoundRow>()
    private var activeFilter = Filter.ALL
    private var shownEpoch = -1L
    private var scrollPx = 0
    private var activeDrag: SoundRow? = null
    private lateinit var searchBox: EditBox

    private var chipBounds = ArrayList<Triple<Filter, Int, Int>>() // filter, x1, x2
    private var batchX1 = 0
    private var batchX2 = 0
    private var batchY1 = 0
    private var batchY2 = 0
    private var doneX1 = 0
    private var doneX2 = 0
    private var doneY1 = 0
    private var doneY2 = 0

    private val panelW get() = min(620, width - 32).coerceAtLeast(360)
    private val panelH get() = min(340, height - 32).coerceAtLeast(220)
    private val panelX get() = (width - panelW) / 2
    private val panelY get() = (height - panelH) / 2

    private val chipBarY get() = panelY + HEADER_H
    private val listX get() = panelX + PAD
    private val listY get() = chipBarY + CHIP_BAR_H
    private val listW get() = panelW - PAD * 2 - 8
    private val listH get() = (panelH - HEADER_H - CHIP_BAR_H - FOOTER_H - 4).coerceAtLeast(ROW_H)

    private val testX2 get() = listX + listW - 4
    private val testX1 get() = testX2 - TEST_W
    private val pctRight get() = testX1 - 6
    private val sliderX2 get() = pctRight - PCT_W - 4
    private val sliderX1 get() = sliderX2 - SLIDER_W
    private val muteX2 get() = sliderX1 - 6
    private val muteX1 get() = muteX2 - MUTE_SIZE

    override fun init() {
        val doneW = 44
        val searchW = min(160, (panelW / 3).coerceAtLeast(100))
        val sx = panelX + panelW - PAD - doneW - 6 - searchW
        val sy = panelY + (HEADER_H - 16) / 2
        searchBox = EditBox(font, sx, sy, searchW, 16, Component.literal("Search"))
        searchBox.setHint(Component.literal("Filter sounds..."))
        searchBox.setResponder { rebuildList(resetScroll = true) }
        addRenderableWidget(searchBox)
        rebuildList(resetScroll = true)
    }

    private fun rebuildList(resetScroll: Boolean) {
        val q = if (::searchBox.isInitialized) searchBox.value.trim().lowercase() else ""
        visible.clear()
        val source: List<SoundRow> = when (activeFilter) {
            Filter.ALL -> catalog
            Filter.HEARD -> {
                shownEpoch = Sounds.historyEpoch
                Sounds.recentIdentifiers().mapNotNull { byId[it.toString()] }
            }
            Filter.EDITED -> catalog.filter { Sounds.hasCustomGain(it.id) }
            else -> catalog.filter { it.filter == activeFilter }
        }
        for (row in source) {
            if (q.isEmpty() || row.searchBlob.contains(q)) visible.add(row)
        }
        if (resetScroll) scrollPx = 0
        clampScroll()
    }

    private fun clampScroll() {
        val maxScroll = max(0, visible.size * ROW_H - listH)
        scrollPx = scrollPx.coerceIn(0, maxScroll)
    }

    private fun allVisibleMuted(): Boolean =
        visible.isNotEmpty() && visible.all { Sounds.gainFor(it.id) <= 0.005f }

    private fun shouldBatchReset(): Boolean = activeFilter == Filter.EDITED || allVisibleMuted()

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        if (activeFilter == Filter.HEARD && shownEpoch != Sounds.historyEpoch) rebuildList(resetScroll = false)

        val th = MenuHost.theme
        val px = panelX
        val py = panelY
        val pw = panelW
        val ph = panelH

        // Backdrop & panel frame
        graphics.fill(0, 0, width, height, th.shade)
        graphics.fill(px, py, px + pw, py + ph, th.bg)
        graphics.fill(px, py, px + pw, py + HEADER_H, th.header)
        graphics.fill(px, py + ph - FOOTER_H, px + pw, py + ph, th.header)
        border(graphics, px, py, px + pw, py + ph, th.border)
        graphics.fill(px + 1, py + HEADER_H - 1, px + pw - 1, py + HEADER_H, th.border)
        graphics.fill(px + 1, py + ph - FOOTER_H, px + pw - 1, py + ph - FOOTER_H + 1, th.border)

        // Header: title + edited count + Done button (search EditBox drawn via super)
        val titleTxt = "Audio Mixer"
        val titleY = py + (HEADER_H - font.lineHeight) / 2
        graphics.text(font, titleTxt, px + PAD, titleY, th.text)
        val countTxt = "${Sounds.customGainCount()} edited"
        val countX = px + PAD + font.width(titleTxt) + 8
        graphics.text(font, countTxt, countX, titleY, if (Sounds.customGainCount() > 0) th.accent else th.dim)

        val doneW = 44
        doneX2 = px + pw - PAD
        doneX1 = doneX2 - doneW
        doneY1 = py + (HEADER_H - 16) / 2
        doneY2 = doneY1 + 16
        val doneHover = inRect(mouseX, mouseY, doneX1, doneY1, doneX2, doneY2)
        graphics.fill(doneX1, doneY1, doneX2, doneY2, if (doneHover) th.surfaceOn else th.surface)
        border(graphics, doneX1, doneY1, doneX2, doneY2, th.border)
        graphics.centeredText(font, "Done", (doneX1 + doneX2) / 2, doneY1 + 4, th.text)

        // Filter chip bar
        val cby = chipBarY
        graphics.fill(px + 1, cby, px + pw - 1, cby + CHIP_BAR_H, th.header)
        graphics.fill(px + 1, cby + CHIP_BAR_H - 1, px + pw - 1, cby + CHIP_BAR_H, th.border)

        val batchLabel = if (shouldBatchReset()) "Reset View" else "Mute View"
        val batchW = font.width(batchLabel) + 12
        batchX2 = px + pw - PAD
        batchX1 = batchX2 - batchW
        batchY1 = cby + 4
        batchY2 = cby + CHIP_BAR_H - 5
        val batchHover = inRect(mouseX, mouseY, batchX1, batchY1, batchX2, batchY2)
        graphics.fill(batchX1, batchY1, batchX2, batchY2, if (batchHover) th.surfaceOn else th.surface)
        border(graphics, batchX1, batchY1, batchX2, batchY2, if (batchHover) th.accent else th.border)
        graphics.centeredText(font, batchLabel, (batchX1 + batchX2) / 2, batchY1 + 3, if (batchHover) th.text else th.muted)

        chipBounds.clear()
        var cx = px + PAD
        val cy1 = cby + 4
        val cy2 = cby + CHIP_BAR_H - 5
        for (f in Filter.entries) {
            val cw = font.width(f.label) + 10
            if (cx + cw > batchX1 - 6) break
            val selected = f == activeFilter
            val hovered = inRect(mouseX, mouseY, cx, cy1, cx + cw, cy2)
            val fill = when {
                selected -> th.surfaceOn
                hovered -> th.hover
                else -> th.surface
            }
            graphics.fill(cx, cy1, cx + cw, cy2, fill)
            border(graphics, cx, cy1, cx + cw, cy2, if (selected) th.accent else th.border)
            graphics.centeredText(font, f.label, cx + cw / 2, cy1 + 3, if (selected) th.text else th.muted)
            chipBounds.add(Triple(f, cx, cx + cw))
            cx += cw + 3
        }

        // Scrollable mixer list
        val lx = listX
        val ly = listY
        val lw = listW
        val lh = listH
        clampScroll()
        graphics.enableScissor(lx, ly, lx + lw, ly + lh)
        if (visible.isEmpty()) {
            val emptyTxt = if (activeFilter == Filter.HEARD) "No sounds captured yet." else "No matching sounds."
            graphics.centeredText(font, emptyTxt, lx + lw / 2, ly + lh / 2 - font.lineHeight / 2, th.dim)
        } else {
            val firstIdx = max(0, scrollPx / ROW_H)
            val endIdx = min(visible.size, firstIdx + lh / ROW_H + 2)
            for (i in firstIdx until endIdx) {
                val ry = ly - scrollPx + i * ROW_H
                drawRow(graphics, visible[i], i, lx, ry, lw, mouseX, mouseY)
            }
        }
        graphics.disableScissor()

        // Scrollbar
        val totalH = visible.size * ROW_H
        if (totalH > lh) {
            val barX = px + pw - PAD - 4
            val thumbH = max(22, lh * lh / totalH)
            val thumbY = ly + (lh - thumbH) * scrollPx / (totalH - lh)
            graphics.fill(barX, ly + 1, barX + 4, ly + lh - 1, th.header)
            graphics.fill(barX, thumbY, barX + 4, thumbY + thumbH, th.accent)
        }

        // Footer
        val balState = if (Sounds.isBalanceEnabled()) "ON" else "OFF"
        val footerTxt = "Drag 0-200%  •  Right-click row to reset  •  Balance Sounds: $balState"
        graphics.text(font, footerTxt, px + PAD, py + ph - FOOTER_H + (FOOTER_H - font.lineHeight) / 2, th.muted)

        super.extractRenderState(graphics, mouseX, mouseY, a)
    }

    private fun drawRow(
        graphics: GuiGraphicsExtractor,
        row: SoundRow,
        index: Int,
        lx: Int,
        ry: Int,
        lw: Int,
        mouseX: Int,
        mouseY: Int,
    ) {
        val th = MenuHost.theme
        if (activeDrag === row) applyDrag(row, mouseX)

        val gain = Sounds.gainFor(row.id)
        val muted = gain <= 0.005f
        val edited = Sounds.hasCustomGain(row.id)
        val hovered = inRect(mouseX, mouseY, lx, ry, lx + lw, ry + ROW_H)

        if (index % 2 == 1) graphics.fill(lx, ry, lx + lw, ry + ROW_H, 0x10FFFFFF)
        if (hovered) graphics.fill(lx, ry, lx + lw, ry + ROW_H, th.hover)
        if (edited) graphics.fill(lx, ry + 2, lx + 2, ry + ROW_H - 2, if (muted) MUTED_COLOR else th.accent)

        // Title
        val textRoom = (muteX1 - (lx + 6) - 6).coerceAtLeast(40)
        val textCol = if (muted) th.dim else if (edited) th.text else th.muted
        graphics.text(font, fittedTitle(row, textRoom), lx + 6, ry + (ROW_H - font.lineHeight) / 2, textCol)

        // Mute toggle box ("M")
        val my1 = ry + (ROW_H - MUTE_SIZE) / 2
        val my2 = my1 + MUTE_SIZE
        val mHover = inRect(mouseX, mouseY, muteX1, my1, muteX2, my2)
        val mFill = when {
            muted -> MUTED_BG
            mHover -> th.surfaceOn
            else -> th.surface
        }
        graphics.fill(muteX1, my1, muteX2, my2, mFill)
        border(graphics, muteX1, my1, muteX2, my2, if (muted) MUTED_COLOR else th.border)
        graphics.centeredText(font, "M", (muteX1 + muteX2) / 2, my1 + 3, if (muted) MUTED_COLOR else th.muted)

        // Horizontal gain slider (0%..200%, tick at 100%)
        val sy = ry + (ROW_H - SLIDER_H) / 2
        val frac = (gain / 2f).coerceIn(0f, 1f)
        val fillX = sliderX1 + (SLIDER_W * frac).roundToInt()
        val midX = sliderX1 + SLIDER_W / 2
        graphics.fill(sliderX1, sy, sliderX2, sy + SLIDER_H, th.header)
        graphics.fill(sliderX1, sy, fillX, sy + SLIDER_H, if (muted) MUTED_COLOR else th.accent)
        graphics.fill(midX, sy - 1, midX + 1, sy + SLIDER_H + 1, th.border)
        graphics.fill(fillX - 2, sy - 2, fillX + 2, sy + SLIDER_H + 2, th.text)

        // Percentage readout
        val pct = (gain * 100f).roundToInt()
        val pctStr = "$pct%"
        val pctCol = when {
            muted -> MUTED_COLOR
            edited -> th.accent
            else -> th.muted
        }
        graphics.text(font, pctStr, pctRight - font.width(pctStr), ry + (ROW_H - font.lineHeight) / 2, pctCol)

        // Test button
        val ty1 = ry + (ROW_H - 14) / 2
        val ty2 = ty1 + 14
        val tHover = inRect(mouseX, mouseY, testX1, ty1, testX2, ty2)
        graphics.fill(testX1, ty1, testX2, ty2, if (tHover) th.surfaceOn else th.surface)
        border(graphics, testX1, ty1, testX2, ty2, if (tHover) th.accent else th.border)
        graphics.centeredText(font, "Test", (testX1 + testX2) / 2, ty1 + 3, th.text)
    }

    private fun fittedTitle(row: SoundRow, room: Int): String {
        if (row.cachedW != room) {
            row.cachedW = room
            row.cachedTitle = if (font.width(row.title) <= room) row.title
            else font.plainSubstrByWidth(row.title, max(0, room - font.width(".."))) + ".."
        }
        return row.cachedTitle
    }

    private fun applyDrag(row: SoundRow, mouseX: Int) {
        val frac = ((mouseX - sliderX1).toFloat() / SLIDER_W).coerceIn(0f, 1f)
        Sounds.setGain(row.id, frac * 2f)
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val mx = event.x().toInt()
        val my = event.y().toInt()
        val btn = event.button()

        if (btn == InputConstants.MOUSE_BUTTON_LEFT) {
            if (inRect(mx, my, doneX1, doneY1, doneX2, doneY2)) {
                clickUi()
                onClose()
                return true
            }
            if (inRect(mx, my, batchX1, batchY1, batchX2, batchY2)) {
                val reset = shouldBatchReset()
                for (row in visible) {
                    if (reset) Sounds.resetGain(row.id) else Sounds.setGain(row.id, 0f)
                }
                if (activeFilter == Filter.EDITED) rebuildList(resetScroll = false)
                clickUi()
                return true
            }
            val cy1 = chipBarY + 4
            val cy2 = chipBarY + CHIP_BAR_H - 5
            if (my in cy1 until cy2) {
                for ((filter, x1, x2) in chipBounds) {
                    if (mx in x1 until x2) {
                        if (activeFilter != filter) {
                            activeFilter = filter
                            rebuildList(resetScroll = true)
                            clickUi()
                        }
                        return true
                    }
                }
            }
        }

        if (inRect(mx, my, listX, listY, listX + listW, listY + listH)) {
            val idx = (my - listY + scrollPx) / ROW_H
            val row = visible.getOrNull(idx)
            if (row != null) {
                if (btn == InputConstants.MOUSE_BUTTON_RIGHT) {
                    Sounds.resetGain(row.id)
                    if (activeFilter == Filter.EDITED) rebuildList(resetScroll = false)
                    clickUi()
                    return true
                }
                if (btn == InputConstants.MOUSE_BUTTON_LEFT) {
                    if (mx in muteX1 until muteX2) {
                        val muted = Sounds.gainFor(row.id) <= 0.005f
                        if (muted) Sounds.resetGain(row.id) else Sounds.setGain(row.id, 0f)
                        if (activeFilter == Filter.EDITED) rebuildList(resetScroll = false)
                        clickUi()
                        return true
                    }
                    if (mx in (sliderX1 - 4)..(sliderX2 + 4)) {
                        activeDrag = row
                        applyDrag(row, mx)
                        return true
                    }
                    if (mx in testX1 until testX2) {
                        Sounds.audition(row.event, row.id)
                        return true
                    }
                }
            }
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseReleased(event: MouseButtonEvent): Boolean {
        if (activeDrag != null) {
            activeDrag = null
            if (activeFilter == Filter.EDITED) rebuildList(resetScroll = false)
        }
        return super.mouseReleased(event)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontal: Double, vertical: Double): Boolean {
        scrollPx -= (vertical * ROW_H * 3).toInt()
        clampScroll()
        return true
    }

    override fun isPauseScreen() = false

    override fun onClose() {
        ModuleManager.saveConfigurations()
        mc.gui.setScreen(previous)
    }

    private fun clickUi() = Sounds.audition(SoundEvents.UI_BUTTON_CLICK.value(), "minecraft:ui.button.click")

    private fun border(g: GuiGraphicsExtractor, x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) {
        g.fill(x1, y1, x2, y1 + 1, colour)
        g.fill(x1, y2 - 1, x2, y2, colour)
        g.fill(x1, y1 + 1, x1 + 1, y2 - 1, colour)
        g.fill(x2 - 1, y1 + 1, x2, y2 - 1, colour)
    }

    private fun inRect(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2

    companion object {
        private const val HEADER_H = 30
        private const val CHIP_BAR_H = 24
        private const val FOOTER_H = 20
        private const val PAD = 10
        private const val ROW_H = 22
        private const val SLIDER_W = 120
        private const val SLIDER_H = 6
        private const val MUTE_SIZE = 14
        private const val PCT_W = 30
        private const val TEST_W = 34
        private const val MUTED_COLOR = 0xFFEF4444.toInt()
        private const val MUTED_BG = 0x44EF4444

        private val CATEGORY_PREFIXES = arrayOf(
            "block.", "entity.", "item.", "ambient.", "music_disc.", "music.", "weather.", "ui.", "enchant.",
        )

        private val catalog: List<SoundRow> by lazy {
            BuiltInRegistries.SOUND_EVENT.entrySet().map { (key, event) ->
                val id = key.identifier().toString()
                val path = id.removePrefix("minecraft:")
                SoundRow(id, path, formatSoundName(path), classifyFilter(path), event)
            }.sortedBy { it.title }
        }

        private val byId: Map<String, SoundRow> by lazy { catalog.associateBy { it.id } }

        internal fun classifyFilter(path: String): Filter = when {
            path.startsWith("block.") -> Filter.BLOCKS
            path.startsWith("entity.") -> Filter.MOBS
            path.startsWith("ambient.") || path.startsWith("music.") ||
                path.startsWith("music_disc.") || path.startsWith("weather.") -> Filter.WORLD
            path.startsWith("item.") || path.startsWith("enchant.") -> Filter.ITEMS
            else -> Filter.UI_OTHER
        }

        internal fun formatSoundName(path: String): String {
            var trimmed = path
            for (prefix in CATEGORY_PREFIXES) {
                if (trimmed.startsWith(prefix)) {
                    trimmed = trimmed.substring(prefix.length)
                    break
                }
            }
            return trimmed.split('.')
                .filter { it.isNotEmpty() }
                .joinToString(" — ") { seg ->
                    seg.split('_')
                        .filter { it.isNotEmpty() }
                        .joinToString(" ") { word ->
                            word.replaceFirstChar { ch -> ch.uppercaseChar() }
                        }
                }
        }
    }
}
