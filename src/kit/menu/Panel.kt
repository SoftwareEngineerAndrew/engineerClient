package adm.kit.menu

import adm.kit.Choice
import adm.kit.Colour
import adm.kit.Feature
import adm.kit.Num
import adm.kit.Setting
import adm.kit.Settings

object Panel : Menu {
    override val id = "panel"
    override val label = "Panel"

    private var tab = 0
    private var scrolled = 0
    private var openEntry: Layout.Entry? = null

    private const val TAB_W = 96
    private const val TAB_H = 16
    private const val PAD = 8
    private const val COLS = 3
    private const val CARD_H = 22
    private const val SUB_H = 18
    private const val GAP = 4
    private const val SWITCH_H = 16

    private var px = 0
    private var py = 0
    private var pw = 0
    private var ph = 0
    private var swX = 0
    private var swY = 0
    private var swW = 0
    private var hudX = 0
    private var hudW = 0
    private val cardW get() = (pw - TAB_W - PAD * 2 - GAP * (COLS - 1)) / COLS
    private val rows get() = (ph - PAD * 2 + GAP) / (CARD_H + GAP)

    override fun open() { openEntry = null }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        val tabs = MenuHost.tabs
        pw = minOf(w - 40, 500)
        ph = minOf(h - 32, maxOf(280, tabs.size * TAB_H + PAD * 2))
        px = (w - pw) / 2
        py = (h - ph) / 2
        c.fill(0, 0, w, h, th.shade)
        c.fill(px, py, px + TAB_W, py + ph, th.header)
        c.fill(px + TAB_W, py, px + pw, py + ph, th.bg)
        c.border(px, py, px + pw, py + ph, th.border)

        for ((n, t) in tabs.withIndex()) {
            val y = py + PAD + n * TAB_H
            if (n == tab) c.fill(px + 1, y, px + 3, y + TAB_H, th.accent)
            else if (inside(mx, my, px, y, px + TAB_W, y + TAB_H)) c.fill(px + 1, y, px + TAB_W, y + TAB_H, th.hover)
            c.text(t.name, px + PAD + 2, y + (TAB_H - c.line) / 2 + 1, if (n == tab) th.text else th.muted)
        }

        val focused = openEntry
        if (focused != null && focused.feature != null) {
            drawSubSettings(c, focused, mx, my)
        } else {
            val entries = tabs.getOrNull(tab)?.entries ?: return
            for ((n, e) in entries.withIndex()) {
                val (x, y) = card(n) ?: continue
                val f = e.feature
                val on = f?.enabled == true
                c.fill(x, y, x + cardW, y + CARD_H, if (on) th.surfaceOn else th.surface)
                if (on) c.fill(x, y, x + 2, y + CARD_H, th.accent)
                if (f != null && inside(mx, my, x, y, x + cardW, y + CARD_H)) c.fill(x, y, x + cardW, y + CARD_H, th.hover)
                c.text(fit(c, e.name, cardW - 14), x + 8, y + (CARD_H - c.line) / 2 + 1, if (f == null) th.dim else if (on) th.text else th.muted)
            }
        }

        val txt = "UI: $label"
        swW = c.width(txt) + 12
        swX = w - swW - 8
        swY = 6
        c.fill(swX, swY, swX + swW, swY + SWITCH_H, th.header)
        c.border(swX, swY, swX + swW, swY + SWITCH_H, th.border)
        if (inside(mx, my, swX, swY, swX + swW, swY + SWITCH_H)) c.fill(swX + 1, swY + 1, swX + swW - 1, swY + SWITCH_H - 1, th.hover)
        c.text(txt, swX + 6, swY + (SWITCH_H - c.line) / 2 + 1, th.muted)

