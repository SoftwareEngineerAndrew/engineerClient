package adm.features.splits

import adm.kit.Setting
import adm.kit.menu.Canvas
import adm.kit.menu.EditorUi.CARD_EDGE
import adm.kit.menu.EditorUi.Controls
import adm.kit.menu.EditorUi.FAINT
import adm.kit.menu.EditorUi.QUIET
import adm.kit.menu.EditorUi.ROW
import adm.kit.menu.EditorUi.button
import adm.kit.menu.EditorUi.fit
import kotlin.math.roundToInt

object SplitsEditor : SplitsPage {
    private const val PAD = 10
    private val s = Splits
    private val m = SplitsMenu
    private var scene = 0
    private var pending: Imports.Result? = null
    private var note = ""

    private val whereOrder = listOf("all", "7", "not 7")

    class Measure(private val c: Canvas) : Canvas {
        override fun fill(x1: Int, y1: Int, x2: Int, y2: Int, colour: Int) {}
        override fun text(s: String, x: Int, y: Int, colour: Int, shadow: Boolean) {}
        override fun width(s: String) = c.width(s)
        override val line get() = c.line
    }

    fun height(st: Setting<*>) = Controls.rowHeight(st)

    private fun rows() = s.rowList()

    private fun edit(f: (MutableList<Row>) -> Unit) {
        val list = rows().map { it.copy() }.toMutableList()
        f(list)
        s.rows.value = Rows.write(list)
    }

    private fun change(id: String, f: (Row) -> Unit) = edit { l -> l.firstOrNull { it.id == id }?.let(f) }

    private fun items(): List<SplitsItem> {
        val moments = Spans.moments
        return rows().map { r ->
            val custom = r.id.startsWith("my")
            SplitsItem(
                r.id, r.name, r.colour, r.on, !r.special, Rows.spanText(r),
                rename = { t -> change(r.id) { it.name = t } },
                recolour = { v -> change(r.id) { it.colour = v } },
                toggle = { change(r.id) { it.on = !it.on } },
                remove = if (custom) ({ edit { l -> l.removeAll { it.id == r.id } } }) else null,
                spanCell = if (custom) ({ c, x, y ->
                    SplitsTable.spanButtons(c, x, y, listOf(
                        Spans.label(r.from) to {
                            change(r.id) { it.from = moments[(moments.indexOf(it.from) + 1) % (moments.size - 1)] }
                        },
                        Spans.label(r.to) to {
                            change(r.id) { it.to = moments[((moments.indexOf(it.to).coerceAtLeast(1)) % (moments.size - 1)) + 1] }
                        },
                    ))
                }) else null,
                where = r.where,
                cycleWhere = if (r.special) null else ({
                    change(r.id) { it.where = whereOrder[(whereOrder.indexOf(it.where) + 1) % whereOrder.size] }
                }),
                server = s.rowServer(r),
                cyclePrio = if (r.special) null else ({
                    change(r.id) { it.clock = if (s.rowServer(it)) "real" else "server" }
                }),
            )
        }
    }

    override fun swatches() = rows().map { it.colour } + Grades.gates(s.gates.value).map { it.colour } +
        listOf(s.slower.value, s.pbColour.value, s.timeColour.value, s.secondColour.value)

    private fun groups(): List<Pair<String, List<Setting<*>>>> = listOf(
        "display" to listOf(s.show, s.after, s.clock, s.prio, s.format, s.minutes, s.decimals, s.minuteDecimals),
        "style" to listOf(s.brackets, s.sep, s.align, s.pad, s.gap, s.lineGap, s.shadow, s.bar, s.background, s.timeColour, s.secondColour, s.colourTime, s.pbColour, s.hudScale),
        "extras" to listOf(s.diff, s.bests, s.chat, s.boss, s.currentHud),
    )

