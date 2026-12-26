package adm.kit.menu

import adm.kit.Choice
import adm.kit.Colour
import adm.kit.Feature
import adm.kit.Num
import adm.kit.Setting
import adm.kit.Settings
import com.google.gson.JsonObject
import com.mojang.blaze3d.platform.InputConstants

object ColumnsMenu : Menu {
    override val id = "columns"
    override val label = "Columns"

    private const val COL_W = 136
    private const val HDR_H = 20
    private const val ROW_H = 18
    private const val SUB_H = 16
    private const val GAP = 8
    private const val PAD = 6
    private const val SEARCH_W = 140
    private const val SEARCH_H = 18
    private const val SWITCH_H = 16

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
        loadCols()
    }

    override fun close() {
        dragTab = null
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
            val perRow = ((w - 20 + GAP) / (COL_W + GAP)).coerceAtLeast(1)
            val rowCount = (tabs.size + perRow - 1) / perRow
            val usedCols = minOf(tabs.size, perRow)
            val totalW = usedCols * COL_W + (usedCols - 1) * GAP
            val startX = ((w - totalW) / 2).coerceAtLeast(10)
            val rowStep = ((h - 64) / rowCount.coerceAtLeast(1)).coerceIn(84, 180)
            val startY = 26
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

        val tabMap = MenuHost.tabs.associateBy { it.name }
        for (name in order) {
            val tab = tabMap[name] ?: continue
            val st = cols[name] ?: continue
            drawColumn(c, tab, st, h, mx, my)
        }

        drawSearch(c, w, h, mx, my)
        drawSwitcher(c, w, mx, my)
    }

    private fun visibleEntries(tab: Layout.Tab): List<Layout.Entry> =
        if (query.isBlank()) tab.entries
        else tab.entries.filter { MenuSearch.matches(it, query) }

    private fun visibleSettings(f: Feature?): List<Setting<*>> {
        if (f == null) return emptyList()
        val out = ArrayList<Setting<*>>()
        for (s in f.settings.values) {
            if (s.visible && (s.default is Boolean || s.options.isNotEmpty() || s is Colour)) out += s
        }
        return out
    }

    private fun editorFor(f: Feature?): Menu? {
        if (f == null) return null
        MenuHost.editors[f.id]?.let { return it }
        return if (f.settings.values.any { it is Num || it is Colour }) FeatureEditor(f) else null
    }

    private fun hasEditor(f: Feature?) = editorFor(f) != null

    private fun contentHeight(entries: List<Layout.Entry>): Int {
        var sum = 0
        for (e in entries) {
            sum += ROW_H
            if (e.feature != null && e.feature.id in expanded) {
                sum += visibleSettings(e.feature).size * SUB_H
                if (hasEditor(e.feature)) sum += SUB_H
            }
        }
        return sum
    }

    private fun drawColumn(c: Canvas, tab: Layout.Tab, st: ColState, screenH: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        val x = st.x
        val y = st.y
        val entries = visibleEntries(tab)
        val maxBody = (screenH - y - HDR_H - 38).coerceAtLeast(ROW_H)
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
        c.fill(x + 1, bodyTop, x + COL_W - 1, bodyBot - 1, th.bg)

        c.clip(x + 1, bodyTop, x + COL_W - 1, bodyBot - 1) {
            var cy = bodyTop - st.scroll
            for (e in entries) {
                val f = e.feature
                val subs = visibleSettings(f)
                val ed = editorFor(f)
                val expandable = subs.isNotEmpty() || ed != null
                val on = f?.enabled == true
                if (cy + ROW_H > bodyTop && cy < bodyBot) {
                    val fill = if (on) th.surfaceOn else th.bg
                    c.fill(x + 1, cy, x + COL_W - 1, cy + ROW_H, fill)
                    if (on) c.fill(x + 1, cy, x + 3, cy + ROW_H, th.accent)
                    if (f != null && inside(mx, my, x + 1, maxOf(cy, bodyTop), x + COL_W - 1, minOf(cy + ROW_H, bodyBot))) {
                        c.fill(x + 1, cy, x + COL_W - 1, cy + ROW_H, th.hover)
                    }
                    val label = fit(c, e.name, COL_W - 18)
                    val col = if (f == null) th.dim else if (on) th.text else th.muted
                    c.text(label, x + PAD + 1, cy + (ROW_H - c.line) / 2 + 1, col)
                    if (expandable) {
                        val mark = if (f!!.id in expanded) "-" else "+"
                        c.text(mark, x + COL_W - PAD - c.width(mark), cy + (ROW_H - c.line) / 2 + 1, th.muted)
                    }
                }
                cy += ROW_H
                if (f != null && f.id in expanded && expandable) {
                    for (s in subs) {
                        if (cy + SUB_H > bodyTop && cy < bodyBot) {
                            c.fill(x + 1, cy, x + COL_W - 1, cy + SUB_H, th.header)
                            if (inside(mx, my, x + 1, maxOf(cy, bodyTop), x + COL_W - 1, minOf(cy + SUB_H, bodyBot))) {
                                c.fill(x + 1, cy, x + COL_W - 1, cy + SUB_H, th.hover)
                            }
                            if (s.default is Boolean) {
                                val v = s.value as Boolean
                                val bx = x + PAD + 2
                                val by = cy + (SUB_H - 7) / 2
                                c.border(bx, by, bx + 7, by + 7, if (v) th.accent else th.dim)
                                if (v) c.fill(bx + 2, by + 2, bx + 5, by + 5, th.accent)
                                val slabel = fit(c, s.label, COL_W - PAD - 16)
                                c.text(slabel, bx + 11, cy + (SUB_H - c.line) / 2 + 1, if (v) th.text else th.muted)
                            } else if (s is Colour) {
                                val sx = x + COL_W - PAD - 10
                                val sy = cy + (SUB_H - 10) / 2
                                val slabel = fit(c, s.label, COL_W - PAD * 2 - 16)
                                c.text(slabel, x + PAD + 2, cy + (SUB_H - c.line) / 2 + 1, th.muted)
                                c.fill(sx, sy, sx + 10, sy + 10, s.value)
                                c.border(sx, sy, sx + 10, sy + 10, th.border)
                            } else {
                                val v = s.value.toString()
                                val vw = c.width(v)
                                val slabel = fit(c, s.label, COL_W - PAD * 2 - vw - 6)
                                c.text(slabel, x + PAD + 2, cy + (SUB_H - c.line) / 2 + 1, th.muted)
                                c.text(v, x + COL_W - PAD - vw, cy + (SUB_H - c.line) / 2 + 1, th.accent)
                            }
                        }
                        cy += SUB_H
                    }
                    if (ed != null) {
                        if (cy + SUB_H > bodyTop && cy < bodyBot) {
                            c.fill(x + 1, cy, x + COL_W - 1, cy + SUB_H, th.header)
                            if (inside(mx, my, x + 1, maxOf(cy, bodyTop), x + COL_W - 1, minOf(cy + SUB_H, bodyBot))) {
                                c.fill(x + 1, cy, x + COL_W - 1, cy + SUB_H, th.hover)
                            }
                            c.text("Advanced", x + PAD + 2, cy + (SUB_H - c.line) / 2 + 1, th.accent)
                            c.text(">", x + COL_W - PAD - c.width(">"), cy + (SUB_H - c.line) / 2 + 1, th.muted)
                        }
                        cy += SUB_H
                    }
                }
            }
        }
    }

    private fun drawSearch(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
        val sx = (w - SEARCH_W) / 2
        val sy = h - SEARCH_H - 12
        c.fill(sx, sy, sx + SEARCH_W, sy + SEARCH_H, th.header)
        c.border(sx, sy, sx + SEARCH_W, sy + SEARCH_H, if (searchFocused) th.accent else th.border)
        if (inside(mx, my, sx, sy, sx + SEARCH_W, sy + SEARCH_H)) c.fill(sx + 1, sy + 1, sx + SEARCH_W - 1, sy + SEARCH_H - 1, th.hover)
        val shown = if (query.isEmpty()) "Search" else query
        val col = if (query.isEmpty()) th.dim else th.text
        val tw = c.width(shown)
        c.text(shown, sx + (SEARCH_W - tw) / 2, sy + (SEARCH_H - c.line) / 2 + 1, col)
    }

    private fun drawSwitcher(c: Canvas, w: Int, mx: Int, my: Int) {
        val th = MenuHost.theme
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

    override fun click(x: Int, y: Int, right: Boolean) {
        if (inside(x, y, hudX, swY, hudX + hudW, swY + SWITCH_H)) {
            MenuHost.push(HudEditor)
            return
        }
        if (inside(x, y, swX, swY, swX + swW, swY + SWITCH_H)) {
            MenuHost.cycle()
            return
        }
        val sx = (lastW - SEARCH_W) / 2
        val sy = lastH - SEARCH_H - 12
        if (inside(x, y, sx, sy, sx + SEARCH_W, sy + SEARCH_H)) {
            searchFocused = true
            if (right) query = ""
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
            val maxBody = (lastH - cy0 - HDR_H - 38).coerceAtLeast(ROW_H)
            val bodyH = minOf(contentHeight(entries), maxBody)
            val bodyTop = cy0 + HDR_H
            val bodyBot = bodyTop + bodyH
            if (!inside(x, y, cx, bodyTop, cx + COL_W, bodyBot)) continue

            raise(name)
            var cy = bodyTop - st.scroll
            for (e in entries) {
                val f = e.feature
                val subs = visibleSettings(f)
                val ed = editorFor(f)
                val expandable = subs.isNotEmpty() || ed != null
                if (y in cy until (cy + ROW_H)) {
                    if (f != null) {
                        if (right) {
                            if (query.isNotBlank() && ed != null && !MenuSearch.match(e, query)?.matchedSettings.isNullOrEmpty()) {
                                MenuSearch.applyFilterToEditor(ed, query)
                                MenuHost.push(ed)
                            } else if (expandable) {
                                if (!expanded.add(f.id)) expanded.remove(f.id)
                            }
                        } else {
                            f.enabled = !f.enabled
                        }
                    }
                    return
                }
                cy += ROW_H
                if (f != null && f.id in expanded && expandable) {
                    for (s in subs) {
                        if (y in cy until (cy + SUB_H)) {
                            clickSetting(s, right)
                            return
                        }
                        cy += SUB_H
                    }
                    if (ed != null) {
                        if (y in cy until (cy + SUB_H)) {
                            MenuSearch.applyFilterToEditor(ed, query)
                            MenuHost.push(ed)
                            return
                        }
                        cy += SUB_H
                    }
                }
            }
            return
        }
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        if (right) return
        val name = dragTab ?: return
        val st = cols[name] ?: return
        st.x = (x - dragOffX).coerceIn(4, (lastW - COL_W - 4).coerceAtLeast(4))
        st.y = (y - dragOffY).coerceIn(4, (lastH - HDR_H - 4).coerceAtLeast(4))
    }

    override fun release(x: Int, y: Int, right: Boolean) {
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
            val maxBody = (lastH - st.y - HDR_H - 38).coerceAtLeast(ROW_H)
            val totalBody = contentHeight(entries)
            val bodyH = minOf(totalBody, maxBody)
            if (inside(x, y, st.x, st.y, st.x + COL_W, st.y + HDR_H + bodyH)) {
                st.scroll = (st.scroll - (amount * 18).toInt()).coerceIn(0, (totalBody - bodyH).coerceAtLeast(0))
                return
            }
        }
    }

    internal fun setQueryForTest(s: String) { query = s; searchFocused = true }
    internal fun queryForTest(): String = query

    override fun key(code: Int, ctrl: Boolean): Boolean {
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

    private fun fit(c: Canvas, s: String, w: Int): String {
        if (c.width(s) <= w) return s
        var t = s
        while (t.isNotEmpty() && c.width("$t..") > w) t = t.dropLast(1)
        return "$t.."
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

    private fun inside(x: Int, y: Int, x1: Int, y1: Int, x2: Int, y2: Int) = x in x1 until x2 && y in y1 until y2
}
