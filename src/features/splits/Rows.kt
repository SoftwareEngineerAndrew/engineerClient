package adm.features.splits

import adm.kit.TableHud

class Row(
    val id: String, var name: String, var from: String, var to: String, var colour: Int, var on: Boolean,
    var where: String = "all", var clock: String = "",
) {
    val special get() = from.isEmpty()
    fun fits(floor: String) = when (where) {
        "7" -> floor == "F7" || floor == "M7"
        "not 7" -> floor != "F7" && floor != "M7"
        else -> true
    }
    fun copy() = Row(id, name, from, to, colour, on, where, clock)
}

// Visual style credit: Row color palettes inspired by Odin by odtheking (github.com/odtheking/Odin), Devonian by Synnerz (github.com/Synnerz/devonian), and Skytils by the Skytils team (github.com/Skytils/SkytilsMod). Clean-room implementation.
object Rows {
    private val specials = mapOf("pace" to "pace", "lag" to "lag", "total" to "total")

    val adm = listOf(
        Row("open", "Blood Open", "open", "blood", 0xFF9BD8D8.toInt(), true),
        Row("blood", "Blood Clear", "blood", "portal", 0xFFC5B4E3.toInt(), true),
        Row("portal", "Portal", "portal", "boss", 0xFFE3C89B.toInt(), true),
        Row("enter", "Boss Entry", "open", "boss", 0xFFAEC6CF.toInt(), false),
        Row("boss", "Boss", "boss", "end", 0xFFB5E3B5.toInt(), true, "not 7"),
        Row("maxor", "Maxor", "maxor", "storm", 0xFFD4A5D9.toInt(), true, "7"),
        Row("storm", "Storm", "storm", "terms", 0xFF9BC2E6.toInt(), true, "7"),
        Row("terms", "Terminals", "terms", "goldor", 0xFFF2D08B.toInt(), true, "7"),
        Row("goldor", "Goldor", "goldor", "necron", 0xFFE6A59B.toInt(), true, "7"),
        Row("necron", "Necron", "necron", "dragons", 0xFFD98B8B.toInt(), true, "7"),
        Row("dragons", "Dragons", "dragons", "end", 0xFFA3E3C2.toInt(), true, "7"),
        Row("total", "Total", "open", "end", 0xFFD4D4D4.toInt(), true),
        Row("lag", "Time Lost", "", "", 0xFF8A8A8A.toInt(), true),
        Row("pace", "Pace", "", "", 0xFFD4D4D4.toInt(), false),
    )

    val odin = listOf(
        Row("open", "Blood Open", "open", "blood", TableHud.code('2'), true),
        Row("blood", "Blood Clear", "blood", "portal", TableHud.code('b'), true),
        Row("portal", "Portal", "portal", "boss", TableHud.code('d'), true),
        Row("enter", "Boss Entry", "open", "boss", TableHud.code('9'), true),
        Row("boss", "Boss", "boss", "end", TableHud.code('5'), true, "not 7"),
        Row("maxor", "Maxor", "maxor", "storm", TableHud.code('5'), true, "7"),
        Row("storm", "Storm", "storm", "terms", TableHud.code('3'), true, "7"),
        Row("terms", "Terminals", "terms", "goldor", TableHud.code('6'), true, "7"),
        Row("goldor", "Goldor", "goldor", "necron", TableHud.code('6'), true, "7"),
        Row("necron", "Necron", "necron", "dragons", TableHud.code('c'), true, "7"),
        Row("dragons", "Dragons", "dragons", "end", TableHud.code('4'), true, "7"),
        Row("total", "Total", "open", "end", TableHud.code('f'), false),
        Row("lag", "Lag", "", "", TableHud.code('7'), false),
        Row("pace", "Pace", "", "", TableHud.code('f'), false),
    )

    val devonian = listOf(
        Row("open", "Blood Open", "open", "blood", TableHud.code('4'), true),
        Row("blood", "Blood Clear", "blood", "portal", TableHud.code('c'), true),
        Row("portal", "Portal", "portal", "boss", TableHud.code('d'), true),
        Row("enter", "Boss Entry", "open", "boss", TableHud.code('9'), true),
        Row("boss", "Boss", "boss", "end", TableHud.code('4'), true, "not 7"),
        Row("maxor", "Maxor", "maxor", "storm", TableHud.code('5'), true, "7"),
        Row("storm", "Storm", "storm", "terms", TableHud.code('3'), true, "7"),
        Row("terms", "Terminals", "terms", "goldor", TableHud.code('e'), true, "7"),
        Row("goldor", "Goldor", "goldor", "necron", TableHud.code('6'), true, "7"),
        Row("necron", "Necron", "necron", "dragons", TableHud.code('c'), true, "7"),
        Row("dragons", "Dragons", "dragons", "end", TableHud.code('4'), true, "7"),
        Row("total", "Total", "open", "end", TableHud.code('f'), false),
        Row("lag", "Time Lost", "", "", TableHud.code('7'), false),
        Row("pace", "Pace", "", "", TableHud.code('f'), false),
    )

    val skytils = listOf(
        Row("open", "Blood Open", "open", "blood", TableHud.code('c'), true),
        Row("blood", "Blood Clear", "blood", "portal", TableHud.code('4'), true),
        Row("portal", "Portal", "portal", "boss", TableHud.code('b'), true),
        Row("enter", "Boss Entry", "open", "boss", TableHud.code('9'), true),
        Row("boss", "Boss", "boss", "end", TableHud.code('a'), true, "not 7"),
        Row("maxor", "Maxor", "maxor", "storm", TableHud.code('d'), true, "7"),
        Row("storm", "Storm", "storm", "terms", TableHud.code('b'), true, "7"),
        Row("terms", "Terminals", "terms", "goldor", TableHud.code('e'), true, "7"),
        Row("goldor", "Goldor", "goldor", "necron", TableHud.code('6'), true, "7"),
        Row("necron", "Necron", "necron", "dragons", TableHud.code('c'), true, "7"),
        Row("dragons", "Dragons", "dragons", "end", TableHud.code('4'), true, "7"),
        Row("total", "Total", "open", "end", TableHud.code('a'), true),
        Row("lag", "Lag", "", "", TableHud.code('7'), false),
        Row("pace", "Pace", "", "", TableHud.code('f'), false),
    )

    fun read(s: String): List<Row> = s.split(';').mapNotNull { entry ->
        val p = entry.split(':')
        if (p.size < 6) return@mapNotNull null
        val colour = p[4].toLongOrNull(16)?.toInt() ?: -1
        Row(p[0], p[1], p[2], p[3], colour, p[5] == "1", p.getOrElse(6) { "all" }, p.getOrElse(7) { "" })
    }

    fun write(rows: List<Row>) = rows.joinToString(";") {
        "${it.id}:${it.name}:${it.from}:${it.to}:${it.colour.toUInt().toString(16).padStart(8, '0')}:${if (it.on) 1 else 0}:${it.where}:${it.clock}"
    }

    fun spanText(r: Row) = if (r.special) specials[r.id] ?: "" else "${Spans.label(r.from)} -> ${Spans.label(r.to)}"
}
