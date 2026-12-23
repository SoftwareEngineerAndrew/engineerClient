package adm.features.splits

import adm.kit.TableHud.Clock
import adm.kit.TableHud.Piece
import adm.kit.TableHud.Table

object Card {
    private val s = Splits
    private const val HEAD = 0xFFFFFFFF.toInt()
    private const val SUB = 0xFF9A9A9A.toInt()
    private const val DULL = 0xFF707070.toInt()
    private const val LAG = 0xFFFFAA55.toInt()

    private fun bestServer(split: String) = split != "open" && split != "terms"

    fun clock(split: String): Boolean = when (s.cardClock.value) {
        "real" -> false
        "server" -> true
        else -> bestServer(split)
    }

    private fun time(span: Span, server: Boolean): String {
        val ms = if (server) span.ticks * 50L else span.ms
        val dec = s.cardDecimals.value.toInt()
        return Clock.time(ms, Look.style(), dec, dec, s.minutes.value, false)
    }

    fun table(v: Splits.View, preview: Boolean = false): Table {
        val ids = s.cardRows.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        val all = s.rowList().filter { !it.special && it.fits(v.floor) && it.id in ids }
        val rows = mutableListOf<List<List<Piece>>>()
        val total = Spans.of("open", "end", v.t, v.floor, v.tick, v.ms)
        val lag = if (v.lag > 0) "  lag ${Look.formatMs(v.lag, false)}" else ""
        val head = listOf(
            listOf(Piece(v.floor.ifEmpty { "Run" }, HEAD)),
            listOf(Piece(total?.let { time(it, clock("total")) } ?: "-", HEAD)),
            listOf(Piece(lag, LAG)),
        )
        rows += head
        val showParts = s.cardParts.value
        val showNames = s.cardNames.value
        val grade = s.cardGrade.value
        for (r in all) {
            if (r.id == "total") continue
            val sp = Spans.of(r.from, r.to, v.t, v.floor, v.tick, v.ms) ?: continue
            val srv = clock(r.id)
            val g = if (grade) s.gradeOf(v.floor, r, sp, srv) else null
            val tcol = g?.colour ?: HEAD
            val parts = if (!showParts || r.id !in Subs.splits) emptyList()
            else Subs.of(r, s.subList(r.id), v.t, v.floor, v.tick, v.ms, ahead = false, skipEmpty = s.subSkip.getValue(r.id).value)
            val detail = if (parts.isEmpty()) emptyList() else parts.flatMapIndexed { i, p ->
                val pg = if (grade) s.partGrade(v.floor, p.sub, p.span, srv) else null
                val who = if (showNames && p.who.isNotEmpty()) " ${p.who}" else ""
                val sep = if (i == 0) "" else "  "
                listOf(
                    Piece("$sep${p.sub.name} ", SUB),
                    Piece(time(p.span, srv), pg?.colour ?: DULL),
                ) + if (who.isNotEmpty()) listOf(Piece(who, DULL)) else emptyList()
            }
            rows += listOf(
                listOf(Piece(r.name, r.colour)),
                listOf(Piece(time(sp, srv), tcol)),
                detail,
            )
        }
        return Table(
            rows, emptyList(), listOf("left", "right", "left"),
            pad = 4, gap = 8, lineGap = 1, shadow = s.shadow.value, background = s.cardBackground.value, bar = false, bars = emptyList(),
        )
    }

    fun chatLines(v: Splits.View): List<List<Piece>> {
        val t = table(v)
        return t.rows.map { r ->
            val out = mutableListOf<Piece>()
            for ((i, cell) in r.withIndex()) {
                if (cell.isEmpty()) continue
                if (i > 0) out += Piece("  ", DULL)
                out += cell
            }
            out
        }
    }
}