    override fun draw(c: Canvas, w: Int, h: Int) {
        val items = items()
        val samples = Sample.all.ifEmpty { return }
        val sample = samples[scene % samples.size]
        val scale = s.hudScale.value.toFloat()
        val previewTable = s.build(sample.view, preview = true)
        val (pw, ph) = drawPreviewTable(Measure(c), previewTable)
        val left = maxOf(250, (pw * scale).roundToInt() + 8)
        val previewH = maxOf((ph * scale).roundToInt(), 9 * 6) + 4
        val tableW = SplitsTable.width(c, items, where = true, spanMin = 92)
        val panelW = 2 * PAD + left + 16 + tableW
        val groups = groups()
        val leftH = previewH + ROW + 8 + groups.sumOf { (_, l) -> ROW + l.sumOf(::height) + 4 }
        val rightTopH = 2 * ROW + 8 + if (pending != null) ROW + 4 else 0
        val panelH = 2 * PAD + ROW + 9 + maxOf(leftH, rightTopH + SplitsTable.height(items))
        val (x0, y0) = m.panel(c, w, h, panelW, panelH)
        val right = x0 + panelW - PAD

        var y = y0 + PAD
        m.tabs(c, x0 + PAD, y, right)
        y += ROW + 4
        c.fill(x0 + PAD, y, right, y + 1, CARD_EDGE)
        y += 5

        // Left column: live scaled preview + settings groups
        val lx = x0 + PAD
        var ly = y
        c.fill(lx, ly, lx + left, ly + previewH, 0x40000000)
        c.push()
        c.move((lx + 2).toFloat(), (ly + 2).toFloat())
        c.zoom(scale)
        drawPreviewTable(c, previewTable)
        c.pop()
        ly += previewH + 2
        var bx = lx
        bx += button(c, "scramble", false, bx, ly) { scene++ } + 6
        c.text(fit(c, "${sample.name} (${sample.view.floor})", lx + left - bx), bx, ly + 2, FAINT)
        ly += ROW + 6
        for ((name, list) in groups) {
            c.text(name, lx, ly + 2, QUIET)
            ly += ROW
            for (st in list) {
                Controls.row(c, st, lx + 6, ly, lx + left)
                ly += height(st)
            }
            ly += 4
        }

        // Right column: floor/set bar, preset buttons, actions, and editable splits table
        val tx = lx + left + 16
        var ty = y
        var fx = m.floors(c, tx, ty) + 4
        fx += button(c, "fill from my runs", false, fx, ty) { note = SplitsTable.fillMine(rows().filter { !it.special }.map { it.id to s.rowServer(it) }) } + 2
        fx += button(c, "fill from everyone", false, fx, ty) {
            SplitsTable.clearFloor(rows().filter { !it.special }.map { it.id })
            note = "${m.floor} reset"
        } + 2
        button(c, "import PBs", pending != null, fx, ty) {
            val res = Imports.scan()
            if (res.found.isEmpty()) {
                pending = null
                note = "no PBs found"
            } else {
                pending = res
                note = "${res.found.size} PBs (${res.sources.joinToString(", ")})"
            }
        }
        ty += ROW + 2

        pending?.let { res ->
            var ix = tx
            val flagged = res.found.count { it.flagged }
            ix += button(c, "apply", false, ix, ty) {
                Imports.apply(res, includeFlagged = false)
                pending = null
                note = "imported PBs"
            } + 2
            if (flagged > 0) {
                ix += button(c, "apply all ($flagged!)", false, ix, ty) {
                    Imports.apply(res, includeFlagged = true)
                    pending = null
                    note = "imported all PBs"
                } + 2
            }
            button(c, "cancel", false, ix, ty) { pending = null; note = "" }
            ty += ROW + 4
        }

        fx = tx
        c.text("style", fx, ty + 2, QUIET)
        fx += c.width("style") + 6
        for (opt in s.style.options) {
            fx += button(c, opt, s.style.value == opt, fx, ty) {
                s.style.pick(opt)
                note = opt
            } + 2
        }
        fx += 6
        c.text(fit(c, note, right - fx), fx, ty + 2, FAINT)
        ty += ROW + 6

        SplitsTable.draw(c, tx, ty, right, items, where = true, pending = pending, move = ::move, add = "+ split" to ::add, spanMin = 92)
    }

    private fun move(id: String, to: Int) = edit { l ->
        val i = l.indexOfFirst { it.id == id }
        if (i < 0 || i == to) return@edit
        l.add(to, l.removeAt(i))
    }

    private fun add() = edit { l ->
        val id = generateSequence(1) { it + 1 }.map { "my$it" }.first { n -> l.none { it.id == n } }
        l += Row(id, "Split", "open", "boss", -1, true)
    }

    override fun close() {
        pending = null
        note = ""
    }
}
