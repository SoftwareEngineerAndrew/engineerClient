package adm.features.splits

import adm.line.Moment

class Sub(val id: String, var at: String, var name: String, var colour: Int, var on: Boolean, var custom: Boolean = false) {
    fun copy() = Sub(id, at, name, colour, on, custom)
}

class Part(val sub: Sub, val span: Span, val who: String = "", val count: String = "")

object Subs {
    val splits = listOf("open", "maxor", "terms")
    val titles = mapOf("open" to "Blood Open", "maxor" to "Maxor", "terms" to "Terminals")

    val marks = mapOf(
        "open" to (1..6).flatMap { i -> listOf("key$i" to "key $i", "door$i" to "door $i") } + listOf("bloodkey" to "blood key"),
        "maxor" to listOf(
            "crystal1" to "crystal 1 pickup", "crystal2" to "crystal 2 pickup", "placed1" to "crystal 1 placed",
            "placed2" to "crystal 2 placed", "laser1" to "laser 1", "hit1" to "stun 1",
            "crystal3" to "crystal 3 pickup", "crystal4" to "crystal 4 pickup", "placed3" to "crystal 3 placed",
            "placed4" to "crystal 4 placed", "laser2" to "laser 2", "hit2" to "stun 2",
        ),
        "terms" to listOf(
            "full1" to "S1 terms done", "section1" to "S1 done", "full2" to "S2 terms done", "section2" to "S2 done",
            "full3" to "S3 terms done", "section3" to "S3 done", "full4" to "S4 terms done",
        ),
    )

    private val names = marks.values.flatten().toMap()
    fun label(split: String, at: String) = if (at.isEmpty()) "start" else names[at] ?: at

    private val rooms = listOf(
        Sub("open.room1", "", "Room 1", 0xFF9BD8D8.toInt(), true),
        Sub("open.room2", "door1", "Room 2", 0xFF9BD8D8.toInt(), true),
        Sub("open.room3", "door2", "Room 3", 0xFF9BD8D8.toInt(), true),
        Sub("open.room4", "door3", "Room 4", 0xFF9BD8D8.toInt(), true),
        Sub("open.room5", "door4", "Room 5", 0xFF9BD8D8.toInt(), true),
        Sub("open.room6", "door5", "Room 6", 0xFF9BD8D8.toInt(), true),
    )

    private val withKeys = listOf(
        Sub("open.find1", "", "Room 1", 0xFF9BD8D8.toInt(), true),
        Sub("open.key1", "key1", "Key 1 -> door", 0xFF7FB3B3.toInt(), true),
        Sub("open.find2", "door1", "Room 2", 0xFF9BD8D8.toInt(), true),
        Sub("open.key2", "key2", "Key 2 -> door", 0xFF7FB3B3.toInt(), true),
        Sub("open.find3", "door2", "Room 3", 0xFF9BD8D8.toInt(), true),
        Sub("open.key3", "key3", "Key 3 -> door", 0xFF7FB3B3.toInt(), true),
        Sub("open.find4", "door3", "Room 4", 0xFF9BD8D8.toInt(), true),
        Sub("open.key4", "key4", "Key 4 -> door", 0xFF7FB3B3.toInt(), true),
        Sub("open.find5", "door4", "Room 5", 0xFF9BD8D8.toInt(), true),
        Sub("open.key5", "key5", "Key 5 -> door", 0xFF7FB3B3.toInt(), true),
        Sub("open.find6", "door5", "Room 6", 0xFF9BD8D8.toInt(), true),
        Sub("open.key6", "key6", "Key 6 -> door", 0xFF7FB3B3.toInt(), true),
        Sub("open.blood", "bloodkey", "Blood door", 0xFFD98B8B.toInt(), true),
    )

    private val maxorShort = listOf(
        Sub("maxor.stun1", "", "Stun 1", 0xFFD4A5D9.toInt(), true),
        Sub("maxor.cooldown", "hit1", "Stun 2", 0xFFD4A5D9.toInt(), true),
        Sub("maxor.kill", "hit2", "Kill", 0xFFE6A59B.toInt(), true),
    )

    private val maxorDetailed = listOf(
        Sub("maxor.crystals", "", "Crystals 1", 0xFFD4A5D9.toInt(), true),
        Sub("maxor.lure", "laser1", "Lure 1", 0xFFE3C89B.toInt(), true),
        Sub("maxor.crystals2", "hit1", "Crystals 2", 0xFFD4A5D9.toInt(), true),
        Sub("maxor.lure2", "laser2", "Lure 2", 0xFFE3C89B.toInt(), true),
        Sub("maxor.kill", "hit2", "Kill", 0xFFE6A59B.toInt(), true),
    )

