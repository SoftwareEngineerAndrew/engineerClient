package com.engineerclient.render

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.network.chat.FormattedText
import net.minecraft.network.chat.Style
import net.minecraft.util.FormattedCharSequence
import net.minecraft.util.FormattedCharSink
import java.util.Optional

object StreamerText {
    private val SERVER_ID = Regex("""(\d{2}/\d{2}/\d{2}) ([Mm]\d{1,4}[A-Z]{0,4})""")
    private const val IP = "www.hypixel.net"
    private const val CACHE_LIMIT = 512

    @JvmField @Volatile var active = false

    private class Rules(val nameFrom: String?, val nameTo: String?, val ipTo: String?, val serverTo: String?) {
        val froms: Array<String>
        val tos: Array<String>
        val fails: Array<IntArray>

        init {
            val f = ArrayList<String>(2)
            val t = ArrayList<String>(2)
            if (nameFrom != null) { f += nameFrom; t += nameTo!! }
            if (ipTo != null) { f += IP; t += ipTo }
            froms = f.toTypedArray()
            tos = t.toTypedArray()
            fails = Array(froms.size) { failTable(froms[it]) }
        }

        fun same(from: String?, to: String?, ip: String?, sid: String?) = from == nameFrom && to == nameTo && ip == ipTo && sid == serverTo
    }

    @Volatile private var rules = Rules(null, null, null, null)

    private var renderThread: Thread? = null
    private val strings = HashMap<String, String>()
    private val seqs = HashMap<String, SeqEntry>()
    private val shared = Scratch()

    private class SeqEntry(val styles: Array<Style?>, val out: FormattedCharSequence?)

    private val sharedScan = TextScan()
    private var scanBusy = false

    private inline fun <T> scanning(r: Rules, block: (TextScan) -> T): T {
        val own = onRenderThread() && !scanBusy
        val sc = if (own) sharedScan.also { scanBusy = true } else TextScan()
        try {
            sc.reset(r.froms, r.fails, r.serverTo != null)
            return block(sc)
        } finally {
            if (own) scanBusy = false
        }
    }

    private class Scratch : FormattedCharSink, FormattedText.ContentConsumer<Unit> {
        val sb = StringBuilder()
        var styles = arrayOfNulls<Style>(64)
        var busy = false

        fun reset() { sb.setLength(0) }

        override fun accept(pos: Int, style: Style, cp: Int): Boolean {
            val at = sb.length
            sb.appendCodePoint(cp)
            val end = sb.length
            if (end > styles.size) styles = styles.copyOf(maxOf(end, styles.size * 2))
            for (k in at until end) styles[k] = style
            return true
        }

        override fun accept(text: String): Optional<Unit> {
            sb.append(text)
            return Optional.empty()
        }
    }

    init {
        refresh()
        ClientTickEvents.START_CLIENT_TICK.register { refresh() }
    }

    private fun realName(): String? = net.minecraft.client.Minecraft.getInstance().player?.gameProfile?.name

    private fun refresh() {
        renderThread = Thread.currentThread()
        var from: String? = null
        var to: String? = null
        if (ScoreboardNametags.namesOn()) {
            val real = realName()
            val fake = ScoreboardNametags.fakeName
            if (!real.isNullOrEmpty() && fake != real && !fake.contains(real)) { from = real; to = fake }
        }
        val server = ScoreboardNametags.serverOn()
        val ip = if (server && ScoreboardNametags.hideIp) ScoreboardNametags.ipReplacement else null
        val sid = if (server) ScoreboardNametags.serverReplacement else null
        if (rules.same(from, to, ip, sid)) return
        val r = Rules(from, to, ip, sid)
        rules = r
        strings.clear()
        seqs.clear()
        active = r.froms.isNotEmpty() || sid != null
    }

    private fun candidate(s: String, r: Rules): Boolean {
        for (from in r.froms) if (s.contains(from)) return true
        return r.serverTo != null && hasServerId(s)
    }

    private fun apply(text: String, r: Rules): String {
        var s = text
        val f = r.froms
        val t = r.tos
        for (k in f.indices) if (s.contains(f[k])) s = s.replace(f[k], t[k])
        val sid = r.serverTo
        if (sid != null && hasServerId(s)) s = SERVER_ID.replace(s) { "${it.groupValues[1]} $sid" }
        return s
    }

    private fun onRenderThread() = Thread.currentThread() === renderThread

    @JvmStatic
    fun rewrite(text: String): String {
        if (!active) return text
        val r = rules
        if (!candidate(text, r)) return text
        if (!onRenderThread()) return apply(text, r)
        strings[text]?.let { return it }
        val out = apply(text, r)
        if (strings.size >= CACHE_LIMIT) strings.clear()
        strings[text] = out
        return out
    }

    /** Whether [text] reads differently once rewritten, without building its string when it can't. */
    @JvmStatic
    fun changes(text: FormattedText): Boolean {
        if (!active) return false
        val r = rules
        if (!scanning(r) { text.visit(it); it.hit }) return false
        val sc = scratch()
        try {
            sc.reset()
            text.visit(sc)
            val s = sc.sb.toString()
            return rewrite(s) != s
        } finally {
            sc.busy = false
        }
    }

    private fun scratch(): Scratch {
        if (onRenderThread() && !shared.busy) return shared.also { it.busy = true }
        return Scratch().also { it.busy = true }
    }