        val htxt = "Edit HUD"
        hudW = c.width(htxt) + 12
        hudX = swX - hudW - 4
        c.fill(hudX, swY, hudX + hudW, swY + SWITCH_H, th.header)
        c.border(hudX, swY, hudX + hudW, swY + SWITCH_H, th.border)
        if (inside(mx, my, hudX, swY, hudX + hudW, swY + SWITCH_H)) c.fill(hudX + 1, swY + 1, hudX + hudW - 1, swY + SWITCH_H - 1, th.hover)
        c.text(htxt, hudX + 6, swY + (SWITCH_H - c.line) / 2 + 1, th.accent)
    }

    private fun drawSubSettings(c: Canvas, entry: Layout.Entry, mx: Int, my: Int) {
        val f = entry.feature ?: return
        val th = MenuHost.theme
        val rx = px + TAB_W + PAD
        val rw = pw - TAB_W - PAD * 2
        val hy = py + PAD
        c.fill(rx, hy, rx + rw, hy + CARD_H, th.surface)
        c.text("< ${entry.name}", rx + 8, hy + (CARD_H - c.line) / 2 + 1, th.text)
        var y = hy + CARD_H + GAP
        for (s in visibleSettings(f)) {
            c.fill(rx, y, rx + rw, y + SUB_H, th.surface)
            if (inside(mx, my, rx, y, rx + rw, y + SUB_H)) c.fill(rx, y, rx + rw, y + SUB_H, th.hover)
            if (s.default is Boolean) {
                val v = s.value as Boolean
                val bx = rx + 8
                val by = y + (SUB_H - 7) / 2
                c.border(bx, by, bx + 7, by + 7, if (v) th.accent else th.dim)
                if (v) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                c.text(s.label, bx + 12, y + (SUB_H - c.line) / 2 + 1, if (v) th.text else th.muted)
            } else {
                val v = s.value.toString()
                c.text(s.label, rx + 8, y + (SUB_H - c.line) / 2 + 1, th.muted)
                c.text(v, rx + rw - 8 - c.width(v), y + (SUB_H - c.line) / 2 + 1, th.accent)
            }
            y += SUB_H + 2
        }
        val ed = editorFor(f)
        if (ed != null) {
            c.fill(rx, y, rx + rw, y + SUB_H, th.surface)
            if (inside(mx, my, rx, y, rx + rw, y + SUB_H)) c.fill(rx, y, rx + rw, y + SUB_H, th.hover)
            c.text("Advanced", rx + 8, y + (SUB_H - c.line) / 2 + 1, th.accent)
            c.text(">", rx + rw - 8 - c.width(">"), y + (SUB_H - c.line) / 2 + 1, th.muted)
        }
    }

    private fun editorFor(f: Feature): Menu? {
        MenuHost.editors[f.id]?.let { return it }
        return if (f.settings.values.any { it is Num || it is Colour }) FeatureEditor(f) else null
    }

    private fun visibleSettings(f: Feature): List<Setting<*>> {
        val out = ArrayList<Setting<*>>()
        for (s in f.settings.values) {
            if (s.visible && (s.default is Boolean || s.options.isNotEmpty())) out += s
        }
        return out
    }

    private fun card(n: Int): Pair<Int, Int>? {
        val row = n / COLS - scrolled
        if (row !in 0 until rows) return null
        return px + TAB_W + PAD + n % COLS * (cardW + GAP) to py + PAD + row * (CARD_H + GAP)
    }

    private fun fit(c: Canvas, s: String, w: Int): String {
        if (c.width(s) <= w) return s
        var t = s
        while (t.isNotEmpty() && c.width("$t..") > w) t = t.dropLast(1)
        return "$t.."
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        if (inside(x, y, hudX, swY, hudX + hudW, swY + SWITCH_H)) {
            MenuHost.push(HudEditor)
            return
        }
        if (inside(x, y, swX, swY, swX + swW, swY + SWITCH_H)) {
            MenuHost.cycle()
            return
        }
        val tabs = MenuHost.tabs
        for (n in tabs.indices) {
            val ty = py + PAD + n * TAB_H
            if (inside(x, y, px, ty, px + TAB_W, ty + TAB_H)) {
                tab = n; scrolled = 0; openEntry = null
                return
            }
        }
        val focused = openEntry?.feature
        if (focused != null) {
            val rx = px + TAB_W + PAD
            val rw = pw - TAB_W - PAD * 2
            val hy = py + PAD
            if (inside(x, y, rx, hy, rx + rw, hy + CARD_H)) {
                openEntry = null
                return
            }
            var sy = hy + CARD_H + GAP
            for (s in visibleSettings(focused)) {
                if (inside(x, y, rx, sy, rx + rw, sy + SUB_H)) {
                    clickSetting(s, right)
                    return
                }
                sy += SUB_H + 2
            }
            val ed = editorFor(focused)
            if (ed != null && inside(x, y, rx, sy, rx + rw, sy + SUB_H)) {
                MenuHost.push(ed)
                return
            }
            if (right) openEntry = null
            return
        }
        val entries = tabs.getOrNull(tab)?.entries ?: return
        for ((n, e) in entries.withIndex()) {
            val (cx, cy) = card(n) ?: continue
            if (inside(x, y, cx, cy, cx + cardW, cy + CARD_H)) {
                val f = e.feature ?: return
                if (right && (visibleSettings(f).isNotEmpty() || editorFor(f) != null)) openEntry = e
                else f.enabled = !f.enabled
                return
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun clickSetting(s: Setting<*>, right: Boolean) {
        if (s.default is Boolean) {
            val b = s as Setting<Boolean>
            b.value = !b.value
        } else if (s is Choice) {
            s.step(if (right) -1 else 1)
        } else if (s.options.isNotEmpty()) {
            val c = s as Setting<String>
            val idx = s.options.indexOf(c.value).coerceAtLeast(0)
            val next = (idx + if (right) s.options.size - 1 else 1) % s.options.size
            c.value = s.options[next]
        }
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        val tabs = MenuHost.tabs
        val step = amount.toInt().coerceIn(-1, 1)
        if (x < px + TAB_W) {
            tab = (tab - step).coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
            scrolled = 0
            openEntry = null
            return
        }
        val entries = tabs.getOrNull(tab)?.entries?.size ?: return
        scrolled = (scrolled - step).coerceIn(0, maxOf(0, (entries + COLS - 1) / COLS - rows))
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
