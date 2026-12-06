package com.engineerclient.skyblock.pv

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.features.impl.render.ClickGUIModule
import com.mojang.blaze3d.platform.InputConstants
import kotlinx.coroutines.launch
import com.adm.clickgui.GuiTheme
import com.adm.clickgui.hoverTint
import com.adm.utils.render.Corners
import com.adm.utils.render.roundedRect
import com.adm.utils.render.roundedShadow
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.input.MouseButtonEvent
import net.minecraft.core.component.DataComponents
import net.minecraft.network.chat.Component
import net.minecraft.world.item.ItemStack
import net.minecraft.world.item.Items
import net.minecraft.world.item.component.ResolvableProfile
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

class PvScreen(private val name: String) : Screen(Component.literal("Profile Viewer")) {
    private data class Key(
        val tab: Tab, val sub: Sub, val page: Int, val profile: Int, val scroll: Int,
        val gen: Int, val skills: Boolean, val w: Int, val h: Int, val accent: Int,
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
    private var tab = Tab.entries[0]
    private var sub = Sub.INV
    private var page = 0
    private var scroll = 0
    private var maxScroll = 0
    private var gen = 0
    private var key: Key? = null
    private var full: Key? = null
    private var ops: List<Op> = emptyList()

    private var head: ItemStack = ItemStack.EMPTY
    private var headTried = false
    private var level = ""
    private var pillList: List<IntArray> = emptyList()
    private var pillLabels: List<String> = emptyList()
    private var pillKey = -1L
    private val tabIcons by lazy { Tab.entries.map { it.icon.defaultInstance } }

    private val winW get() = min(480, width - 20)
    private val winH get() = min(290, height - 20)
    private val winX get() = (width - winW) / 2
    private val winY get() = (height - winH) / 2
    private val cx get() = winX + PvChrome.SIDE_W + 8
    private val cy get() = winY + 26
    private val cw get() = max(0, winW - PvChrome.SIDE_W - PvChrome.RIGHT_W - 16)
    private val ch get() = max(0, winH - 32)

    private fun sync(pl: PvPlayer) {
        if (head.isEmpty && !headTried) {
            headTried = true
            val id = pl.uuid.replaceFirst(UUID_FORMAT, "$1-$2-$3-$4-$5")
            runCatching { UUID.fromString(id) }.getOrNull()?.let {
                head = ItemStack(Items.PLAYER_HEAD).also { s -> s.set(DataComponents.PROFILE, ResolvableProfile.createUnresolved(it)) }
            }
        }
        val k = profile.toLong() or (cw.toLong() shl 8) or (pl.profiles.size.toLong() shl 40)
        if (k != pillKey) {
            pillKey = k
            level = "§7SB Level §b${pl.profiles[profile].member.sbXp / 100}"
            pillList = PvChrome.pills(pl.profiles, profile, cw, font::width)
            pillLabels = pillList.map { PvChrome.pillLabel(pl.profiles[it[0]]) }
        }
    }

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
        val base = Key(tab, sub, page, profile, 0, gen, skills != null, cw, ch, ClickGUIModule.clickGUIColor.rgba)
        if (base != full) {
            full = base
            maxScroll = if (tab == Tab.INVENTORIES) 0
                else max(0, bottom(PvLayout.build(tab, sub, page, p, it, skills, 0, cw, Int.MAX_VALUE / 2, base.accent, font::width)) - ch)
            scroll = min(scroll, maxScroll)
        }
        val k = base.copy(scroll = scroll)
        if (k != key) {
            key = k
            ops = PvLayout.build(tab, sub, page, p, it, skills, scroll, cw, ch, base.accent, font::width)
        }
    }

    private fun bottom(list: List<Op>) = list.maxOfOrNull {
        when (it) { is Op.Text -> it.y + ceil(9 * it.scale).toInt(); is Op.Item -> it.y + 16; is Op.Rect -> it.y + it.h; is Op.Round -> it.y + it.h }
    } ?: 0

