package adm.features.splits

import adm.kit.TableHud
import adm.kit.TableHud.Table
import adm.kit.menu.Canvas
import adm.kit.menu.EditorUi
import adm.kit.menu.EditorUi.CARD_EDGE
import adm.kit.menu.EditorUi.Controls
import adm.kit.menu.EditorUi.EDGE
import adm.kit.menu.EditorUi.FAINT
import adm.kit.menu.EditorUi.GREEN
import adm.kit.menu.EditorUi.PANEL
import adm.kit.menu.EditorUi.Picker
import adm.kit.menu.EditorUi.QUIET
import adm.kit.menu.EditorUi.RED
import adm.kit.menu.EditorUi.ROW
import adm.kit.menu.EditorUi.SHADE
import adm.kit.menu.EditorUi.SUB
import adm.kit.menu.EditorUi.TEXT
import adm.kit.menu.EditorUi.Typing
import adm.kit.menu.EditorUi.button
import adm.kit.menu.EditorUi.clearHits
import adm.kit.menu.EditorUi.clickAt
import adm.kit.menu.EditorUi.frame
import adm.kit.menu.EditorUi.held
import adm.kit.menu.EditorUi.hit
import adm.kit.menu.EditorUi.mx
import adm.kit.menu.EditorUi.my
import adm.kit.menu.EditorUi.over
import adm.kit.menu.EditorUi.pressOf
import adm.kit.menu.Menu
import adm.kit.menu.MenuHost
import kotlin.math.roundToInt

interface SplitsPage {
    fun draw(c: Canvas, w: Int, h: Int)
    fun swatches(): List<Int> = emptyList()
    fun close() {}
}

fun drawPreviewTable(c: Canvas, t: Table): Pair<Int, Int> = TableHud.draw(c, t, draw = true)

object SplitsMenu : Menu {
    override val id = "splits_editor"
    override val label = "Splits"

    val typing = Typing()
    val picker = Picker()

    private val names = listOf("Splits", "Sub splits", "Scorecard")
    private val pages: List<SplitsPage> get() = listOf(SplitsEditor, SubsEditor, CardEditor)
    var tab = 0
    private var scroll = 0
    private var reach = 0
    private var was: String? = null
    var floor = "F7"
    var set: String? = null
    var others = false

    fun table(): Times = set?.let(Sets::of) ?: Sets.own(floor).also { set = null }

    override fun draw(c: Canvas, w: Int, h: Int, mx: Int, my: Int) {
        EditorUi.mx = mx
        EditorUi.my = my
        clearHits()
        c.fill(0, 0, w, h, SHADE)
        val page = pages[tab]
        page.draw(c, w, h)
        picker.draw(c, w, h, page.swatches())
    }

    fun panel(c: Canvas, w: Int, h: Int, pw: Int, ph: Int): Pair<Int, Int> {
        val x0 = ((w - pw) / 2).coerceAtLeast(4)
        reach = maxOf(0, ph + 8 - h)
        scroll = scroll.coerceIn(0, reach)
        val y0 = if (reach > 0) 4 - scroll else (h - ph) / 2
        c.fill(x0, y0, x0 + pw, y0 + ph, PANEL)
        frame(c, x0, y0, x0 + pw, y0 + ph, EDGE)
        return x0 to y0
    }

    fun tabs(c: Canvas, x: Int, y: Int, right: Int): Int {
        var tx = x
        for ((i, n) in names.withIndex()) {
            val tw = c.width(n) + 12
            val on = i == tab
            c.fill(tx, y - 2, tx + tw, y + ROW, if (on) CARD_EDGE else if (over(tx, y - 2, tx + tw, y + ROW)) 0xFF222222.toInt() else 0xFF1A1A1A.toInt())
            c.text(n, tx + 6, y + 2, if (on) TEXT else SUB)
            hit(tx, y - 2, tx + tw, y + ROW) {
                if (tab != i) {
                    commit()
                    tab = i
                    scroll = 0
                }
            }
            tx += tw + 1
        }
        val bw = c.width("back") + 8
        button(c, "back", false, right - bw, y - 1) { MenuHost.pop() }
        return tx
    }

