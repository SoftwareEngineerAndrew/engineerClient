package com.engineerclient.render

import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.network.chat.*; import net.minecraft.util.*; import java.util.Optional

object StreamerText {
    private val SERVER_ID = Regex("""(\d{2}/\d{2}/\d{2}) ([Mm]\d{1,4}[A-Z]{0,4})""")
    private const val IP = "www.hypixel.net"; private const val CACHE_LIMIT = 512
    @JvmField @Volatile var active = false

    private class Rules(val nameFrom: String?, val nameTo: String?, val ipTo: String?, val serverTo: String?) {
        val froms: Array<String>; val tos: Array<String>; val fails: Array<IntArray>
        init {
            val f = ArrayList<String>(2); val t = ArrayList<String>(2)
            if (nameFrom != null) { f += nameFrom; t += nameTo!! }; if (ipTo != null) { f += IP; t += ipTo }
            froms = f.toTypedArray(); tos = t.toTypedArray(); fails = Array(froms.size) { failTable(froms[it]) }
        }
        fun same(from: String?, to: String?, ip: String?, sid: String?) = from == nameFrom && to == nameTo && ip == ipTo && sid == serverTo
    }

    @Volatile private var rules = Rules(null, null, null, null); private var renderThread: Thread? = null
    private var strings = HashMap<String, String>(); private var prevStrings = HashMap<String, String>()
    private var seqs = HashMap<String, SeqEntry>(); private var prevSeqs = HashMap<String, SeqEntry>()
    private val shared = Scratch(); private val sharedScan = TextScan(); private var scanBusy = false

    private class SeqEntry(val styleHash: Int, val styles: Array<Style?>, val out: FormattedCharSequence?, var next: SeqEntry? = null)
    private inline fun <T> scanning(r: Rules, block: (TextScan) -> T): T {
        val own = onRenderThread() && !scanBusy; val sc = if (own) sharedScan.also { scanBusy = true } else TextScan()
        try { sc.reset(r.froms, r.fails, r.serverTo != null); return block(sc) } finally { if (own) scanBusy = false }
    }
    private class Scratch : FormattedCharSink, FormattedText.ContentConsumer<Unit> {
        val sb = StringBuilder(); var styles = arrayOfNulls<Style>(64); var busy = false; fun reset() { sb.setLength(0) }
        override fun accept(pos: Int, style: Style, cp: Int): Boolean {
            val at = sb.length; sb.appendCodePoint(cp); val end = sb.length
            if (end > styles.size) styles = styles.copyOf(maxOf(end, styles.size * 2))
            for (k in at until end) styles[k] = style; return true
        }
        override fun accept(text: String): Optional<Unit> { sb.append(text); return Optional.empty() }
    }

    init { refresh(); ClientTickEvents.START_CLIENT_TICK.register { refresh() } }
    private fun onRenderThread() = Thread.currentThread() === renderThread
    private fun refresh() {
        renderThread = Thread.currentThread(); var from: String? = null; var to: String? = null
        if (ScoreboardNametags.namesOn()) {
            val real = net.minecraft.client.Minecraft.getInstance().player?.gameProfile?.name; val fake = ScoreboardNametags.fakeName
            if (!real.isNullOrEmpty() && fake != real && !fake.contains(real)) { from = real; to = fake }
        }
        val server = ScoreboardNametags.serverOn(); val ip = if (server && ScoreboardNametags.hideIp) ScoreboardNametags.ipReplacement else null
        val sid = if (server) ScoreboardNametags.serverReplacement else null; if (rules.same(from, to, ip, sid)) return
        val r = Rules(from, to, ip, sid); rules = r; strings.clear(); prevStrings.clear(); seqs.clear(); prevSeqs.clear()
        active = r.froms.isNotEmpty() || sid != null
    }
    private fun apply(text: String, r: Rules): String {
        var s = text; for (k in r.froms.indices) if (s.contains(r.froms[k])) s = s.replace(r.froms[k], r.tos[k])
        val sid = r.serverTo; if (sid != null && hasServerId(s)) s = SERVER_ID.replace(s) { "${it.groupValues[1]} $sid" }; return s
    }

    @JvmStatic fun rewrite(text: String): String {
        if (!active) return text; val r = rules; if (r.froms.none { text.contains(it) } && !(r.serverTo != null && hasServerId(text))) return text
        if (!onRenderThread()) return apply(text, r)
        strings[text]?.let { return it }; prevStrings[text]?.let { putString(text, it); return it }
        return apply(text, r).also { putString(text, it) }
    }
    private fun putString(key: String, value: String) { if (strings.size >= CACHE_LIMIT) { prevStrings.clear(); val tmp = prevStrings; prevStrings = strings; strings = tmp }; strings[key] = value }
    @JvmStatic fun changes(text: FormattedText): Boolean {
        if (!active) return false; val r = rules; if (!scanning(r) { text.visit(it); it.hit }) return false
        val sc = scratch(); return try { sc.reset(); text.visit(sc); val s = sc.sb.toString(); rewrite(s) != s } finally { sc.busy = false }
    }
    private fun scratch() = if (onRenderThread() && !shared.busy) shared.also { it.busy = true } else Scratch().also { it.busy = true }

