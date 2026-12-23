package adm.features.splits

import adm.kit.Setting
import adm.kit.menu.Canvas
import adm.kit.menu.EditorUi.CARD_EDGE
import adm.kit.menu.EditorUi.Controls
import adm.kit.menu.EditorUi.FAINT
import adm.kit.menu.EditorUi.GREEN
import adm.kit.menu.EditorUi.QUIET
import adm.kit.menu.EditorUi.ROW
import adm.kit.menu.EditorUi.button
import adm.kit.menu.EditorUi.fit
import kotlin.math.roundToInt

object SubsEditor : SplitsPage {
    private const val PAD = 10
    private val s = Splits
    private val m = SplitsMenu
    private var split = "maxor"
    private var scene = 0
    private var at = 0
    private var note = ""
    private val moments = listOf("at its end" to 1.0, "a third in" to 1 / 3.0, "two thirds in" to 2 / 3.0)

    private fun subs() = s.subList(split)

    private fun edit(f: (MutableList<Sub>) -> Unit) {
        val list = subs().map { it.copy() }.toMutableList()
        f(list)
        s.subRows.getValue(split).value = Subs.write(list)
    }

    private fun change(id: String, f: (Sub) -> Unit) = edit { l -> l.firstOrNull { it.id == id }?.let(f) }

    private fun row() = s.rowList().firstOrNull { it.id == split } ?: Rows.adm.first { it.id == split }

    private fun items(): List<SplitsItem> {
        val marks = listOf("") + (Subs.marks[split]?.map { it.first } ?: emptyList())
        return subs().map { sub ->
            SplitsItem(
                sub.id, sub.name, sub.colour, sub.on, true, "from " + Subs.label(split, sub.at),
                rename = { t -> change(sub.id) { it.name = t } },
                recolour = { v -> change(sub.id) { it.colour = v } },
                toggle = { change(sub.id) { it.on = !it.on } },
                remove = if (sub.custom) ({ edit { l -> l.removeAll { it.id == sub.id } } }) else null,
                spanCell = if (sub.custom) ({ c, x, y ->
                    SplitsTable.spanButtons(c, x, y, listOf("from " + Subs.label(split, sub.at) to {
                        change(sub.id) { it.at = marks[(marks.indexOf(it.at) + 1) % marks.size] }
                    }))
                }) else null,
                server = s.partServer(split),
            )
        }
    }

    override fun swatches() = subs().map { it.colour } + Grades.gates(s.gates.value).map { it.colour }

    private fun groups(): List<Pair<String, List<Setting<*>>>> = listOf(
        "where" to listOf(s.subShow, s.subWhen, s.subWhich, s.subAhead).map { it.getValue(split) },
        "look" to listOf(s.subClock, s.subColour, s.subPrefix, s.subGrade, s.subSkip).map { it.getValue(split) },
        "extras" to listOf(s.subCount, s.subWho, s.subMine, s.subChat).map { it.getValue(split) },
    )

    private fun view(sample: Sample): Splits.View {
        val v = sample.view
        val f = moments[at].second
        if (f >= 1.0) return v
        val r = row()
        val a = v.t.firstOrNull { it.what == r.from } ?: return v
        val e = Spans.end(r.from, r.to, v.t, v.floor)
        val (et, ems) = if (e == null || e.tick > v.tick) v.tick to v.ms else e.tick to e.ms
        val tick = a.tick + ((et - a.tick) * f).toInt()
        return Splits.View(v.floor, v.t.filter { it.tick <= tick }, tick, a.ms + ((ems - a.ms) * f).toLong(), v.lag)
    }