    fun floors(c: Canvas, x: Int, y: Int): Int {
        var fx = x
        val shown = if (others) Grades.floors else listOf("F7", "M7")
        if (!others && floor !in shown) floor = "F7"
        if (set != null && Sets.of(set!!)?.floor != floor) set = null
        for (f in shown) fx += button(c, f, f == floor && set == null, fx, y) {
            typing.commit()
            floor = f
            set = null
        } + 1
        fx += 4
        val picked = Sets.picked(floor)
        for (st in Sets.on(floor)) {
            val key = "set:${st.name}"
            val sw = c.width(st.name) + 10
            if (typing.draw(c, key, fx, y, fx + maxOf(sw, 60))) {
                fx += maxOf(sw, 60) + 1
                continue
            }
            val label = if (st.name == picked) "${st.name} *" else st.name
            fx += button(c, label, st.name == set, fx, y) {
                if (set == st.name) typing.start(key, st.name, { it !in "@|;=,:" }, 20) { t ->
                    Sets.rename(st.name, t)
                    if (Sets.of(t.trim()) != null) set = t.trim()
                } else set = st.name
            } + 1
        }
        fx += button(c, "+ set", false, fx, y) { set = Sets.add(floor) } + 4
        set?.let { n ->
            fx += button(c, "use for $floor", n == picked, fx, y) { Sets.pick(floor, if (n == picked) null else n) } + 1
            fx += button(c, "delete", false, fx, y) {
                Sets.remove(n)
                set = null
            } + 4
        }
        fx += button(c, if (others) "only 7" else "other floors", false, fx, y) { others = !others } + 2
        return fx
    }

    fun swatch(c: Canvas, key: String, colour: Int, x: Int, y: Int, get: () -> Int, set: (Int) -> Unit, reset: Int, size: Int = 10) {
        Picker.swatch(c, colour, x, y, size)
        frame(c, x, y, x + size, y + size, if (picker.key == key) TEXT else if (over(x, y, x + size, y + size)) SUB else EDGE)
        hit(x, y, x + size, y + size) { if (was != key) picker.open(key, x, y, get, set, reset) }
    }

    fun time(v: Double): String {
        if (v < 60) return Grades.seconds(v)
        val m = (v / 60).toInt()
        val rest = Grades.seconds(v - m * 60)
        return "$m:" + if (rest.substringBefore('.').length < 2) "0$rest" else rest
    }

    private fun commit() {
        Controls.commit()
        typing.commit()
        picker.close()
    }

    override fun click(x: Int, y: Int, right: Boolean) {
        if (!Controls.inside(x, y)) Controls.commit()
        if (!typing.inside(x, y)) typing.commit()
        picker.commit()
        was = picker.key
        if (!picker.inside(x, y)) picker.close()
        clickAt(x, y, right)
        was = null
    }

    override fun drag(x: Int, y: Int, right: Boolean) {
        held?.invoke(x, y)
    }

    override fun release(x: Int, y: Int, right: Boolean) {
        held = null
        SplitsTable.dragging = null
    }

    override fun scroll(x: Int, y: Int, amount: Double) {
        scroll = (scroll - (amount * 20).toInt()).coerceIn(0, reach)
    }

    override fun key(code: Int, ctrl: Boolean): Boolean {
        val press = pressOf(code)
        if (Controls.editing != null) {
            Controls.key(press, code)
            return true
        }
        return typing.key(code, press) || picker.key(press)
    }

    override fun type(s: String) = Controls.type(s) || picker.type(s) || typing.type(s)

    override fun close() {
        commit()
        for (p in pages) p.close()
    }
}

class SplitsItem(
    val id: String, val name: String, val colour: Int, val on: Boolean, val graded: Boolean, val span: String,
    val rename: (String) -> Unit, val recolour: (Int) -> Unit, val toggle: () -> Unit,
    val remove: (() -> Unit)? = null,
    val spanCell: ((Canvas, Int, Int) -> Unit)? = null,
    val where: String? = null, val cycleWhere: (() -> Unit)? = null,
    val server: Boolean = true, val cyclePrio: (() -> Unit)? = null,
)

object SplitsTable {
    private const val CELL = 38
    private const val MAX_GATES = 6
    private val s = Splits
    private val m = SplitsMenu
    var dragging: String? = null

    private class Cols(val name: Int, val span: Int, val on: Int, val prio: Int, val where: Int, val gates: List<Int>)

    private fun cols(c: Canvas, items: List<SplitsItem>, where: Boolean, spanMin: Int): Cols {
        val gates = Grades.gates(s.gates.value)
        return Cols(
            maxOf(70, items.maxOfOrNull { c.width(it.name) } ?: 0) + 14,
            maxOf(spanMin, items.maxOfOrNull { c.width(it.span) } ?: 0) + 6,
            c.width("off") + 10,
            if (items.any { it.cyclePrio != null }) c.width("server") + 12 else 0,
            if (where) c.width("7 only") + 12 else 0,
            gates.map { maxOf(CELL, c.width(it.name) + 16) },
        )
    }

