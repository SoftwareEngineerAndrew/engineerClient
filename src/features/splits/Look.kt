package adm.features.splits

import adm.kit.Settings
import adm.kit.TableHud
import adm.kit.TableHud.Clock
import adm.kit.TableHud.Piece
import adm.kit.TableHud.Table
import kotlin.math.abs

class Line(
    val row: Row, val span: Span?, val grade: Grade?, val best: Double?, val text: String = "",
    val ahead: Boolean = false, val active: Boolean = false, val colour: Int = -1,
    val note: String = "", val clock: String = "", val sub: Boolean = false,
)

// Visual style credit: Plain-time splits formatting option inspired by Devonian by Synnerz (github.com/Synnerz/devonian). Clean-room implementation.
object Look {
    private val s = Splits
    private const val DULL = 0xFF666666.toInt()
    private const val WARN = 0xFFFFCC55.toInt()
    private val bracketChars = mapOf("()" to ("(" to ")"), "[]" to ("[" to "]"), "{}" to ("{" to "}"))
    private val sepText = mapOf("none" to "", ":" to ":", "-" to " -", "->" to " ->")
    private val units = listOf("s", "s", "s", "")

    private var wideKey = ""
    private var wideVersion = -1
    private var wideCache = emptyList<List<String>>()
    private var lastStyle = ""
    private var lastFormat = ""
    private var lastClock = ""
    private var lastDecimals = -1
    private var lastMinuteDecimals = -1
    private var lastMinutes = false
    private var lastBrackets = ""
    private var lastTime = ""
    private var lastTimePlain = ""

    fun style() = Clock.styles.indexOf(s.format.value).coerceAtLeast(0)
    fun decimals() = s.decimals.value.toInt()
    fun minuteDecimals() = s.minuteDecimals.value.toInt()

    private fun clockText(ms: Long, plain: Boolean = false, minutes: Boolean = s.minutes.value) =
        Clock.time(ms, style(), decimals(), minuteDecimals(), minutes, plain)

    fun format(span: Span, server: Boolean, plain: Boolean = false): String {
        val ms = if (server) span.ticks * 50L else span.ms
        return clockText(ms, plain)
    }

    fun formatMs(ms: Long, minutes: Boolean = s.minutes.value) = clockText(ms, false, minutes)

    private fun livePiece(span: Span, server: Boolean, colour: Int, plain: Boolean = false): Piece {
        val from = if (server) span.fromTick.toLong() else span.fromMs
        return Piece("", colour, Clock(from, server, 0, style(), decimals(), minuteDecimals(), s.minutes.value, plain))
    }

    fun time(span: Span, mode: String, colour: Int, second: Int, live: Boolean, plain: Boolean = false): List<Piece> {
        fun one(server: Boolean, c: Int) = if (live) livePiece(span, server, c, plain) else Piece(format(span, server, plain), c)
        val br = bracketChars[s.brackets.value]
        fun wrap(p: Piece, c: Int) = if (br == null) listOf(p) else listOf(Piece(br.first, c), p, Piece(br.second, c))
        return when (mode) {
            "real" -> listOf(one(false, colour))
            "server" -> listOf(one(true, colour))
            "real (srv)", "real (server)" -> listOf(one(false, colour), Piece(" ", second)) + wrap(one(true, second), second)
            "srv (real)", "server (real)" -> listOf(one(true, colour), Piece(" ", second)) + wrap(one(false, second), second)
            else -> listOf(one(false, colour))
        }
    }

    private fun split(span: Span, mode: String, colour: Int, second: Int, live: Boolean): List<List<Piece>> {
        val plain = s.style.value == "devonian"
        val both = mode != "real" && mode != "server"
        if (!both) return listOf(time(span, mode, colour, second, live, plain))
        val firstServer = mode.startsWith("srv") || mode.startsWith("server")
        val a = listOf(if (live) livePiece(span, firstServer, colour, plain) else Piece(format(span, firstServer, plain), colour))
        val b = if (live) livePiece(span, !firstServer, second, plain) else Piece(format(span, !firstServer, plain), second)
        val br = bracketChars[s.brackets.value]
        val secondCell = if (br == null) listOf(b) else listOf(Piece(br.first, second), b, Piece(br.second, second))
        return listOf(a, secondCell)
    }

