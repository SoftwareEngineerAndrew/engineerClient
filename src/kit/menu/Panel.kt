package adm.kit.menu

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

    private const val TAB_W = 80
    private const val TAB_H = 15
    private const val PAD = 6
    private const val COLS = 3
    private const val CARD_H = 18
    private const val SUB_H = 15
    private const val SEARCH_H = 15
    private const val FOOTER_H = 13
    private const val GAP = 3
    private const val SWITCH_H = 14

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
    private val cardW get() = (pw - TAB_W - PAD * 2 - 4 - GAP * (COLS - 1)) / COLS
    private val rows get() = ((py + ph - PAD - contentTop + GAP) / (CARD_H + GAP)).coerceAtLeast(1)

    override fun open() {
        openEntry = null
        subScroll = 0
        searchFocused = false
        InlineSettings.clearInteraction()
    }

    override fun close() {
        InlineSettings.clearInteraction()
    }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        val tabs = MenuHost.tabs
        pw = minOf(w - 32, 540)
        ph = minOf(h - 36, 380)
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
                c.text(fit(c, t.name, TAB_W - PAD - 4), px + PAD + 1, y + (TAB_H - c.line) / 2 + 1, if (n == tab) th.text else th.muted)
            }
        }

        val focused = openEntry
        if (focused != null && focused.feature != null) {
            drawSubSettings(c, focused, mx, my)
        } else {
            sbx = px + TAB_W + PAD
            sby = py + PAD
            sbw = pw - TAB_W - PAD * 2
            c.fill(sbx, sby, sbx + sbw, sby + SEARCH_H, th.header)
            c.border(sbx, sby, sbx + sbw, sby + SEARCH_H, if (searchFocused) th.accent else th.border)
            val shown = if (query.isEmpty()) "Search features & settings..." else query + (if (searchFocused && (System.currentTimeMillis() / 500L) % 2L == 0L) "_" else "")
            c.text(shown, sbx + 5, sby + (SEARCH_H - c.line) / 2 + 1, if (query.isEmpty()) th.dim else th.text)
            if (query.isNotEmpty()) {
                c.text("x", sbx + sbw - 9, sby + (SEARCH_H - c.line) / 2 + 1, th.muted)
            }

            val matches = searchMatches(tabs)
            if (matches.isEmpty() && query.isNotBlank()) {
                val empty = "No matches for \"$query\""
                c.text(empty, sbx + (sbw - c.width(empty)) / 2, contentTop + 20, th.dim)
            }
            val totalRows = (matches.size + COLS - 1) / COLS
            scrolled = scrolled.coerceIn(0, maxOf(0, totalRows - rows))
            for ((n, m) in matches.withIndex()) {
                val e = m.entry
                val (x, y) = card(n) ?: continue
                val f = e.feature
                val on = f?.enabled == true
                c.fill(x, y, x + cardW, y + CARD_H, if (on) th.surfaceOn else th.surface)
                if (on) c.fill(x, y, x + 2, y + CARD_H, th.accent)
                if (f != null && inside(mx, my, x, y, x + cardW, y + CARD_H)) c.fill(x, y, x + cardW, y + CARD_H, th.hover)
                val expandable = InlineSettings.isExpandable(f)
                val subHint = if (query.isNotBlank() && !m.nameMatched && m.matchedSettings.isNotEmpty()) {
                    m.matchedSettings.first()
                } else null
                if (subHint != null) {
                    c.text(fit(c, e.name, cardW - 14), x + 5, y + 1, if (on) th.text else th.muted)
                    c.text(fit(c, subHint, cardW - 14), x + 5, y + 9, th.accent)
                } else {
                    c.text(fit(c, e.name, cardW - 16), x + 5, y + (CARD_H - c.line) / 2 + 1, if (f == null) th.dim else if (on) th.text else th.muted)
                    if (expandable) {
                        c.text("+", x + cardW - 8, y + (CARD_H - c.line) / 2 + 1, th.dim)
                    }
                }
            }
            if (totalRows > rows) {
                val trackX = px + pw - PAD - 2
                val viewH = py + ph - PAD - contentTop
                c.fill(trackX, contentTop, trackX + 2, py + ph - PAD, th.header)
                val thumbH = maxOf(12, (rows.toFloat() / totalRows.toFloat() * viewH).toInt())
                val thumbY = contentTop + (scrolled.toFloat() / (totalRows - rows).coerceAtLeast(1).toFloat() * (viewH - thumbH)).toInt()
                c.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, th.accent)
            }
        }

        val txt = "UI: $label"
        swW = c.width(txt) + 10
        swX = w - swW - 6
        swY = 5
        c.fill(swX, swY, swX + swW, swY + SWITCH_H, th.header)
        c.border(swX, swY, swX + swW, swY + SWITCH_H, th.border)
        if (inside(mx, my, swX, swY, swX + swW, swY + SWITCH_H)) c.fill(swX + 1, swY + 1, swX + swW - 1, swY + SWITCH_H - 1, th.hover)
        c.text(txt, swX + 5, swY + (SWITCH_H - c.line) / 2 + 1, th.muted)

        val htxt = "Edit HUD"
        hudW = c.width(htxt) + 10
        hudX = swX - hudW - 4
        c.fill(hudX, swY, hudX + hudW, swY + SWITCH_H, th.header)
        c.border(hudX, swY, hudX + hudW, swY + SWITCH_H, th.border)
        if (inside(mx, my, hudX, swY, hudX + hudW, swY + SWITCH_H)) c.fill(hudX + 1, swY + 1, hudX + hudW - 1, swY + SWITCH_H - 1, th.hover)
        c.text(htxt, hudX + 5, swY + (SWITCH_H - c.line) / 2 + 1, th.accent)
    }

    private fun drawSubSettings(c: Canvas, entry: Layout.Entry, mx: Int, my: Int) {
        val f = entry.feature ?: return
        val th = MenuHost.theme
        val rx = px + TAB_W + PAD
        val rw = pw - TAB_W - PAD * 2
        val hy = py + PAD
        c.fill(rx, hy, rx + rw, hy + CARD_H, th.surface)
        if (inside(mx, my, rx, hy, rx + rw, hy + CARD_H)) c.fill(rx, hy, rx + rw, hy + CARD_H, th.hover)
        val status = if (f.enabled) "ON" else "OFF"
        c.text("< ${entry.name}", rx + 6, hy + (CARD_H - c.line) / 2 + 1, th.text)
        c.text(status, rx + rw - 6 - c.width(status), hy + (CARD_H - c.line) / 2 + 1, if (f.enabled) th.accent else th.dim)

        val rowsList = InlineSettings.rowsFor(f)
        val listTop = hy + CARD_H + GAP
        val listBot = py + ph - PAD - FOOTER_H
        val viewH = (listBot - listTop).coerceAtLeast(SUB_H)
        val totalH = rowsList.size * (SUB_H + 1)
        val maxScroll = maxOf(0, totalH - viewH)
        subScroll = subScroll.coerceIn(0, maxScroll)
        val hasScroll = totalH > viewH
        val rowW = if (hasScroll) rw - 5 else rw
        var hoveredTitle = ""
        var hoveredDesc = ""
        val q = query.trim()

        c.clip(rx, listTop, rx + rw, listBot) {
            var y = listTop - subScroll
            for (row in rowsList) {
                if (y + SUB_H > listTop && y < listBot) {
                    val hov = inside(mx, my, rx, maxOf(y, listTop), rx + rowW, minOf(y + SUB_H, listBot))
                    if (hov) {
                        hoveredTitle = InlineSettings.titleOf(row)
                        hoveredDesc = InlineSettings.descriptionOf(row)
                    }
                    val hi = q.isNotEmpty() && when (row) {
                        is InlineSettings.Row.Ec -> row.setting.name.contains(q, ignoreCase = true)
                        is InlineSettings.Row.Kit -> row.setting.label.contains(q, ignoreCase = true)
                        else -> false
                    }
                    InlineSettings.drawRow(c, row, rx, y, rowW, SUB_H, hov, th, compact = false, highlighted = hi)
                }
                y += SUB_H + 1
            }
        }
        if (hasScroll) {
            val trackX = rx + rw - 3
            c.fill(trackX, listTop, trackX + 2, listBot, th.header)
            val thumbH = maxOf(12, (viewH.toFloat() / totalH.toFloat() * viewH).toInt())
            val thumbY = listTop + (subScroll.toFloat() / maxScroll.coerceAtLeast(1).toFloat() * (viewH - thumbH)).toInt()
            c.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, th.accent)
        }
        val fy = listBot + 1
        c.fill(rx, fy, rx + rw, fy + 1, th.border)
        if (hoveredDesc.isNotEmpty()) {
            c.text(fit(c, hoveredDesc, rw - 4), rx + 2, fy + 3, th.dim)
        }
        if (hoveredTitle.isNotEmpty() && c.width(hoveredTitle) > rowW / 2 - 8) {
            InlineSettings.drawTooltip(c, hoveredTitle, hoveredDesc, mx, my, px + pw + 16, py + ph + 16, th)
        }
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

    private fun fit(c: Canvas, s: String, w: Int): String = InlineSettings.fit(c, s, w)

    override fun click(x: Int, y: Int, right: Boolean) {
        if (inside(x, y, hudX, swY, hudX + hudW, swY + SWITCH_H)) {
            InlineSettings.clearInteraction()
            MenuHost.push(HudEditor)
            return
        }
        if (inside(x, y, swX, swY, swX + swW, swY + SWITCH_H)) {
            InlineSettings.clearInteraction()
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
                    InlineSettings.clearInteraction()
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
                InlineSettings.clearInteraction()
                if (right) focused.enabled = !focused.enabled
                else { openEntry = null; subScroll = 0 }
                return
            }
            val listTop = hy + CARD_H + GAP
            val listBot = py + ph - PAD - FOOTER_H
            if (inside(x, y, rx, listTop, rx + rw, listBot)) {
                val rowsList = InlineSettings.rowsFor(focused)
                val totalH = rowsList.size * (SUB_H + 1)
                val rowW = if (totalH > (listBot - listTop)) rw - 5 else rw
                var sy = listTop - subScroll
                for (row in rowsList) {
                    if (inside(x, y, rx, sy, rx + rowW, sy + SUB_H)) {
                        InlineSettings.clickRow(row, x, rx, rowW, right, compact = false)
                        return
                    }
                    sy += SUB_H + 1
                }
            }
            if (right) { InlineSettings.clearInteraction(); openEntry = null; subScroll = 0 }
            return
        }
        if (inside(x, y, sbx, sby, sbx + sbw, sby + SEARCH_H) && openEntry == null) {
            if (right || (query.isNotEmpty() && x >= sbx + sbw - 14)) {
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
                if (right) {
                    val custom = InlineSettings.customEditorFor(f)
                    if (custom != null && InlineSettings.rowsFor(f).size == 1) {
                        MenuHost.push(custom)
                    } else if (InlineSettings.isExpandable(f)) {
                        InlineSettings.clearInteraction()
                        openEntry = e
                        subScroll = 0
                    }
                } else {
                    f.enabled = !f.enabled
                }
                return
            }
        }
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        if (!right) InlineSettings.drag(x)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        InlineSettings.release()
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
            val listBot = py + ph - PAD - FOOTER_H
            val totalH = InlineSettings.rowsFor(focused).size * (SUB_H + 1)
            subScroll = (subScroll - step * (SUB_H + 1) * 2).coerceIn(0, maxOf(0, totalH - (listBot - listTop)))
            return
        }
        val entries = searchMatches(tabs).size
        scrolled = (scrolled - step).coerceIn(0, maxOf(0, (entries + COLS - 1) / COLS - rows))
    }

    override fun mouseButton(button: Int): Boolean = InlineSettings.mouseButton(button)

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (InlineSettings.key(code, ctrl)) return true
        if (ctrl && code == InputConstants.KEY_F) {
            searchFocused = true
            openEntry = null
            return true
        }
        if (code == InputConstants.KEY_ESCAPE) {
            if (openEntry != null) {
                openEntry = null
                subScroll = 0
                return true
            }
            if (query.isNotEmpty()) {
                query = ""
                scrolled = 0
                searchFocused = false
                return true
            }
        }
        if (openEntry == null && (code == InputConstants.KEY_BACKSPACE || code == InputConstants.KEY_DELETE) && query.isNotEmpty()) {
            query = if (ctrl) "" else query.dropLast(1)
            scrolled = 0
            return true
        }
        return false
    }

    override fun char(cp: Int): Boolean {
        if (InlineSettings.char(cp)) return true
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