    fun width(c: Canvas, items: List<SplitsItem>, where: Boolean, spanMin: Int = 60): Int {
        val k = cols(c, items, where, spanMin)
        return 10 + k.name + k.span + k.on + k.prio + k.where + 2 * CELL + k.gates.sum() + 22 + c.width("slower") + 6
    }

    fun height(items: List<SplitsItem>) = 2 * ROW + 4 + items.size * ROW + 4 + ROW

    fun draw(
        c: Canvas, tx: Int, y: Int, right: Int, items: List<SplitsItem>, where: Boolean, pending: Imports.Result?,
        move: (String, Int) -> Unit, add: Pair<String, () -> Unit>?, spanMin: Int = 60, spanHead: String = "from, to",
    ) {
        val k = cols(c, items, where, spanMin)
        val times = m.table()
        val floor = times.floor
        val gates = Grades.gates(s.gates.value)
        val typing = m.typing
        val gripX = tx
        val nameX = gripX + 10
        val spanX = nameX + k.name
        val onX = spanX + k.span
        val prioX = onX + k.on
        val whereX = prioX + k.prio
        val pbX = whereX + k.where
        val medX = pbX + CELL
        val gateX = k.gates.runningFold(medX + CELL) { a, g -> a + g }
        val plusX = gateX.last()
        val slowX = plusX + 22
        var ty = y

        c.text("row", nameX, ty + ROW + 2, QUIET)
        c.text(spanHead, spanX, ty + ROW + 2, QUIET)
        if (k.prio > 0) c.text("prio", prioX, ty + ROW + 2, QUIET)
        c.text("best", pbX, ty + ROW + 2, s.pbColour.value)
        c.text("usual", medX, ty + ROW + 2, QUIET)
        for ((i, g) in gates.withIndex()) {
            val cx = gateX[i]
            m.swatch(c, "gate:$i", g.colour, cx, ty + 1, { Grades.gates(s.gates.value)[i].colour }, { v -> setGate(i) { Gate(it.name, v) } },
                Grades.gates(s.gates.default).getOrNull(i)?.colour ?: -1)
            if (!typing.draw(c, "gatename:$i", cx - 2, ty + ROW, cx + k.gates[i] - 2)) {
                c.text(g.name, cx, ty + ROW + 2, if (over(cx, ty + ROW, cx + k.gates[i] - 2, ty + 2 * ROW)) TEXT else SUB)
                hit(cx, ty + ROW, cx + k.gates[i] - 2, ty + 2 * ROW) {
                    typing.start("gatename:$i", g.name, { it != ',' && it != '=' }, 24) { t -> setGate(i) { Gate(t.trim().ifBlank { it.name }, it.colour) } }
                }
                if (gates.size > 1) hit(cx, ty + ROW, cx + k.gates[i] - 2, ty + 2 * ROW, right = true) { dropGate(i) }
            }
        }
        if (gates.size < MAX_GATES) button(c, "+", false, plusX, ty + ROW) { addGate() }
        m.swatch(c, "slower", s.slower.value, slowX, ty + 1, { s.slower.value }, { s.slower.value = it }, s.slower.default)
        c.text("slower", slowX, ty + ROW + 2, QUIET)
        ty += 2 * ROW + 4
        c.fill(tx, ty - 2, right, ty - 1, CARD_EDGE)

        val top = ty
        for ((i, r) in items.withIndex()) {
            val ry = top + i * ROW
            val dim = !r.on
            if (over(tx, ry, right, ry + ROW) || dragging == r.id) c.fill(tx, ry, right, ry + ROW, 0xFF202020.toInt())
            c.text("::", gripX + 1, ry + 2, if (dragging == r.id) TEXT else FAINT)
            hit(gripX, ry, gripX + 9, ry + ROW, drag = { _, py ->
                dragging = r.id
                move(r.id, ((py - top) / ROW).coerceIn(0, items.size - 1))
            }) {}
            m.swatch(c, "row:${r.id}", r.colour, nameX, ry + 2, { r.colour }, r.recolour, -1, 8)
            if (!typing.draw(c, "name:${r.id}", nameX + 10, ry, spanX - 2)) {
                c.text(r.name, nameX + 11, ry + 2, if (dim) FAINT else r.colour)
                hit(nameX + 10, ry, spanX - 2, ry + ROW) {
                    typing.start("name:${r.id}", r.name, { it != ':' && it != ';' }, 32) { t -> if (t.isNotBlank()) r.rename(t) }
                }
                r.remove?.let { hit(nameX + 10, ry, spanX - 2, ry + ROW, right = true, click = it) }
            }
            r.spanCell?.invoke(c, spanX, ry) ?: c.text(r.span, spanX, ry + 2, FAINT)
            button(c, if (r.on) "on" else "off", r.on, onX, ry, r.toggle)
            r.cyclePrio?.let { button(c, if (r.server) "server" else "real", false, prioX, ry, it) }
            if (where && r.cycleWhere != null) button(c, when (r.where) { "7" -> "7 only"; "not 7" -> "not 7"; else -> "all" }, false, whereX, ry, r.cycleWhere)
            if (r.id == "pace") {
                val from = Grades.pace(times)
                val picks = listOf("best" to pbX, "usual" to medX) + gates.indices.map { "g$it" to gateX[it] }
                for ((p, px) in picks) button(c, "use", from == p, px, ry) { Grades.pace(times, p) }
                continue
            }
            if (!r.graded) continue
            val found = pending?.best(floor, r.id)
            if (found != null) {
                val t = m.time(found.seconds)
                c.text(if (found.flagged) "!$t" else t, pbX, ry + 2, if (found.flagged) RED else GREEN)
            } else c.text(History.best(floor, r.id, r.server)?.let(m::time) ?: "-", pbX, ry + 2, if (dim) FAINT else s.pbColour.value)
            c.text(History.median(floor, r.id, r.server)?.let(m::time) ?: "-", medX, ry + 2, if (dim) FAINT else SUB)
            val typed = Grades.typed(times, r.id)
            for ((gi, g) in gates.withIndex()) {
                val cx = gateX[gi]
                val key = "cell:${r.id}:$gi"
                val mine = typed.getOrNull(gi)
                if (typing.draw(c, key, cx - 2, ry, cx + k.gates[gi] - 2)) continue
                val v = mine ?: Defaults.gate(floor, r.id, gi, gates.size)
                c.text(v?.let(m::time) ?: "-", cx, ry + 2, if (mine != null && !dim) g.colour else FAINT)
                hit(cx, ry, cx + k.gates[gi] - 2, ry + ROW) {
                    typing.start(key, mine?.let(Grades::seconds) ?: "", { it.isDigit() || it in ".:m " }, 12) { t ->
                        Grades.type(times, r.id, gi, Grades.parse(t))
                    }
                }
                hit(cx, ry, cx + k.gates[gi] - 2, ry + ROW, right = true) { Grades.type(times, r.id, gi, null) }
            }
        }
        ty = top + items.size * ROW + 4
        add?.let { (label, f) -> button(c, label, false, tx, ty, f) }
    }

