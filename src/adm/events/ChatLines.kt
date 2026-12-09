package com.adm.events

import com.adm.utils.noControlCodes
import net.minecraft.network.chat.Component
import java.util.concurrent.atomic.AtomicInteger

// One flatten per chat line, shared by every reader on every thread: the system chat packet's Component is read raw on
// the network thread (PacketEvent.Receive.chatText, ADR's colours) and again on the client thread (MessageEvent's plain
// text); both look it up here by identity instead of each calling Component.getString().
// Another mod can mutate a MutableComponent in place between the two reads, so a hit also needs the tree's shape
// (contents, style, sibling count per node) unchanged. Contents themselves are immutable in vanilla.
object ChatLines {
    private val LOG = org.slf4j.LoggerFactory.getLogger("engineerclient")

    class Line internal constructor(@JvmField val component: Component) {
        private val nodes: Array<Any?>
        private val sizes: IntArray
        init {
            val n = count(component)
            nodes = arrayOfNulls(n * 2)
            sizes = IntArray(n)
            fill(component, 0)
        }
        @JvmField val raw: String = component.string

        private fun count(c: Component): Int { var n = 1; for (s in c.siblings) n += count(s); return n }
        private fun fill(c: Component, at: Int): Int {
            nodes[at * 2] = c.contents; nodes[at * 2 + 1] = c.style; sizes[at] = c.siblings.size
            var i = at + 1
            for (s in c.siblings) i = fill(s, i)
            return i
        }
        // next node index if the subtree at c still matches the snapshot from node `at`, else -1
        private fun walk(c: Component, at: Int): Int {
            if (at >= sizes.size || nodes[at * 2] !== c.contents || nodes[at * 2 + 1] !== c.style) return -1
            val sib = c.siblings
            if (sib.size != sizes[at]) return -1
            var i = at + 1
            for (k in 0 until sib.size) { i = walk(sib[k], i); if (i < 0) return -1 }
            return i
        }
        internal fun unchanged(): Boolean = try { walk(component, 0) == sizes.size } catch (t: Throwable) { false }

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
    @JvmField @Volatile var staleRejects = 0L
    @JvmField @Volatile var contentCheck = true

    @JvmStatic
    fun of(c: Component): Line {
        var r = ring
        if (r.size != ringSize) { r = arrayOfNulls(ringSize.coerceIn(1, 4096)); ring = r }
        var slot = -1
        for (i in r.indices) {
            val l = r[i] ?: continue
            if (l.component !== c) continue
            if (!contentCheck || l.unchanged()) { hits++; return l }
            slot = i
            break
        }
        misses++
        val line = Line(c)
        if (slot >= 0) {
            r[slot] = line
            val n = ++staleRejects
            if (n <= io.github.aeterna.Tunables.chatMutationLogLines) {
                val t = line.raw
                LOG.warn("[TickWave][ChatLineMutated] n={} thread={} text={}", n, Thread.currentThread().name, if (t.length > 120) t.substring(0, 120) else t)
            }
        } else r[Math.floorMod(next.getAndIncrement(), r.size)] = line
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
