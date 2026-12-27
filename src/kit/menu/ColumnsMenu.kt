package adm.kit.menu

import adm.kit.Settings
import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants

object ColumnsMenu : Menu {
    override val id = "columns"
    override val label = "Columns"

    // Sized so all 7 columns fit cleanly on a single row at 1920x1080 GUI scale 2 (960px wide).
    private const val COL_W = 134
    private const val HDR_H = 16
    private const val ROW_H = 14
    private const val SUB_H = 13
    private const val GAP = 3
    private const val PAD = 5
    private const val SEARCH_W = 156
    private const val SEARCH_H = 15
    private const val SWITCH_H = 14

    private var hovTitle = ""
    private var hovDesc = ""

    private class ColState(var x: Int, var y: Int, var open: Boolean = true, var scroll: Int = 0)

    private val cols = LinkedHashMap<String, ColState>()
    private val order = ArrayList<String>()
    private val expanded = HashSet<String>()
    private var dragTab: String? = null
    private var dragOffX = 0
    private var dragOffY = 0
    private var query = ""
    private var searchFocused = false
    private var lastW = 0
    private var lastH = 0
    private var swX = 0
    private var swY = 0
    private var swW = 0
    private var hudX = 0
    private var hudW = 0

    override fun open() {
        query = ""
        searchFocused = false
        dragTab = null
        InlineSettings.clearInteraction()
        loadCols()
    }

    override fun close() {
        dragTab = null
        InlineSettings.clearInteraction()
        saveCols()
    }

    private fun ensureLayout(w: Int, h: Int) {
        val tabs = MenuHost.tabs
        if (tabs.isEmpty()) return
        val names = tabs.map { it.name }
        if (order.size != names.size || !order.containsAll(names)) {
            order.clear()
            order.addAll(names)
        }
        val missing = tabs.any { it.name !in cols }
        if (missing) {
            val perRow = ((w - 16 + GAP) / (COL_W + GAP)).coerceAtLeast(1)
            val rowCount = (tabs.size + perRow - 1) / perRow
            val usedCols = minOf(tabs.size, perRow)
            val totalW = usedCols * COL_W + (usedCols - 1) * GAP
            val startX = ((w - totalW) / 2).coerceAtLeast(8)
            val rowStep = ((h - 60) / rowCount.coerceAtLeast(1)).coerceIn(80, 170)
            val startY = 24
            for ((i, t) in tabs.withIndex()) {
                val r = i / perRow
                val cIdx = i % perRow
                cols.putIfAbsent(t.name, ColState(startX + cIdx * (COL_W + GAP), startY + r * rowStep))
            }
        }
        for (st in cols.values) {
            st.x = st.x.coerceIn(4, (w - COL_W - 4).coerceAtLeast(4))
            st.y = st.y.coerceIn(4, (h - HDR_H - 4).coerceAtLeast(4))
        }
    }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        lastW = w; lastH = h
        val th = MenuHost.theme
        ensureLayout(w, h)
        c.fill(0, 0, w, h, th.shade)

        hovTitle = ""
        hovDesc = ""
        val tabMap = MenuHost.tabs.associateBy { it.name }
        for (name in order) {
            val tab = tabMap[name] ?: continue
            val st = cols[name] ?: continue
            drawColumn(c, tab, st, h, mx, my)
        }

