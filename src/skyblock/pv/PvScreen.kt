package com.engineerclient.skyblock.pv

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.features.impl.render.ClickGUIModule
import com.mojang.blaze3d.platform.InputConstants
import kotlinx.coroutines.launch
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.network.chat.Component
import kotlin.math.max
import kotlin.math.min

class PvScreen(private val name: String) : Screen(Component.literal("Profile Viewer")) {
    private data class Key(
        val tab: Tab, val sub: Sub, val page: Int, val profile: Int, val scroll: Int,
        val gen: Int, val skills: Boolean, val w: Int, val h: Int,
    )

    private var player: PvPlayer? = null
    private var error: String? = null
    private var started = false
    private var t0 = 0L
    private var fetchMs = 0L
    private var logged = false
    private var skills: Map<String, IntArray>? = null
    private val items = HashMap<Int, PvItems>()

    private var profile = 0
    private var tab = Tab.OVERVIEW
    private var sub = Sub.INV
    private var page = 0
    private var scroll = 0
    private var maxScroll = 0
    private var gen = 0
    private var key: Key? = null
    private var full: Key? = null
    private var ops: List<Op> = emptyList()

    private val winW get() = min(430, width - 20)
    private val winH get() = min(260, height - 20)
    private val winX get() = (width - winW) / 2
    private val winY get() = (height - winH) / 2
    private val cx get() = winX + TAB_W + 8
    private val cy get() = winY + 24
    private val cw get() = winW - TAB_W - 8 - SIDE - 8
    private val ch get() = winH - 28

    override fun init() {
        if (started) return
        started = true
        t0 = System.nanoTime()
        PvSource.load(name) { r ->
            fetchMs = (System.nanoTime() - t0) / 1_000_000
            r.onSuccess { player = it }.onFailure { error = it.message ?: "Couldn't load profile" }
        }
        AdmMod.scope.launch {
            val t = Skills.tables()
            mc.execute { skills = t }
        }
    }

    private fun itemsFor(i: Int, p: PvProfile): PvItems = items.getOrPut(i) {
        PvSource.items(p).also {
            it.onReady = { mc.execute { gen++ } }
            it.onDecoded = if (ClickGUIModule.pvTiming) { k, ms -> AdmMod.logger.info("pv $name: decode $k ${ms}ms") } else { _, _ -> }
        }
    }

    private fun refresh(pl: PvPlayer) {
        val p = pl.profiles[profile]
        val it = itemsFor(profile, p)
        val base = Key(tab, sub, page, profile, 0, gen, skills != null, cw, ch)
        if (base != full) {
            full = base
            maxScroll = if (tab == Tab.INVENTORIES) 0
                else max(0, bottom(PvLayout.build(tab, sub, page, p, it, skills, 0, cw, Int.MAX_VALUE / 2)) - ch)
            scroll = min(scroll, maxScroll)
        }
        val k = base.copy(scroll = scroll)
        if (k != key) {
            key = k
            ops = PvLayout.build(tab, sub, page, p, it, skills, scroll, cw, ch)
        }
    }

    private fun bottom(list: List<Op>) = list.maxOfOrNull {
        when (it) { is Op.Text -> it.y + 9; is Op.Item -> it.y + 16; is Op.Rect -> it.y + it.h }
    } ?: 0

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        val x = winX; val y = winY; val w = winW; val h = winH
        graphics.fill(x, y, x + w, y + h, 0xE0101014.toInt())
        graphics.text(font, font.plainSubstrByWidth(player?.name ?: name, TAB_W), x + 6, y + 8, -1)
        graphics.fill(x + w - SIDE - 4, cy, x + w - 4, y + h - 4, 0x18FFFFFF)

        val pl = player
        if (pl == null) {
            val msg = error
            if (msg == null) graphics.centeredText(font, "Loading...", x + w / 2, y + h / 2, GREY)
            else graphics.centeredText(font, font.plainSubstrByWidth(msg, w - 16), x + w / 2, y + h / 2, RED)
            super.extractRenderState(graphics, mouseX, mouseY, a)
            return
        }