    fun spanButtons(c: Canvas, x: Int, y: Int, labels: List<Pair<String, () -> Unit>>) {
        var bx = x
        for ((l, f) in labels) bx += button(c, l, false, bx, y, f) + 2
    }

    private fun setGate(i: Int, f: (Gate) -> Gate) {
        val g = Grades.gates(s.gates.value).toMutableList()
        if (i in g.indices) g[i] = f(g[i])
        s.gates.value = Grades.write(g)
    }

    private fun addGate() {
        val g = Grades.gates(s.gates.value)
        s.gates.value = Grades.write(g + Gate("gate ${g.size + 1}", g.lastOrNull()?.colour ?: -1))
    }

    private fun dropGate(i: Int) {
        s.gates.value = Grades.write(Grades.gates(s.gates.value).filterIndexed { j, _ -> j != i })
        for (f in Grades.floors) Grades.drop(Sets.own(f), i)
        for (st in Sets.all()) Sets.of(st.name)?.let { Grades.drop(it, i) }
        m.picker.close()
    }

    fun fillMine(ids: List<Pair<String, Boolean>>): String {
        val t = m.table()
        val floor = t.floor
        val n = Grades.gates(s.gates.value).size
        var filled = 0
        for ((id, server) in ids) {
            val v = History.of(floor, id)?.samples?.map { if (server) it.second / 20.0 else it.first / 1000.0 }?.sorted() ?: continue
            if (v.size < 5) continue
            for (i in 0 until n) {
                val p = if (n <= 1) 50 else 10 + i * 65 / (n - 1)
                Grades.type(t, id, i, Math.round(v[((v.size - 1) * p / 100.0).roundToInt()] * 100) / 100.0)
            }
            filled++
        }
        return if (filled == 0) "no row has 5 $floor runs" else "$filled rows filled"
    }

    fun clearFloor(ids: List<String>) {
        val t = m.table()
        for (id in ids) for (i in 0 until MAX_GATES) Grades.type(t, id, i, null)
    }
}