    private fun wide(rows: List<Row>, both: Boolean, splitCols: Boolean, notes: Boolean): List<List<String>> {
        val mode = s.clock.value
        val st = s.style.value
        val fmt = s.format.value
        val dec = decimals()
        val mdec = minuteDecimals()
        val mins = s.minutes.value
        val br = s.brackets.value
        if (st != lastStyle || fmt != lastFormat || mode != lastClock || dec != lastDecimals || mdec != lastMinuteDecimals || mins != lastMinutes || br != lastBrackets) {
            lastStyle = st
            lastFormat = fmt
            lastClock = mode
            lastDecimals = dec
            lastMinuteDecimals = mdec
            lastMinutes = mins
            lastBrackets = br
            val unit = units[style()]
            val sample = if (mins && style() != 0) "9m 59." + "0".repeat(mdec) + unit else "999." + "0".repeat(dec) + unit
            lastTimePlain = sample
            val b = bracketChars[br]
            val sec = if (b == null) sample else b.first + sample + b.second
            lastTime = if (!both || splitCols) sample else "$sample $sec"
        }
        val key = "${rows.joinToString(",") { it.id + it.name }}|$both|$splitCols|$notes|${s.sep.value}"
        if (key == wideKey && Settings.version == wideVersion) return wideCache
        wideKey = key
        wideVersion = Settings.version
        val sep = sepText[s.sep.value] ?: ""
        val widestName = rows.maxByOrNull { it.name.length }?.name ?: ""
        val first = widestName + sep
        wideCache = when {
            !both -> listOf(listOf(first, lastTimePlain) + if (notes) listOf("(-9.99s)") else emptyList())
            splitCols -> listOf(listOf(first, lastTimePlain, lastTimePlain) + if (notes) listOf("(-9.99s)") else emptyList())
            else -> listOf(listOf(first, lastTime) + if (notes) listOf("(-9.99s)") else emptyList())
        }
        return wideCache
    }

    fun widest(rows: List<Row>) = rows

    fun table(lines: List<Line>, wideRows: List<Row> = emptyList(), freeze: Boolean = false): Table {
        if (lines.isEmpty()) return Table(emptyList(), emptyList(), listOf("left"), 0, 0, 0, true, 0, false, emptyList())
        val mode = s.clock.value
        val align = s.align.value
        val splitCols = align == "split"
        val both = lines.any { (it.clock.ifEmpty { mode }) != "real" && (it.clock.ifEmpty { mode }) != "server" }
        val sep = sepText[s.sep.value] ?: ""
        val notes = lines.any { it.note.isNotEmpty() }
        val bars = mutableListOf<Int>()
        val rows = lines.map { l ->
            val r = l.row
            val m = l.clock.ifEmpty { mode }
            val live = !freeze && l.span?.live == true
            val nameCol = if (l.ahead) DULL else r.colour
            val namePieces = listOf(Piece(r.name + sep, nameCol))
            val timeCol = when {
                l.ahead -> DULL
                l.text.isNotEmpty() -> l.colour
                s.colourTime.value && l.grade != null -> l.grade.colour
                else -> s.timeColour.value
            }
            val secCol = if (l.ahead) DULL else s.secondColour.value
            val barCol = when {
                l.grade != null -> l.grade.colour
                l.active -> r.colour
                else -> 0
            }
            bars += barCol
            val cells: List<List<Piece>> = when {
                l.ahead -> if (splitCols && both) listOf(listOf(Piece("-", DULL)), listOf(Piece("", DULL))) else listOf(listOf(Piece("-", DULL)))
                l.text.isNotEmpty() -> if (splitCols && both) listOf(listOf(Piece(l.text, timeCol)), listOf(Piece("", secCol))) else listOf(listOf(Piece(l.text, timeCol)))
                l.span != null -> {
                    val c = split(l.span, m, timeCol, secCol, live)
                    if (splitCols) {
                        if (both && c.size == 1) c + listOf(listOf(Piece("", secCol))) else c
                    } else {
                        listOf(time(l.span, m, timeCol, secCol, live, s.style.value == "devonian"))
                    }
                }
                else -> listOf(listOf(Piece("-", DULL)))
            }
            val noteCell = if (!notes) emptyList() else {
                val ncol = when {
                    l.note.startsWith("PB") -> s.pbColour.value
                    l.note.startsWith("-") -> 0xFF55FF55.toInt()
                    l.note.startsWith("+") -> 0xFFFF5555.toInt()
                    else -> l.grade?.colour ?: WARN
                }
                listOf(listOf(Piece(l.note, ncol)))
            }
            listOf(namePieces) + cells + noteCell
        }
        val aligns = when (align) {
            "left" -> listOf("left", "left", "left", "left")
            "right" -> listOf("left", "right", "right", "right")
            "split" -> if (both) listOf("left", "right", "right", "right") else listOf("left", "right", "right")
            else -> listOf("left", "right", "right")
        }
        val w = if (wideRows.isEmpty()) emptyList() else wide(wideRows, both, splitCols, notes)
        return Table(
            rows, w, aligns,
            s.pad.value.toInt(), s.gap.value.toInt(), s.lineGap.value.toInt(),
            s.shadow.value, s.background.value, s.bar.value, bars,
        )
    }

    fun paceDiff(diffSeconds: Double): Pair<String, Int> {
        val sign = if (diffSeconds <= 0) "-" else "+"
        val col = if (diffSeconds <= 0) 0xFF55FF55.toInt() else 0xFFFF5555.toInt()
        return "$sign${TableHud.fixed(abs(diffSeconds), 2)}s" to col
    }
}