        drawSearch(c, w, h, mx, my)
        drawSwitcher(c, w, mx, my)
        if (hovTitle.isNotEmpty() || hovDesc.isNotEmpty()) {
            InlineSettings.drawTooltip(c, hovTitle, hovDesc, mx, my, w, h, th)
        }
    }

    private fun visibleEntries(tab: Layout.Tab): List<Layout.Entry> =
        if (query.isBlank()) tab.entries
        else tab.entries.filter { MenuSearch.matches(it, query) }

    private fun contentHeight(entries: List<Layout.Entry>): Int {
        var sum = 0
        for (e in entries) {
            sum += ROW_H
            if (e.feature != null && e.feature.id in expanded) {
                sum += InlineSettings.rowsFor(e.feature).size * SUB_H
            }
        }
        return sum
    }

    private fun maxBodyFor(st: ColState, screenH: Int): Int {
        var limit = screenH - st.y - HDR_H - 34
        for (other in cols.values) {
            if (other === st) continue
            val overlapX = other.x < st.x + COL_W && other.x + COL_W > st.x
            if (overlapX && other.y > st.y + HDR_H + 20) {
                limit = minOf(limit, other.y - st.y - HDR_H - 6)
            }
        }
        return limit.coerceAtLeast(ROW_H)
    }

    private fun drawColumn(c: Canvas, tab: Layout.Tab, st: ColState, screenH: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        val x = st.x
        val y = st.y
        val entries = visibleEntries(tab)
        val maxBody = maxBodyFor(st, screenH)
        val totalBody = if (st.open) contentHeight(entries) else 0
        val bodyH = minOf(totalBody, maxBody)
        val maxScroll = (totalBody - bodyH).coerceAtLeast(0)
        st.scroll = st.scroll.coerceIn(0, maxScroll)

        c.fill(x, y, x + COL_W, y + HDR_H, th.header)
        c.border(x, y, x + COL_W, y + HDR_H + bodyH, th.border)
        if (inside(mx, my, x, y, x + COL_W, y + HDR_H)) c.fill(x + 1, y + 1, x + COL_W - 1, y + HDR_H, th.hover)
        val tw = c.width(tab.name)
        c.text(tab.name, x + (COL_W - tw) / 2, y + (HDR_H - c.line) / 2 + 1, th.text)

        if (!st.open || bodyH <= 0) return

        val bodyTop = y + HDR_H
        val bodyBot = bodyTop + bodyH
        val hasScroll = totalBody > bodyH
        val rowW = if (hasScroll) COL_W - 4 else COL_W - 2
        val rowX = x + 1
        c.fill(rowX, bodyTop, x + COL_W - 1, bodyBot - 1, th.bg)
        val q = query.trim()

        c.clip(rowX, bodyTop, x + COL_W - 1, bodyBot - 1) {
            var cy = bodyTop - st.scroll
            for (e in entries) {
                val f = e.feature
                val rows = if (f != null && f.id in expanded) InlineSettings.rowsFor(f) else emptyList()
                val expandable = InlineSettings.isExpandable(f)
                val on = f?.enabled == true
                if (cy + ROW_H > bodyTop && cy < bodyBot) {
                    val fill = if (on) th.surfaceOn else th.bg
                    c.fill(rowX, cy, rowX + rowW, cy + ROW_H, fill)
                    if (on) c.fill(rowX, cy, rowX + 2, cy + ROW_H, th.accent)
                    if (f != null && inside(mx, my, rowX, maxOf(cy, bodyTop), rowX + rowW, minOf(cy + ROW_H, bodyBot))) {
                        c.fill(rowX, cy, rowX + rowW, cy + ROW_H, th.hover)
                    }
                    val label = fit(c, e.name, rowW - 14)
                    if (f != null && inside(mx, my, rowX, maxOf(cy, bodyTop), rowX + rowW, minOf(cy + ROW_H, bodyBot))) {
                        val modDesc = adm.ec.features.ModuleManager.moduleForFeature(f)?.description.orEmpty()
                        if (label != e.name || modDesc.isNotEmpty()) {
                            hovTitle = e.name
                            hovDesc = modDesc
                        }
                    }
                    val col = if (f == null) th.dim else if (on) th.text else th.muted
                    c.text(label, rowX + PAD, cy + (ROW_H - c.line) / 2 + 1, col)
                    if (expandable) {
                        val mark = if (f!!.id in expanded) "-" else "+"
                        c.text(mark, rowX + rowW - PAD - c.width(mark), cy + (ROW_H - c.line) / 2 + 1, th.muted)
                    }
                }
                cy += ROW_H
                if (f != null && f.id in expanded && rows.isNotEmpty()) {
                    for (row in rows) {
                        if (cy + SUB_H > bodyTop && cy < bodyBot) {
                            val hov = inside(mx, my, rowX, maxOf(cy, bodyTop), rowX + rowW, minOf(cy + SUB_H, bodyBot))
                            if (hov) {
                                hovTitle = InlineSettings.titleOf(row)
                                hovDesc = InlineSettings.descriptionOf(row)
                            }
                            val hi = q.isNotEmpty() && when (row) {
                                is InlineSettings.Row.Ec -> row.setting.name.contains(q, ignoreCase = true)
                                is InlineSettings.Row.Kit -> row.setting.label.contains(q, ignoreCase = true)
                                else -> false
                            }
                            InlineSettings.drawRow(c, row, rowX, cy, rowW, SUB_H, hov, th, compact = true, highlighted = hi)
                        }
                        cy += SUB_H
                    }
                }
            }
        }
        if (hasScroll) {
            val trackX = x + COL_W - 3
            c.fill(trackX, bodyTop, trackX + 2, bodyBot - 1, th.header)
            val thumbH = maxOf(10, (bodyH.toFloat() / totalBody.toFloat() * (bodyH - 1)).toInt())
            val thumbY = bodyTop + (st.scroll.toFloat() / maxScroll.coerceAtLeast(1).toFloat() * (bodyH - 1 - thumbH)).toInt()
            c.fill(trackX, thumbY, trackX + 2, thumbY + thumbH, th.accent)
        }
    }

    private fun drawSearch(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        val sx = (w - SEARCH_W) / 2
        val sy = h - SEARCH_H - 10
        c.fill(sx, sy, sx + SEARCH_W, sy + SEARCH_H, th.header)
        c.border(sx, sy, sx + SEARCH_W, sy + SEARCH_H, if (searchFocused) th.accent else th.border)
        if (inside(mx, my, sx, sy, sx + SEARCH_W, sy + SEARCH_H)) c.fill(sx + 1, sy + 1, sx + SEARCH_W - 1, sy + SEARCH_H - 1, th.hover)
        val shown = if (query.isEmpty()) "Search" else fit(c, query, SEARCH_W - 22)
        val col = if (query.isEmpty()) th.dim else th.text
        val tw = c.width(shown)
        c.text(shown, sx + (SEARCH_W - tw) / 2, sy + (SEARCH_H - c.line) / 2 + 1, col)
        if (query.isNotEmpty()) {
            c.text("x", sx + SEARCH_W - 10, sy + (SEARCH_H - c.line) / 2 + 1, th.muted)
        }
    }

    private fun drawSwitcher(c: Canvas, w: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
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
        val sx = (lastW - SEARCH_W) / 2
        val sy = lastH - SEARCH_H - 10
        if (inside(x, y, sx, sy, sx + SEARCH_W, sy + SEARCH_H)) {
            InlineSettings.clearInteraction()
            searchFocused = true
            if (right || (query.isNotEmpty() && x >= sx + SEARCH_W - 14)) query = ""
            return
        }
        searchFocused = false

        val tabMap = MenuHost.tabs.associateBy { it.name }
        for (i in order.size - 1 downTo 0) {
            val name = order[i]
            val tab = tabMap[name] ?: continue
            val st = cols[name] ?: continue
            val cx = st.x
            val cy0 = st.y

            if (inside(x, y, cx, cy0, cx + COL_W, cy0 + HDR_H)) {
                raise(name)
                InlineSettings.clearInteraction()
                if (right) {
                    st.open = !st.open
                    st.scroll = 0
                    saveCols()
                } else {
                    dragTab = name
                    dragOffX = x - cx
                    dragOffY = y - cy0
                }
                return
            }

            if (!st.open) continue
            val entries = visibleEntries(tab)
            val maxBody = maxBodyFor(st, lastH)
            val totalBody = contentHeight(entries)
            val bodyH = minOf(totalBody, maxBody)
            val bodyTop = cy0 + HDR_H
            val bodyBot = bodyTop + bodyH
            if (!inside(x, y, cx, bodyTop, cx + COL_W, bodyBot)) continue

            raise(name)
            val rowW = if (totalBody > bodyH) COL_W - 4 else COL_W - 2
            val rowX = cx + 1
            var cy = bodyTop - st.scroll
            for (e in entries) {
                val f = e.feature
                val rows = if (f != null && f.id in expanded) InlineSettings.rowsFor(f) else emptyList()
                val expandable = InlineSettings.isExpandable(f)
                if (y in cy until (cy + ROW_H)) {
                    InlineSettings.clearInteraction()
                    if (f != null) {
                        if (right) {
                            if (expandable) {
                                if (!expanded.add(f.id)) expanded.remove(f.id)
                            }
                        } else {
                            f.enabled = !f.enabled
                        }
                    }
                    return
                }
                cy += ROW_H
                if (f != null && f.id in expanded && rows.isNotEmpty()) {
                    for (row in rows) {
                        if (y in cy until (cy + SUB_H)) {
                            InlineSettings.clickRow(row, x, rowX, rowW, right, compact = true)
                            return
                        }
                        cy += SUB_H
                    }
                }
            }
            InlineSettings.clearInteraction()
            return
        }
        InlineSettings.clearInteraction()
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        if (right) return
        if (InlineSettings.draggingEcNum != null || InlineSettings.draggingKitNum != null) {
            InlineSettings.drag(x)
            return
        }
        val name = dragTab ?: return
        val st = cols[name] ?: return
        st.x = (x - dragOffX).coerceIn(4, (lastW - COL_W - 4).coerceAtLeast(4))
        st.y = (y - dragOffY).coerceIn(4, (lastH - HDR_H - 4).coerceAtLeast(4))
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        InlineSettings.release()
        if (dragTab != null) {
            dragTab = null
            saveCols()
        }
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        val tabMap = MenuHost.tabs.associateBy { it.name }
        for (i in order.size - 1 downTo 0) {
            val name = order[i]
            val tab = tabMap[name] ?: continue
            val st = cols[name] ?: continue
            if (!st.open) continue
            val entries = visibleEntries(tab)
            val maxBody = maxBodyFor(st, lastH)
            val totalBody = contentHeight(entries)
            val bodyH = minOf(totalBody, maxBody)
            if (inside(x, y, st.x, st.y, st.x + COL_W, st.y + HDR_H + bodyH)) {
                st.scroll = (st.scroll - (amount * 16).toInt()).coerceIn(0, (totalBody - bodyH).coerceAtLeast(0))
                return
            }
        }
    }

    internal fun setQueryForTest(s: String) { query = s; searchFocused = true }
    internal fun queryForTest(): String = query

    override fun mouseButton(button: Int): Boolean = InlineSettings.mouseButton(button)

    override fun key(code: Int, ctrl: Boolean): Boolean {
        if (InlineSettings.key(code, ctrl)) return true
        if (ctrl && code == InputConstants.KEY_F) {
            searchFocused = true
            return true
        }
        if (code == InputConstants.KEY_ESCAPE && query.isNotEmpty()) {
            query = ""
            searchFocused = false
            return true
        }
        if ((code == InputConstants.KEY_BACKSPACE || code == InputConstants.KEY_DELETE) && query.isNotEmpty()) {
            query = if (ctrl) "" else query.dropLast(1)
            return true
        }
        return false
    }

    override fun char(cp: Int): Boolean {
        if (InlineSettings.char(cp)) return true
        if (cp == 8 || cp == 127) {
            if (query.isNotEmpty()) {
                query = query.dropLast(1)
                return true
            }
            return false
        }
        if (cp < 32 || query.length >= 48) return false
        query += cp.toChar()
        searchFocused = true
        return true
    }

    private fun raise(name: String) {
        if (order.lastOrNull() == name) return
        order.remove(name)
        order.add(name)
    }

    private fun loadCols() {
        val obj = Settings.ui.get("cols")?.takeIf { it.isJsonObject }?.asJsonObject ?: return
        for ((k, v) in obj.entrySet()) {
            val o = v.takeIf { it.isJsonObject }?.asJsonObject ?: continue
            val x = o.get("x")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asInt }.getOrNull() } ?: continue
            val y = o.get("y")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.let { runCatching { it.asInt }.getOrNull() } ?: continue
            val open = o.get("open")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: true
            cols[k] = ColState(x, y, open)
        }
    }

    private fun saveCols() {
        val obj = JsonObject()
        for ((k, st) in cols) {
            obj.add(k, JsonObject().apply {
                addProperty("x", st.x)
                addProperty("y", st.y)
                addProperty("open", st.open)
            })
        }
        Settings.ui.add("cols", obj)
        Settings.save()
    }

    private fun fit(c: Canvas, s: String, w: Int): String = InlineSettings.fit(c, s, w)

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
