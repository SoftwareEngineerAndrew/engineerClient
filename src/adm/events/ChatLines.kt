package com.adm.events

import com.adm.utils.noControlCodes
import net.minecraft.network.chat.Component
import java.util.concurrent.atomic.AtomicInteger

// One flatten per chat line, shared by every reader on every thread: the system chat packet's Component is read raw on
// the network thread (PacketEvent.Receive.chatText, ADR's colours) and again on the client thread (MessageEvent's plain
// text); both look it up here by identity instead of each calling Component.getString().
object ChatLines {
    class Line internal constructor(@JvmField val component: Component) {
        @JvmField val raw: String = component.string
        @Volatile private var plainS: String? = null
        @Volatile private var strippedS: String? = null
        @Volatile private var legacyS: String? = null

        // § + next char removed (= String.noControlCodes): MessageEvent.message
        val plain: String get() = plainS ?: raw.noControlCodes.also { plainS = it }
        // § + next char removed except before a line end (= old chatText): PacketEvent.Receive.chatText
        val stripped: String get() = strippedS ?: stripCodes(raw).also { strippedS = it }
        // caller-defined styled flatten (ADR's legacy colour text), once
        fun legacy(f: (Component) -> String): String = legacyS ?: f(component).also { legacyS = it }
    }

    // Lines in flight between network and client thread. Not derived from data: TickEngine setting + overlay (hit rate).
    @JvmField @Volatile var ringSize = 16
    @Volatile private var ring = arrayOfNulls<Line>(16)
    private val next = AtomicInteger()

    @JvmField @Volatile var hits = 0L
    @JvmField @Volatile var misses = 0L

    @JvmStatic
    fun of(c: Component): Line {
        var r = ring
        if (r.size != ringSize) { r = arrayOfNulls(ringSize.coerceIn(1, 4096)); ring = r }
        for (l in r) if (l != null && l.component === c) { hits++; return l }
        misses++
        val line = Line(c)
        r[Math.floorMod(next.getAndIncrement(), r.size)] = line
        return line
    }

    internal fun stripCodes(s: String): String {
        var i = s.indexOf('§')
        if (i == -1) return s
        val out = StringBuilder(s.length)
        out.append(s, 0, i)
        val len = s.length
        while (i < len) {
            val c = s[i]
            if (c == '§' && i + 1 < len && !isLineEnd(s[i + 1])) {
                i += if (s[i + 1].isHighSurrogate() && i + 2 < len && s[i + 2].isLowSurrogate()) 3 else 2
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun isLineEnd(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || c == ' '
}
