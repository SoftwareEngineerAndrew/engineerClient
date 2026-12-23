package adm.features.splits

import adm.line.Moment

class Span(val ticks: Int, val ms: Long, val live: Boolean, val fromTick: Int, val fromMs: Long, val sure: Boolean = true)

object Spans {
    val moments = listOf("open", "blood", "portal", "boss", "maxor", "storm", "terms", "goldor", "necron", "dragons", "end")

    private val labels = mapOf(
        "open" to "start", "blood" to "blood open", "portal" to "blood clear", "boss" to "boss entry",
        "maxor" to "Maxor", "storm" to "Storm", "terms" to "Terminals", "goldor" to "Goldor",
        "necron" to "Necron", "dragons" to "Dragons", "end" to "end",
    )

    fun label(m: String) = labels[m] ?: m

    fun of(from: String, to: String, t: List<Moment>, floor: String, nowTick: Int, nowMs: Long): Span? {
        val a = t.firstOrNull { it.what == from } ?: return null
        val b = end(from, to, t, floor)
        val gone = if (b == null) t.any { it.what == "away" && it.tick >= a.tick }
        else t.any { it.what == "away" && it.tick in a.tick..b.tick }
        if (b != null) return Span(maxOf(0, b.tick - a.tick), maxOf(0, b.ms - a.ms), false, a.tick, a.ms, a.sure && b.sure && !gone)
        if (t.lastOrNull()?.what == "end") return null
        return Span(maxOf(0, nowTick - a.tick), maxOf(0, nowMs - a.ms), true, a.tick, a.ms, a.sure && !gone)
    }

    fun end(from: String, to: String, t: List<Moment>, floor: String): Moment? {
        val b = t.firstOrNull { it.what == to }
        if (b != null) return b
        if (to == "dragons" && floor == "F7") return t.firstOrNull { it.what == "end" }
        val a = t.firstOrNull { it.what == from } ?: return null
        return t.firstOrNull { it.what == "end" && it.tick >= a.tick }
    }
}