    override fun extractRenderState(graphics: GuiGraphicsExtractor, mouseX: Int, mouseY: Int, a: Float) {
        val x = winX; val y = winY; val w = winW; val h = winH
        val accent = ClickGUIModule.clickGUIColor.rgba
        graphics.roundedShadow(x, y, x + w, y + h, GuiTheme.shadow.rgba, GuiTheme.PANEL_BLUR, ALL)
        graphics.roundedRect(x, y, x + w, y + h, PvTheme.bg, ALL)
        graphics.roundedRect(x, y, x + PvChrome.SIDE_W, y + h, PvTheme.SIDE, LEFT)
        graphics.roundedRect(x + w - PvChrome.RIGHT_W, y, x + w, y + h, PvTheme.SIDE, RIGHT)
        graphics.text(font, font.plainSubstrByWidth(player?.name ?: name, PvChrome.SIDE_W - 30), x + 26, y + 8, -1)

        val pl = player
        if (pl == null) {
            val msg = error
            if (msg == null) graphics.centeredText(font, "Loading...", x + w / 2, y + h / 2, GREY)
            else graphics.centeredText(font, font.plainSubstrByWidth(msg, w - 16), x + w / 2, y + h / 2, RED)
            super.extractRenderState(graphics, mouseX, mouseY, a)
            return
        }
        sync(pl)
        if (!head.isEmpty) graphics.item(head, x + 6, y + 6)
        graphics.text(font, level, x + 26, y + 20, -1)

        val hover = PvChrome.tabAt(mouseX - x, mouseY - y, h)
        for ((i, t) in Tab.entries.withIndex()) {
            val ty = y + PvChrome.TABS_Y + i * (PvChrome.TAB_H + 2)
            if (ty + PvChrome.TAB_H > y + h) break
            val fill = if (t == tab) accent else if (t == hover) GuiTheme.surface.hoverTint(1f) else 0
            if (fill != 0) graphics.roundedRect(x + 4, ty, x + PvChrome.SIDE_W - 4, ty + PvChrome.TAB_H, fill, ALL)
            graphics.item(tabIcons[i], x + 8, ty + 1)
            graphics.text(font, t.label, x + 28, ty + 5, -1)
        }
        for ((n, p) in pillList.withIndex()) {
            val px = cx + p[1]
            val on = p[0] == profile
            graphics.roundedRect(px, y + 5, px + p[2], y + 19, if (on) (accent and 0x00FFFFFF) or (0x55 shl 24) else PvTheme.surface, ALL)
            graphics.text(font, pillLabels[n], px + 5, y + 8, -1)
        }

        refresh(pl)
        graphics.enableScissor(cx, cy, cx + cw, cy + ch)
        for (op in ops) when (op) {
            is Op.Rect -> graphics.fill(cx + op.x, cy + op.y, cx + op.x + op.w, cy + op.y + op.h, op.color)
            is Op.Round -> graphics.roundedRect(cx + op.x, cy + op.y, cx + op.x + op.w, cy + op.y + op.h, op.color, op.corners)
            is Op.Text -> if (op.scale == 1f) graphics.text(font, op.s, cx + op.x, cy + op.y, op.color) else {
                graphics.pose().pushMatrix()
                graphics.pose().translate((cx + op.x).toFloat(), (cy + op.y).toFloat())
                graphics.pose().scale(op.scale, op.scale)
                graphics.text(font, op.s, 0, 0, op.color)
                graphics.pose().popMatrix()
            }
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
        PvChrome.tabAt(mx - winX, my - winY, winH)?.let { tab = it; scroll = 0; return true }
        if (my in winY + 5 until winY + 19) {
            for (p in pillList) if (mx in cx + p[1] until cx + p[1] + p[2]) { profile = p[0]; page = 0; scroll = 0; return true }
        }
        if (tab == Tab.INVENTORIES && mx in cx until cx + cw && my in cy until cy + ch) {
            PvLayout.subAt(mx - cx, my - cy, font::width)?.let { sub = it; page = 0; return true }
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
        val ALL = Corners(PvTheme.RADIUS)
        val LEFT = Corners(PvTheme.RADIUS, 0f, 0f, PvTheme.RADIUS)
        val RIGHT = Corners(0f, PvTheme.RADIUS, PvTheme.RADIUS, 0f)
        val UUID_FORMAT = Regex("(.{8})(.{4})(.{4})(.{4})(.{12})")
        const val GREY = 0xFFA0A0A0.toInt()
        const val RED = 0xFFFF5555.toInt()
    }
}
