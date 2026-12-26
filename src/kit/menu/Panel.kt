package adm.kit.menu

import adm.kit.Choice
import adm.kit.Colour
import adm.kit.Feature
import adm.kit.Num
import adm.kit.Setting
import adm.kit.Settings
import com.mojang.blaze3d.platform.InputConstants

object Panel : Menu {
    override val id = "panel"
    override val label = "Panel"

    private var tab = 0
    private var tabScroll = 0
    private var scrolled = 0
    private var subScroll = 0
    private var openEntry: Layout.Entry? = null
    private var query = ""
    private var searchFocused = false

    private const val TAB_W = 96
    private const val TAB_H = 16
    private const val PAD = 8
    private const val COLS = 3
    private const val CARD_H = 22
    private const val SUB_H = 18
    private const val SEARCH_H = 18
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
    private var sbx = 0
    private var sby = 0
    private var sbw = 0
    private val contentTop get() = py + PAD + (if (openEntry == null) SEARCH_H + GAP else 0)
    private val cardW get() = (pw - TAB_W - PAD * 2 - GAP * (COLS - 1)) / COLS
    private val rows get() = (py + ph - PAD - contentTop + GAP) / (CARD_H + GAP)

    override fun open() { openEntry = null; subScroll = 0; searchFocused = false }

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

        val tabTop = py + PAD
        val tabBot = py + ph - PAD
        val totalTabH = tabs.size * TAB_H
        val maxTabScroll = maxOf(0, totalTabH - (tabBot - tabTop))
        tabScroll = tabScroll.coerceIn(0, maxTabScroll)
        c.clip(px, tabTop, px + TAB_W, tabBot) {
            for ((n, t) in tabs.withIndex()) {
                val y = tabTop + n * TAB_H - tabScroll
                if (y + TAB_H <= tabTop || y >= tabBot) continue
                if (n == tab) c.fill(px + 1, y, px + 3, y + TAB_H, th.accent)
                else if (inside(mx, my, px, maxOf(y, tabTop), px + TAB_W, minOf(y + TAB_H, tabBot))) c.fill(px + 1, y, px + TAB_W, y + TAB_H, th.hover)
                c.text(t.name, px + PAD + 2, y + (TAB_H - c.line) / 2 + 1, if (n == tab) th.text else th.muted)
            }
        }