    @JvmStatic
    fun rewrite(seq: FormattedCharSequence): FormattedCharSequence {
        if (!active) return seq
        val r = rules
        if (!scanning(r) { seq.accept(it); it.hit }) return seq
        val sc = scratch()
        try {
            sc.reset()
            seq.accept(sc)
            val original = sc.sb.toString()
            val styles = sc.styles
            val cache = sc === shared
            if (cache) {
                val hit = seqs[original]
                if (hit != null && sameStyles(hit.styles, styles, original.length)) return hit.out ?: seq
            }
            val out = build(original, styles, r)
            if (cache) {
                if (seqs.size >= CACHE_LIMIT) seqs.clear()
                seqs[original] = SeqEntry(styles.copyOf(original.length), out)
            }
            return out ?: seq
        } finally {
            sc.busy = false
        }
    }

    private fun sameStyles(a: Array<Style?>, b: Array<Style?>, n: Int): Boolean {
        for (k in 0 until n) if (a[k] !== b[k] && a[k] != b[k]) return false
        return true
    }

    private fun build(original: String, styles: Array<Style?>, r: Rules): FormattedCharSequence? {
        val f = r.froms
        val t = r.tos
        val sid = r.serverTo
        if (f.none { original.contains(it) } && !(sid != null && SERVER_ID.containsMatchIn(original))) return null
        val out = StringBuilder()
        val outStyles = ArrayList<Style>()
        var i = 0
        val matches = ArrayList<Triple<Int, Int, String>>()
        for (k in f.indices) {
            val from = f[k]
            var at = original.indexOf(from)
            while (at >= 0) { matches += Triple(at, at + from.length, t[k]); at = original.indexOf(from, at + from.length) }
        }
        if (sid != null) SERVER_ID.findAll(original).forEach { m ->
            val g = m.groups[2]!!
            matches += Triple(g.range.first, g.range.last + 1, sid)
        }
        matches.sortBy { it.first }
        for ((start, end, to) in matches) {
            if (start < i) continue
            while (i < start) { out.append(original[i]); outStyles += styles[i]!!; i++ }
            for (c in to) { out.append(c); outStyles += styles[start]!! }
            i = end
        }
        while (i < original.length) { out.append(original[i]); outStyles += styles[i]!!; i++ }
        val text = out.toString()
        return FormattedCharSequence { sink ->
            var k = 0
            while (k < text.length) {
                val cp = text.codePointAt(k)
                if (!sink.accept(k, outStyles[k], cp)) return@FormattedCharSequence false
                k += Character.charCount(cp)
            }
            true
        }
    }
}

// what SERVER_ID needs to match: dd/dd/dd then a space, m or M and a digit
private const val SID_LEN = 11

private fun sidAt(c: (Int) -> Char): Boolean {
    for (k in 0 until SID_LEN) {
        val ch = c(k)
        val ok = when (k) {
            2, 5 -> ch == '/'
            8 -> ch == ' '
            9 -> ch == 'm' || ch == 'M'
            else -> ch in '0'..'9'
        }
        if (!ok) return false
    }
    return true
}

internal fun hasServerId(s: CharSequence): Boolean {
    var i = s.indexOf('/')
    while (i >= 0) {
        val start = i - 2
        if (start >= 0 && start + SID_LEN <= s.length && sidAt { s[start + it] }) return true
        i = s.indexOf('/', i + 1)
    }
    return false
}

internal fun failTable(p: String): IntArray {
    val f = IntArray(p.length)
    var k = 0
    for (i in 1 until p.length) {
        while (k > 0 && p[i] != p[k]) k = f[k - 1]
        if (p[i] == p[k]) k++
        f[i] = k
    }
    return f
}

// Streams the drawn text and stops at the first spot a rewrite would change, without keeping it.
internal class TextScan : FormattedCharSink, FormattedText.ContentConsumer<Unit> {
    private var froms: Array<String> = emptyArray()
    private var fails: Array<IntArray> = emptyArray()
    private var sid = false
    private var at = IntArray(2)
    private val tail = CharArray(SID_LEN)
    private var n = 0
    var hit = false
        private set

    fun reset(froms: Array<String>, fails: Array<IntArray>, sid: Boolean) {
        this.froms = froms; this.fails = fails; this.sid = sid
        if (at.size < froms.size) at = IntArray(froms.size)
        at.fill(0)
        n = 0
        hit = false
    }

    private fun feed(c: Char) {
        for (k in froms.indices) {
            val p = froms[k]
            var j = at[k]
            while (j > 0 && p[j] != c) j = fails[k][j - 1]
            if (p[j] == c) j++
            if (j == p.length) { hit = true; return }
            at[k] = j
        }
        if (!sid) return
        tail[n % SID_LEN] = c
        n++
        if (n >= SID_LEN && c in '0'..'9' && sidAt { tail[(n + it) % SID_LEN] }) hit = true
    }

    override fun accept(pos: Int, style: Style, cp: Int): Boolean {
        if (cp < Character.MIN_SUPPLEMENTARY_CODE_POINT) feed(cp.toChar())
        else { feed(Character.highSurrogate(cp)); if (!hit) feed(Character.lowSurrogate(cp)) }
        return !hit
    }

    override fun accept(text: String): Optional<Unit> {
        for (c in text) { feed(c); if (hit) return STOP }
        return Optional.empty()
    }

    private companion object { val STOP: Optional<Unit> = Optional.of(Unit) }
}
