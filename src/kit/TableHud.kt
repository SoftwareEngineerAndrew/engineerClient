package adm.kit

import adm.kit.menu.Canvas
import adm.line.Core
import adm.line.Encoder
import net.minecraft.client.Minecraft
import net.minecraft.network.chat.Component
import kotlin.math.abs
import kotlin.math.roundToLong
import kotlin.math.sin

object TableHud {
    data class Piece(val text: String, val colour: Int, val clock: Clock? = null, val pulse: Double = 0.0)

    data class Clock(
        val from: Long, val ticks: Boolean, val least: Long, val style: Int, val decimals: Int, val minuteDecimals: Int,
        val minutes: Boolean, val plain: Boolean, val down: Boolean = false,
    ) {
        fun text(ms: Long, tick: Int): String {
            val v = maxOf(least, (if (ticks) (tick - from) * 50 else ms - from) * if (down) -1 else 1)
            return if (style == TICKS) "${if (down) (v + 49) / 50 else v / 50}" else time(v, style, decimals, minuteDecimals, minutes, plain)
        }

        companion object {
            val styles = listOf("63.45s", "1m 3.45s", "1m 03.45s", "1:03.45")
            const val TICKS = 4

            fun time(ms: Long, style: Int, decimals: Int, minuteDecimals: Int, minutes: Boolean, plain: Boolean): String {
                val sign = if (ms < 0) "-" else ""
                val a = abs(ms)
                val m = minutes && !plain && style != 0 && a >= 60_000
                val d = if (m) minuteDecimals else decimals
                val unit = if (plain || style == 3) "" else "s"
                if (!m) return sign + fixed(a / 1000.0, d) + unit
                var scale = 1L
                repeat(d) { scale *= 10 }
                val units = (a / 1000.0 * scale).roundToLong()
                val min = units / (60 * scale)
                val rest = fixed(units % (60 * scale) / scale.toDouble(), d)
                val sec = if (style == 1 || rest.substringBefore('.').length >= 2) rest else "0$rest"
                return sign + if (style == 3) "$min:$sec" else "${min}m $sec$unit"
            }
        }
    }

    data class Table(
        val rows: List<List<List<Piece>>>, val wide: List<List<String>>, val aligns: List<String>,
        val pad: Int, val gap: Int, val lineGap: Int, val shadow: Boolean, val background: Int,
        val bar: Boolean, val bars: List<Int>,
    ) {
        companion object {
            fun line(vararg p: Piece) = Table(listOf(listOf(p.toList())), emptyList(), listOf("left"), 0, 0, 0, true, 0, false, emptyList())
        }
    }

    private val codes = "000000 0000AA 00AA00 00AAAA AA0000 AA00AA FFAA00 AAAAAA 555555 5555FF 55FF55 55FFFF FF5555 FF55FF FFFF55 FFFFFF".split(' ')
    fun code(c: Char) = (0xFF000000.toInt()) or codes["0123456789abcdef".indexOf(c).let { if (it < 0) 15 else it }].toInt(16)

    fun coded(s: String, colour: Int = -1): List<Piece> {
        val out = mutableListOf<Piece>()
        var c = colour
        for ((i, part) in s.split('§').withIndex()) {
            if (i > 0 && part.isNotEmpty()) c = when (part[0]) { in "0123456789abcdef" -> code(part[0]); 'r' -> colour; else -> c }
            val text = if (i == 0) part else part.drop(1)
            if (text.isNotEmpty()) out += Piece(text, c)
        }
        return out
    }

    fun fixed(v: Double, d: Int): String {
        var scale = 1L
        repeat(d) { scale *= 10 }
        val u = (abs(v) * scale).roundToLong()
        val whole = (if (v < 0 && u != 0L) "-" else "") + u / scale
        return if (d == 0) whole else whole + "." + (u % scale).toString().padStart(d, '0')
    }

    fun beat(ms: Long, rate: Double) = (sin(ms / 1000.0 * 2 * kotlin.math.PI * rate) + 1) / 2
    private fun fade(c: Int, a: Double) = ((c ushr 24) * a.coerceIn(0.0, 1.0)).toInt() shl 24 or (c and 0xFFFFFF)

    fun draw(c: Canvas, t: Table, draw: Boolean = true, nowMs: Long = Core.ms, nowTick: Int = Core.serverTick): Pair<Int, Int> {
        if (t.rows.isEmpty()) return 0 to 0
        fun text(p: Piece) = p.clock?.text(nowMs, nowTick) ?: p.text
        fun w(cell: List<Piece>) = cell.sumOf { c.width(text(it)) }
        val n = maxOf(t.rows.maxOf { it.size }, t.wide.maxOfOrNull { it.size } ?: 0)
        val widths = IntArray(n) { j ->
            maxOf(t.wide.maxOfOrNull { r -> r.getOrNull(j)?.let(c::width) ?: 0 } ?: 0, t.rows.maxOf { r -> r.getOrNull(j)?.let(::w) ?: 0 })
        }
        val lh = 9 + t.lineGap
        val bar = if (t.bar) 3 else 0
        val width = 2 * t.pad + bar + widths.sum() + t.gap * (n - 1).coerceAtLeast(0)
        val height = 2 * t.pad + t.rows.size * lh - t.lineGap
        if (!draw) return width to height
        if (t.background ushr 24 != 0) c.fill(0, 0, width, height, t.background)
        for ((i, r) in t.rows.withIndex()) {
            val y = t.pad + i * lh
            val b = t.bars.getOrElse(i) { 0 }
            if (bar > 0 && b != 0) c.fill(t.pad, y, t.pad + 2, y + 8, b)
            var x = t.pad + bar
            for ((j, cell) in r.withIndex()) {
                var px = x + when (t.aligns.getOrElse(j) { t.aligns.last() }) {
                    "right" -> widths[j] - w(cell)
                    "centre" -> (widths[j] - w(cell)) / 2
                    else -> 0
                }
                for (p in cell) {
                    val s = text(p)
                    c.text(s, px, y, if (p.pulse > 0) fade(p.colour, 0.375 + 0.625 * beat(nowMs, p.pulse)) else p.colour, t.shadow)
                    px += c.width(s)
                }
                x += widths[j] + t.gap
            }
        }
        return width to height
    }

    fun chat(pieces: List<Piece>) {
        if (!Encoder.live || pieces.isEmpty()) return
        val comp = Component.empty()
        for (p in pieces) comp.append(Component.literal(p.text).withColor(p.colour and 0xFFFFFF))
        runCatching { Minecraft.getInstance().player?.sendSystemMessage(comp) }
    }
}