        val focused = openEntry
        if (focused != null && focused.feature != null) {
            drawSubSettings(c, focused, mx, my)
        } else {
            // Search bar at top of content area
            sbx = px + TAB_W + PAD
            sby = py + PAD
            sbw = pw - TAB_W - PAD * 2
            c.fill(sbx, sby, sbx + sbw, sby + SEARCH_H, th.header)
            c.border(sbx, sby, sbx + sbw, sby + SEARCH_H, if (searchFocused) th.accent else th.border)
            val shown = if (query.isEmpty()) "Search features & settings..." else query + (if (searchFocused && (System.currentTimeMillis() / 500L) % 2L == 0L) "_" else "")
            c.text(shown, sbx + 6, sby + (SEARCH_H - c.line) / 2 + 1, if (query.isEmpty()) th.dim else th.text)
            if (query.isNotEmpty()) {
                c.text("x", sbx + sbw - 10, sby + (SEARCH_H - c.line) / 2 + 1, th.muted)
            }

            val matches = searchMatches(tabs)
            if (matches.isEmpty() && query.isNotBlank()) {
                val empty = "No matches for \"$query\""
                c.text(empty, sbx + (sbw - c.width(empty)) / 2, contentTop + 20, th.dim)
            }
            for ((n, m) in matches.withIndex()) {
                val e = m.entry
                val (x, y) = card(n) ?: continue
                val f = e.feature
                val on = f?.enabled == true
                c.fill(x, y, x + cardW, y + CARD_H, if (on) th.surfaceOn else th.surface)
                if (on) c.fill(x, y, x + 2, y + CARD_H, th.accent)
                if (f != null && inside(mx, my, x, y, x + cardW, y + CARD_H)) c.fill(x, y, x + cardW, y + CARD_H, th.hover)
                val subHint = if (query.isNotBlank() && !m.nameMatched && m.matchedSettings.isNotEmpty()) {
                    m.matchedSettings.first()
                } else null
                if (subHint != null) {
                    c.text(fit(c, e.name, cardW - 14), x + 8, y + 2, if (on) th.text else th.muted)
                    c.text(fit(c, subHint, cardW - 14), x + 8, y + 11, th.accent)
                } else {
                    c.text(fit(c, e.name, cardW - 14), x + 8, y + (CARD_H - c.line) / 2 + 1, if (f == null) th.dim else if (on) th.text else th.muted)
                }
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
        val subs = visibleSettings(f)
        val ed = editorFor(f)
        val listTop = hy + CARD_H + GAP
        val listBot = py + ph - PAD
        val totalH = (subs.size + if (ed != null) 1 else 0) * (SUB_H + 2)
        subScroll = subScroll.coerceIn(0, maxOf(0, totalH - (listBot - listTop)))
        c.clip(rx, listTop, rx + rw, listBot) {
            var y = listTop - subScroll
            for (s in subs) {
                if (y + SUB_H > listTop && y < listBot) {
                    c.fill(rx, y, rx + rw, y + SUB_H, th.surface)
                    if (inside(mx, my, rx, maxOf(y, listTop), rx + rw, minOf(y + SUB_H, listBot))) c.fill(rx, y, rx + rw, y + SUB_H, th.hover)
                    if (s.default is Boolean) {
                        val v = s.value as Boolean
                        val bx = rx + 8
                        val by = y + (SUB_H - 7) / 2
                        c.border(bx, by, bx + 7, by + 7, if (v) th.accent else th.dim)
                        if (v) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                        c.text(s.label, bx + 12, y + (SUB_H - c.line) / 2 + 1, if (v) th.text else th.muted)
                    } else if (s is Colour) {
                        val hex = "#${s.write()}"
                        val sx = rx + rw - 20
                        val sy = y + (SUB_H - 12) / 2
                        c.text(s.label, rx + 8, y + (SUB_H - c.line) / 2 + 1, th.muted)
                        c.fill(sx, sy, sx + 12, sy + 12, s.value)
                        c.border(sx, sy, sx + 12, sy + 12, th.border)
                        c.text(hex, sx - c.width(hex) - 6, y + (SUB_H - c.line) / 2 + 1, th.accent)
                    } else {
                        val v = s.value.toString()
                        c.text(s.label, rx + 8, y + (SUB_H - c.line) / 2 + 1, th.muted)
                        c.text(v, rx + rw - 8 - c.width(v), y + (SUB_H - c.line) / 2 + 1, th.accent)
                    }
                }
                y += SUB_H + 2
            }
            if (ed != null && y + SUB_H > listTop && y < listBot) {
                c.fill(rx, y, rx + rw, y + SUB_H, th.surface)
                if (inside(mx, my, rx, maxOf(y, listTop), rx + rw, minOf(y + SUB_H, listBot))) c.fill(rx, y, rx + rw, y + SUB_H, th.hover)
                c.text("Advanced", rx + 8, y + (SUB_H - c.line) / 2 + 1, th.accent)
                c.text(">", rx + rw - 8 - c.width(">"), y + (SUB_H - c.line) / 2 + 1, th.muted)
            }
        }
    }

    private fun editorFor(f: Feature): Menu? {
        MenuHost.editors[f.id]?.let { return it }
        return if (f.settings.values.any { it is Num || it is Colour }) FeatureEditor(f) else null
    }

    private fun visibleSettings(f: Feature): List<Setting<*>> {
        val out = ArrayList<Setting<*>>()
        for (s in f.settings.values) {
            if (s.visible && (s.default is Boolean || s.options.isNotEmpty() || s is Colour)) out += s
        }
        return out
    }

    private fun searchMatches(tabs: List<Layout.Tab>): List<MenuSearch.Match> {
        if (query.isBlank()) {
            return tabs.getOrNull(tab)?.entries.orEmpty().map { MenuSearch.Match(it, true, emptyList()) }
        }
        val out = ArrayList<MenuSearch.Match>()
        for (t in tabs) {
            for (e in t.entries) {
                MenuSearch.match(e, query)?.let { out += it }
            }
        }
        return out
    }

    private fun card(n: Int): Pair<Int, Int>? {
        val row = n / COLS - scrolled
        if (row !in 0 until rows) return null
        return px + TAB_W + PAD + n % COLS * (cardW + GAP) to contentTop + row * (CARD_H + GAP)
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
        val tabTop = py + PAD
        val tabBot = py + ph - PAD
        if (inside(x, y, px, tabTop, px + TAB_W, tabBot)) {
            for (n in tabs.indices) {
                val ty = tabTop + n * TAB_H - tabScroll
                if (y in ty until (ty + TAB_H)) {
                    tab = n; scrolled = 0; subScroll = 0; openEntry = null
                    return
                }
            }
        }
        val focused = openEntry?.feature
        if (focused != null) {
            val rx = px + TAB_W + PAD
            val rw = pw - TAB_W - PAD * 2
            val hy = py + PAD
            if (inside(x, y, rx, hy, rx + rw, hy + CARD_H)) {
                openEntry = null
                subScroll = 0
                return
            }
            val listTop = hy + CARD_H + GAP
            val listBot = py + ph - PAD
            if (inside(x, y, rx, listTop, rx + rw, listBot)) {
                var sy = listTop - subScroll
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
            }
            if (right) { openEntry = null; subScroll = 0 }
            return
        }
        if (inside(x, y, sbx, sby, sbx + sbw, sby + SEARCH_H) && openEntry == null) {
            if (right || (query.isNotEmpty() && x >= sbx + sbw - 16)) {
                query = ""
                scrolled = 0
            }
            searchFocused = true
            return
        }
        searchFocused = false

        val matches = searchMatches(tabs)
        for ((n, m) in matches.withIndex()) {
            val e = m.entry
            val (cx, cy) = card(n) ?: continue
            if (inside(x, y, cx, cy, cx + cardW, cy + CARD_H)) {
                val f = e.feature ?: return
                if (right && (visibleSettings(f).isNotEmpty() || editorFor(f) != null)) {
                    val ed = editorFor(f)
                    if (query.isNotBlank() && ed != null && m.matchedSettings.isNotEmpty()) {
                        MenuSearch.applyFilterToEditor(ed, query)
                        MenuHost.push(ed)
                    } else {
                        openEntry = e
                        subScroll = 0
                    }
                } else f.enabled = !f.enabled
                return
            }
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun clickSetting(s: Setting<*>, right: Boolean) {
        if (s.default is Boolean) {
            val b = s as Setting<Boolean>
            b.value = !b.value
        } else if (s is Colour) {
            MenuHost.push(
                ColorPickerMenu(
                    title = s.label,
                    allowAlpha = true,
                    defaultArgb = s.default,
                    getColor = { s.value },
                    setColor = { s.value = it },
                    onSave = { Settings.save() },
                )
            )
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
        if (!inside(x, y, px, py, px + pw, py + ph)) return
        val step = if (amount > 0.0) 1 else if (amount < 0.0) -1 else return
        val tabs = MenuHost.tabs
        if (x < px + TAB_W) {
            val viewH = (ph - PAD * 2).coerceAtLeast(TAB_H)
            val maxTabScroll = maxOf(0, tabs.size * TAB_H - viewH)
            if (maxTabScroll > 0) {
                tabScroll = (tabScroll - step * TAB_H).coerceIn(0, maxTabScroll)
            } else {
                tab = (tab - step).coerceIn(0, (tabs.size - 1).coerceAtLeast(0))
                scrolled = 0
                subScroll = 0
                openEntry = null
            }
            return
        }
        val focused = openEntry?.feature
        if (focused != null) {
            val listTop = py + PAD + CARD_H + GAP
            val listBot = py + ph - PAD
            val totalH = (visibleSettings(focused).size + if (editorFor(focused) != null) 1 else 0) * (SUB_H + 2)
            subScroll = (subScroll - step * (SUB_H + 2)).coerceIn(0, maxOf(0, totalH - (listBot - listTop)))
            return
        }
        val entries = searchMatches(tabs).size
        scrolled = (scrolled - step).coerceIn(0, maxOf(0, (entries + COLS - 1) / COLS - rows))
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (ctrl && code == InputConstants.KEY_F) {
            searchFocused = true
            openEntry = null
            return true
        }
        if (code == InputConstants.KEY_ESCAPE && query.isNotEmpty()) {
            query = ""
            scrolled = 0
            searchFocused = false
            return true
        }
        if ((code == InputConstants.KEY_BACKSPACE || code == InputConstants.KEY_DELETE) && query.isNotEmpty()) {
            query = if (ctrl) "" else query.dropLast(1)
            scrolled = 0
            return true
        }
        return false
    }

    override fun char(cp: Int): Boolean {
        if (openEntry != null) return false
        if (cp == 8 || cp == 127) {
            if (query.isNotEmpty()) {
                query = query.dropLast(1)
                scrolled = 0
                return true
            }
            return false
        }
        if (cp < 32 || query.length >= 48) return false
        query += cp.toChar()
        searchFocused = true
        scrolled = 0
        return true
    }

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