        for ((i, t) in Tab.entries.withIndex()) {
            val ty = cy + i * 16
            val over = mouseX in x + 4 until x + 4 + TAB_W && mouseY in ty until ty + 14
            graphics.fill(x + 4, ty, x + 4 + TAB_W, ty + 14, if (t == tab) PvLayout.SELECTED else if (over) 0x30FFFFFF else 0x12FFFFFF)
            graphics.text(font, t.label, x + 8, ty + 3, -1)
        }
        var bx = cx
        for ((i, p) in pl.profiles.withIndex()) {
            val bw = font.width(p.cuteName) + 8
            graphics.fill(bx, y + 5, bx + bw, y + 19, if (i == profile) PvLayout.SELECTED else 0x12FFFFFF)
            graphics.text(font, p.cuteName, bx + 4, y + 8, -1)
            bx += bw + 3
        }

        refresh(pl)
        graphics.enableScissor(cx, cy, cx + cw, cy + ch)
        for (op in ops) when (op) {
            is Op.Rect -> graphics.fill(cx + op.x, cy + op.y, cx + op.x + op.w, cy + op.y + op.h, op.color)
            is Op.Text -> graphics.text(font, op.s, cx + op.x, cy + op.y, op.color)
            is Op.Item -> if (!op.stack.isEmpty) {
                graphics.item(op.stack, cx + op.x, cy + op.y)
                graphics.itemDecorations(font, op.stack, cx + op.x, cy + op.y)
            }
        }
        graphics.disableScissor()
        if (!logged) {
            logged = true
            if (ClickGUIModule.pvTiming) AdmMod.logger.info("pv $name: fetch+parse ${fetchMs}ms, first frame ${(System.nanoTime() - t0) / 1_000_000}ms")
        }
        super.extractRenderState(graphics, mouseX, mouseY, a)

        if (mouseX in cx until cx + cw && mouseY in cy until cy + ch) {
            val mx = mouseX - cx; val my = mouseY - cy
            for (op in ops) if (op is Op.Item && !op.stack.isEmpty && mx in op.x until op.x + 16 && my in op.y until op.y + 16) {
                graphics.setTooltipForNextFrame(font, op.stack, mouseX, mouseY)
                break
            }
        }
    }

    override fun mouseClicked(event: MouseButtonEvent, doubleClick: Boolean): Boolean {
        val pl = player
        if (pl == null || event.button() != InputConstants.MOUSE_BUTTON_LEFT) return super.mouseClicked(event, doubleClick)
        val mx = event.x().toInt(); val my = event.y().toInt()
        if (mx in winX + 4 until winX + 4 + TAB_W) {
            val i = (my - cy) / 16
            if (my >= cy && (my - cy) % 16 < 14 && i in Tab.entries.indices) { tab = Tab.entries[i]; scroll = 0; return true }
        }
        if (my in winY + 5 until winY + 19) {
            var bx = cx
            for (i in pl.profiles.indices) {
                val bw = font.width(pl.profiles[i].cuteName) + 8
                if (mx in bx until bx + bw) { profile = i; page = 0; scroll = 0; return true }
                bx += bw + 3
            }
        }
        if (tab == Tab.INVENTORIES && mx in cx until cx + cw && my in cy until cy + ch) {
            PvLayout.subAt(mx - cx, my - cy)?.let { sub = it; page = 0; return true }
            val d = PvLayout.arrowAt(mx - cx, my - cy)
            if (d != 0) {
                val p = pl.profiles[profile]
                page = (page + d).coerceIn(0, PvLayout.pages(sub, p.member, itemsFor(profile, p)) - 1)
                return true
            }
        }
        return super.mouseClicked(event, doubleClick)
    }

    override fun mouseScrolled(mouseX: Double, mouseY: Double, horizontal: Double, vertical: Double): Boolean {
        scroll = (scroll - (vertical * 18).toInt()).coerceIn(0, maxScroll)
        return true
    }

    override fun removed() {
        for (it in items.values) { it.onReady = {}; it.onDecoded = { _, _ -> } }
    }

    override fun isPauseScreen() = false

    private companion object {
        const val TAB_W = 66
        const val SIDE = 120
        const val GREY = 0xFFA0A0A0.toInt()
        const val RED = 0xFFFF5555.toInt()
    }
}