    private val sections = listOf(
        Sub("terms.s1", "", "S1", 0xFFF2D08B.toInt(), true),
        Sub("terms.s2", "section1", "S2", 0xFFF2D08B.toInt(), true),
        Sub("terms.s3", "section2", "S3", 0xFFF2D08B.toInt(), true),
        Sub("terms.s4", "section3", "S4", 0xFFF2D08B.toInt(), true),
    )

    private val withGates = listOf(
        Sub("terms.t1", "", "S1 terms", 0xFFF2D08B.toInt(), true),
        Sub("terms.g1", "full1", "S1 gate", 0xFFBA9E68.toInt(), true),
        Sub("terms.t2", "section1", "S2 terms", 0xFFF2D08B.toInt(), true),
        Sub("terms.g2", "full2", "S2 gate", 0xFFBA9E68.toInt(), true),
        Sub("terms.t3", "section2", "S3 terms", 0xFFF2D08B.toInt(), true),
        Sub("terms.g3", "full3", "S3 gate", 0xFFBA9E68.toInt(), true),
        Sub("terms.s4", "section3", "S4", 0xFFF2D08B.toInt(), true),
    )

    val defaults = mapOf("open" to rooms, "maxor" to maxorShort, "terms" to sections)

    val presets = mapOf(
        "open" to listOf("rooms" to rooms, "with keys" to withKeys),
        "maxor" to listOf("stuns" to maxorShort, "crystals & lure" to maxorDetailed),
        "terms" to listOf("sections" to sections, "with gates" to withGates),
    )

    private fun moment(at: String, start: Moment, t: List<Moment>): Moment? {
        if (at.isEmpty()) return start
        val parts = at.split('+')
        val base = parts[0]
        val plus = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val n = base.takeLastWhile { it.isDigit() }.toIntOrNull() ?: 1
        val kind = base.dropLastWhile { it.isDigit() }
        val m = t.asSequence().filter { it.what == kind && it.tick >= start.tick }.drop(n - 1).firstOrNull() ?: return null
        return if (plus == 0) m else Moment(m.tick + plus, m.ms + plus * 50L, kind, sure = m.sure)
    }

    fun of(
        row: Row, subs: List<Sub>, t: List<Moment>, floor: String, nowTick: Int, nowMs: Long,
        ahead: Boolean, skipEmpty: Boolean,
    ): List<Part> {
        val start = t.firstOrNull { it.what == row.from } ?: return emptyList()
        val end = Spans.end(row.from, row.to, t, floor)
        val over = end != null || t.lastOrNull()?.what == "end"
        val hits = subs.map { it to moment(it.at, start, t)?.takeIf { m -> end == null || m.tick <= end.tick } }
        val out = mutableListOf<Part>()
        for (i in hits.indices) {
            val (sub, a) = hits[i]
            if (!sub.on || a == null) continue
            val b = hits.drop(i + 1).firstNotNullOfOrNull { it.second } ?: end
            val gone = if (b == null) t.any { it.what == "away" && it.tick >= a.tick }
            else t.any { it.what == "away" && it.tick in a.tick..b.tick }
            if (b != null) {
                val ticks = maxOf(0, b.tick - a.tick)
                val ms = maxOf(0, b.ms - a.ms)
                if (skipEmpty && ticks == 0 && b.what != row.to) continue
                out += Part(sub, Span(ticks, ms, false, a.tick, a.ms, a.sure && b.sure && !gone), b.who, count(row.id, a, b, t))
            } else if (!over) {
                out += Part(sub, Span(maxOf(0, nowTick - a.tick), maxOf(0, nowMs - a.ms), true, a.tick, a.ms, a.sure && !gone), "", count(row.id, a, null, t))
            }
        }
        if (ahead && !over) for ((sub, a) in hits) if (sub.on && a == null) out += Part(sub, Span(0, 0, false, 0, 0, false))
        return out
    }

    private fun count(split: String, a: Moment, b: Moment?, t: List<Moment>): String = when (split) {
        "terms" -> t.lastOrNull { it.what == "term" && it.tick >= a.tick && (b == null || it.tick <= b.tick) }?.who?.substringAfter(' ') ?: ""
        "maxor" -> t.lastOrNull { it.what == "placed" && it.tick >= a.tick && (b == null || it.tick <= b.tick) }?.who ?: ""
        else -> ""
    }

    fun read(s: String): List<Sub> = s.split(';').mapNotNull { entry ->
        val p = entry.split(':')
        if (p.size < 5) return@mapNotNull null
        Sub(p[0], p[1], p[2], p[3].toLongOrNull(16)?.toInt() ?: -1, p[4] == "1", p.getOrElse(5) { "0" } == "1")
    }

    fun write(subs: List<Sub>) = subs.joinToString(";") {
        "${it.id}:${it.at}:${it.name}:${it.colour.toUInt().toString(16).padStart(8, '0')}:${if (it.on) 1 else 0}:${if (it.custom) 1 else 0}"
    }
}