    @JvmStatic fun rewrite(seq: FormattedCharSequence): FormattedCharSequence {
        if (!active) return seq; val r = rules; if (!scanning(r) { seq.accept(it); it.hit }) return seq
        val sc = scratch()
        try {
            sc.reset(); seq.accept(sc); val original = sc.sb.toString(); val n = original.length; val styles = sc.styles
            val cache = sc === shared; val sHash = if (cache) styleHash(styles, n) else 0
            if (cache) {
                findSeq(seqs[original], sHash, styles, n)?.let { return it.out ?: seq }
                findSeq(prevSeqs[original], sHash, styles, n)?.let { hit -> putSeq(original, SeqEntry(hit.styleHash, hit.styles, hit.out)); return hit.out ?: seq }
            }
            val out = build(original, styles, r); if (cache) putSeq(original, SeqEntry(sHash, styles.copyOf(n), out)); return out ?: seq
        } finally { sc.busy = false }
    }

    private fun styleHash(styles: Array<Style?>, n: Int): Int {
        var h = 1; var prev: Style? = null; var prevHash = 0
        for (k in 0 until n) { val s = styles[k]; if (s !== prev) { prev = s; prevHash = s?.hashCode() ?: 0 }; h = 31 * h + prevHash }
        return h
    }
    private fun findSeq(head: SeqEntry?, sHash: Int, styles: Array<Style?>, n: Int): SeqEntry? {
        var cur = head; while (cur != null) { if (cur.styleHash == sHash && (0 until n).all { cur.styles[it] === styles[it] || cur.styles[it] == styles[it] }) return cur; cur = cur.next }; return null
    }
    private fun putSeq(original: String, entry: SeqEntry) {
        if (seqs.size >= CACHE_LIMIT) { prevSeqs.clear(); val tmp = prevSeqs; prevSeqs = seqs; seqs = tmp }
        val existing = seqs[original]
        if (existing == null) seqs[original] = entry else { entry.next = existing; var count = 1; var node: SeqEntry? = entry; while (node?.next != null) { if (++count >= 4) { node.next = null; break }; node = node.next }; seqs[original] = entry }
    }
    private fun build(original: String, styles: Array<Style?>, r: Rules): FormattedCharSequence? {
        val f = r.froms; val t = r.tos; val sid = r.serverTo; if (f.none { original.contains(it) } && !(sid != null && SERVER_ID.containsMatchIn(original))) return null
        val out = StringBuilder(); val outStyles = ArrayList<Style>(); var i = 0; val matches = ArrayList<Triple<Int, Int, String>>()
        for (k in f.indices) { val from = f[k]; var at = original.indexOf(from); while (at >= 0) { matches += Triple(at, at + from.length, t[k]); at = original.indexOf(from, at + from.length) } }
        if (sid != null) SERVER_ID.findAll(original).forEach { m -> val g = m.groups[2]!!; matches += Triple(g.range.first, g.range.last + 1, sid) }
        matches.sortBy { it.first }
        for ((start, end, to) in matches) { if (start < i) continue; while (i < start) { out.append(original[i]); outStyles += styles[i]!!; i++ }; for (c in to) { out.append(c); outStyles += styles[start]!! }; i = end }
        while (i < original.length) { out.append(original[i]); outStyles += styles[i]!!; i++ }
        val text = out.toString()
        return FormattedCharSequence { sink -> var k = 0; while (k < text.length) { val cp = text.codePointAt(k); if (!sink.accept(k, outStyles[k], cp)) return@FormattedCharSequence false; k += Character.charCount(cp) }; true }
    }
}

private const val SID_LEN = 11
private fun sidAt(c: (Int) -> Char): Boolean { for (k in 0 until SID_LEN) { val ch = c(k); if (!when (k) { 2, 5 -> ch == '/'; 8 -> ch == ' '; 9 -> ch == 'm' || ch == 'M'; else -> ch in '0'..'9' }) return false }; return true }
internal fun hasServerId(s: CharSequence): Boolean { var i = s.indexOf('/'); while (i >= 0) { val start = i - 2; if (start >= 0 && start + SID_LEN <= s.length && sidAt { s[start + it] }) return true; i = s.indexOf('/', i + 1) }; return false }
internal fun failTable(p: String): IntArray { val f = IntArray(p.length); var k = 0; for (i in 1 until p.length) { while (k > 0 && p[i] != p[k]) k = f[k - 1]; if (p[i] == p[k]) k++; f[i] = k }; return f }
internal class TextScan : FormattedCharSink, FormattedText.ContentConsumer<Unit> {
    private var froms: Array<String> = emptyArray(); private var fails: Array<IntArray> = emptyArray(); private var sid = false
    private var at = IntArray(2); private val tail = CharArray(SID_LEN); private var n = 0; var hit = false; private set
    fun reset(froms: Array<String>, fails: Array<IntArray>, sid: Boolean) { this.froms = froms; this.fails = fails; this.sid = sid; if (at.size < froms.size) at = IntArray(froms.size); at.fill(0); n = 0; hit = false }
    private fun feed(c: Char) {
        for (k in froms.indices) { val p = froms[k]; var j = at[k]; while (j > 0 && p[j] != c) j = fails[k][j - 1]; if (p[j] == c) j++; if (j == p.length) { hit = true; return }; at[k] = j }
        if (!sid) return; tail[n % SID_LEN] = c; n++; if (n >= SID_LEN && c in '0'..'9' && sidAt { tail[(n + it) % SID_LEN] }) hit = true
    }
    override fun accept(pos: Int, style: Style, cp: Int): Boolean { if (cp < Character.MIN_SUPPLEMENTARY_CODE_POINT) feed(cp.toChar()) else { feed(Character.highSurrogate(cp)); if (!hit) feed(Character.lowSurrogate(cp)) }; return !hit }
    override fun accept(text: String): Optional<Unit> { for (c in text) { feed(c); if (hit) return STOP }; return Optional.empty() }
    private companion object { val STOP: Optional<Unit> = Optional.of(Unit) }
}