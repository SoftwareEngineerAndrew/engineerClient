package adm.features.splits

import adm.kit.Setting
import adm.kit.menu.Canvas
import adm.kit.menu.EditorUi.CARD_EDGE
import adm.kit.menu.EditorUi.Controls
import adm.kit.menu.EditorUi.FAINT
import adm.kit.menu.EditorUi.QUIET
import adm.kit.menu.EditorUi.ROW
import adm.kit.menu.EditorUi.button

object CardEditor : SplitsPage {
    private const val PAD = 10
    private val s = Splits
    private val m = SplitsMenu
    private var scene = 0

    private val settings: List<Setting<*>>
        get() = listOf(s.cardShow, s.cardClock, s.cardParts, s.cardNames, s.cardDecimals, s.cardGrade, s.cardChat, s.cardBackground)

    private fun ids() = s.cardRows.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }

    override fun draw(c: Canvas, w: Int, h: Int) {
        val samples = Sample.all.filter { it.view.t.any { m -> m.what == "end" } }.ifEmpty { Sample.all }
        if (samples.isEmpty()) return
        val sample = samples[scene % samples.size]
        val (cw, ch) = drawPreviewTable(SplitsEditor.Measure(c), Card.table(sample.view, true))
        val rows = s.rowList().filter { !it.special }
        val left = maxOf(260, cw + 8)
        val rightW = 230
        val chipsH = (rows.size + 3) / 4 * (ROW + 2)
        val rightH = settings.sumOf { SplitsEditor.height(it) } + 8 + ROW + chipsH + 8
        val panelW = 2 * PAD + left + 16 + rightW
        val panelH = 2 * PAD + ROW + 9 + maxOf(ch + 8 + ROW + 4, rightH)
        val (x0, y0) = m.panel(c, w, h, panelW, panelH)
        val right = x0 + panelW - PAD

        var y = y0 + PAD
        m.tabs(c, x0 + PAD, y, right)
        y += ROW + 4
        c.fill(x0 + PAD, y, right, y + 1, CARD_EDGE)
        y += 5

        val lx = x0 + PAD
        c.fill(lx, y, lx + left, y + ch + 8, 0x40000000)
        c.push()
        c.move((lx + 4).toFloat(), (y + 4).toFloat())
        drawPreviewTable(c, Card.table(sample.view, true))
        c.pop()
        val by = y + ch + 10
        val bw = button(c, "scramble", false, lx, by) { scene++ }
        c.text(sample.name, lx + bw + 6, by + 2, FAINT)

        val rx = lx + left + 16
        var ry = y
        for (st in settings) {
            Controls.row(c, st, rx, ry, right)
            ry += SplitsEditor.height(st)
        }
        ry += 8
        c.text("rows", rx, ry + 2, QUIET)
        ry += ROW
        val on = ids()
        var cx = rx
        for (r in rows) {
            val cw2 = c.width(r.name) + 8
            if (cx + cw2 > right) {
                cx = rx
                ry += ROW + 2
            }
            cx += button(c, r.name, r.id in on, cx, ry) {
                val now = ids()
                s.cardRows.value = (if (r.id in now) now - r.id else rows.map { it.id }.filter { it in now || it == r.id }).joinToString(",")
            } + 2
        }
    }
}