    private fun preview(c: Canvas, scale: Float, v: Splits.View): Pair<Int, Int> {
        val r = row()
        val span = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms)
        val lines = listOfNotNull(span?.let { Line(r, it, s.gradeOf(v.floor, r, it), s.best(v.floor, r)) }) + s.partLines(v, r, span, true)
        c.push()
        c.zoom(scale)
        val size = drawPreviewTable(c, Look.table(lines, Look.widest(listOf(r) + subs().filter { it.on }.map { s.partRow(r, it) }), freeze = true))
        c.pop()
        return size
    }

    override fun draw(c: Canvas, w: Int, h: Int) {
        val items = items()
        val samples = Sample.all.filter { it.view.t.any { m -> m.what == row().from } }.ifEmpty { Sample.all }
        if (samples.isEmpty()) return
        val sample = samples[scene % samples.size]
        val v = view(sample)
        val scale = s.hudScale.value.toFloat()
        val (pw, ph) = preview(SplitsEditor.Measure(c), scale, v)
        val left = maxOf(230, (pw * scale).roundToInt() + 8)
        val previewH = maxOf((ph * scale).roundToInt(), 9 * 4) + 4
        val tableW = SplitsTable.width(c, items, false, c.width("from crystal 1 placed") + 8)
        val panelW = 2 * PAD + left + 16 + tableW
        val groups = groups()
        val leftH = previewH + ROW + 8 + groups.sumOf { (_, l) -> ROW + l.size * ROW + 4 }
        val panelH = 2 * PAD + 2 * ROW + 12 + maxOf(leftH, 2 * ROW + 8 + SplitsTable.height(items))
        val (x0, y0) = m.panel(c, w, h, panelW, panelH)
        val right = x0 + panelW - PAD

        var y = y0 + PAD
        m.tabs(c, x0 + PAD, y, right)
        y += ROW + 4
        c.fill(x0 + PAD, y, right, y + 1, CARD_EDGE)
        y += 5
        var x = x0 + PAD
        c.text("split", x, y + 2, QUIET)
        x += c.width("split") + 6
        for (id in Subs.splits) {
            x += button(c, Subs.titles[id] ?: id, id == split, x, y) {
                split = id
                scene = 0
                note = ""
            }
            if (s.subShow.getValue(id).value != "off") c.fill(x - 3, y + 1, x - 1, y + 3, GREEN)
            x += 2
        }
        y += ROW + 4
        c.fill(x0 + PAD, y, right, y + 1, CARD_EDGE)
        y += 4

        val lx = x0 + PAD
        var ly = y
        c.fill(lx, ly, lx + left, ly + previewH, 0x40000000)
        c.push()
        c.move((lx + 2).toFloat(), (ly + 2).toFloat())
        preview(c, scale, v)
        c.pop()
        ly += previewH + 2
        var bx = lx
        bx += button(c, "scramble", false, bx, ly) { scene++ } + 2
        bx += button(c, moments[at].first, at > 0, bx, ly) { at = (at + 1) % moments.size } + 6
        c.text(fit(c, sample.name, lx + left - bx), bx, ly + 2, FAINT)
        ly += ROW + 6
        for ((name, list) in groups) {
            c.text(name, lx, ly + 2, QUIET)
            ly += ROW
            for (st in list) {
                Controls.row(c, st, lx + 6, ly, lx + left)
                ly += ROW
            }
            ly += 4
        }

        val tx = lx + left + 16
        var ty = y
        val title = Subs.titles[split] ?: split
        var fx = m.floors(c, tx, ty) + 4
        fx += button(c, "fill from my runs", false, fx, ty) { note = SplitsTable.fillMine(subs().map { it.id to s.partServer(split) }) } + 2
        button(c, "fill from everyone", false, fx, ty) {
            SplitsTable.clearFloor(subs().map { it.id })
            note = "${m.floor} $title reset"
        }
        ty += ROW + 2
        fx = tx
        c.text("preset", fx, ty + 2, QUIET)
        fx += c.width("preset") + 6
        val now = s.subRows.getValue(split).value
        for ((name, list) in Subs.presets[split].orEmpty()) {
            val text2 = Subs.write(list)
            fx += button(c, name, now == text2, fx, ty) {
                s.subRows.getValue(split).value = text2
                note = name
            } + 2
        }
        fx += 4
        c.text(fit(c, note, right - fx), fx, ty + 2, FAINT)
        ty += ROW + 6
        SplitsTable.draw(c, tx, ty, right, items, false, null, ::move, "+ part" to ::add,
            c.width("from crystal 1 placed") + 8, "starts at")
    }

    private fun move(id: String, to: Int) = edit { l ->
        val i = l.indexOfFirst { it.id == id }
        if (i < 0 || i == to) return@edit
        l.add(to, l.removeAt(i))
    }

    private fun add() = edit { l ->
        val id = generateSequence(1) { it + 1 }.map { "$split.my$it" }.first { n -> l.none { it.id == n } }
        l += Sub(id, Subs.marks[split]?.firstOrNull()?.first ?: "", "Part", -1, true, custom = true)
    }

    override fun close() {
        note = ""
    }
}
