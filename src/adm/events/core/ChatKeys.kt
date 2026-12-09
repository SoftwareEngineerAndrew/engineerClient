package com.adm.events.core

// Literal pre-filter for MessageEvent listeners: on<MessageEvent.Chat>(chat = ChatKeys.exact(A, B) + ChatKeys.prefix(C)) { .. }
// The listener runs only for lines matching one of its keys (exact line, prefix, substring or suffix); unkeyed listeners
// always run. All keyed listeners of an event class are matched in one pass per line (hash lookup + Aho-Corasick).
//
// Contract: listener's own guard => one of its keys matches. Keys are a necessary condition; handlers keep their guards.
// verify (optional): the listener's real condition (e.g. its regex). With ChatKeys.shadow on every listener runs (old
// path) and any line where verify() passes but no key matched is counted as a mismatch (keys too narrow).
class ChatKeys private constructor(
    val exact: List<String>,
    val prefix: List<String>,
    val contains: List<String>,
    val suffix: List<String>,
    val verify: ((String) -> Boolean)?,
) {
    operator fun plus(o: ChatKeys) = ChatKeys(exact + o.exact, prefix + o.prefix, contains + o.contains, suffix + o.suffix, verify ?: o.verify)
    fun verifiedBy(f: (String) -> Boolean) = ChatKeys(exact, prefix, contains, suffix, f)

    fun matches(line: String): Boolean =
        line in exact || prefix.any { line.startsWith(it) } || contains.any { line.contains(it) } || suffix.any { line.endsWith(it) }

    companion object {
        @JvmStatic fun exact(vararg s: String) = ChatKeys(s.toList(), emptyList(), emptyList(), emptyList(), null).checked()
        @JvmStatic fun exact(s: Collection<String>) = ChatKeys(s.toList(), emptyList(), emptyList(), emptyList(), null).checked()
        @JvmStatic fun prefix(vararg s: String) = ChatKeys(emptyList(), s.toList(), emptyList(), emptyList(), null).checked()
        @JvmStatic fun contains(vararg s: String) = ChatKeys(emptyList(), emptyList(), s.toList(), emptyList(), null).checked()
        @JvmStatic fun suffix(vararg s: String) = ChatKeys(emptyList(), emptyList(), emptyList(), s.toList(), null).checked()

        // A/B: off = every listener runs for every line (old path).
        @JvmField @Volatile var dispatch = true
        // Runs every listener and checks keyed ones' verify() on lines their keys skipped.
        @JvmField @Volatile var shadow = false

        // stats
        @JvmField @Volatile var lines = 0L
        @JvmField @Volatile var keyedListenerChecks = 0L
        @JvmField @Volatile var candidates = 0L
        @JvmField @Volatile var skipped = 0L
        @JvmField @Volatile var shadowMismatches = 0L
        @JvmField @Volatile var lastMismatch = ""
        @JvmField @Volatile var matchNs = 0L
        // A/B (Tick Engine > Reuse Chat Scratch): keyed dispatch reuses its per-line candidate bits + filter (off = one
        // LongArray + Filter per chat line, old). Reused / fresh because nested or off-thread / fresh because switched off.
        @JvmField @Volatile var reuseScratch = true
        @JvmField @Volatile var scratchReused = 0L
        @JvmField @Volatile var scratchBusy = 0L
        @JvmField @Volatile var scratchOff = 0L
    }

    private fun checked(): ChatKeys {
        for (s in exact + prefix + contains + suffix) require(s.isNotEmpty()) { "empty chat key matches every line" }
        return this
    }
}

// Per event class: maps a line to the set of keyed listeners (by key index) it can concern.
internal class ChatMatcher(keys: List<ChatKeys>) {
    private val k = keys.size
    private val exact = HashMap<String, IntArray>()
    // pattern i: owner key index, kind (0 contains, 1 prefix, 2 suffix), length
    private val patOwner: IntArray
    private val patKind: ByteArray
    private val patLen: IntArray
    // automaton
    private var nodeKeys: Array<CharArray>
    private var nodeNext: Array<IntArray>
    private var fail: IntArray
    private var out: Array<IntArray>

    val words: Int get() = (k + 63) ushr 6

    init {
        val ex = HashMap<String, MutableList<Int>>()
        val owners = ArrayList<Int>(); val kinds = ArrayList<Byte>(); val strs = ArrayList<String>()
        keys.forEachIndexed { i, key ->
            for (s in key.exact) ex.getOrPut(s) { ArrayList() } += i
            for (s in key.contains) { owners += i; kinds += 0; strs += s }
            for (s in key.prefix) { owners += i; kinds += 1; strs += s }
            for (s in key.suffix) { owners += i; kinds += 2; strs += s }
        }
        for ((s, l) in ex) exact[s] = l.toIntArray()
        patOwner = owners.toIntArray(); patKind = kinds.toByteArray(); patLen = IntArray(strs.size) { strs[it].length }

        // trie
        val children = ArrayList<java.util.TreeMap<Char, Int>>()
        val outs = ArrayList<MutableList<Int>>()
        children.add(java.util.TreeMap()); outs.add(ArrayList())
        strs.forEachIndexed { p, s ->
            var n = 0
            for (c in s) {
                n = children[n].getOrPut(c) { children.add(java.util.TreeMap()); outs.add(ArrayList()); children.size - 1 }
            }
            outs[n] += p
        }
        val size = children.size
        nodeKeys = Array(size) { n -> children[n].keys.toCharArray() }
        nodeNext = Array(size) { n -> children[n].values.toIntArray() }
        fail = IntArray(size)
        // BFS failure links; outputs merged along them
        val queue = ArrayDeque<Int>()
        for (c in nodeNext[0]) { fail[c] = 0; queue += c }
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            val keysN = nodeKeys[n]; val nextN = nodeNext[n]
            for (j in keysN.indices) {
                val c = keysN[j]; val child = nextN[j]
                var f = fail[n]
                while (f != 0 && step(f, c) < 0) f = fail[f]
                val g = step(f, c)
                fail[child] = if (g >= 0 && g != child) g else 0
                outs[child].addAll(outs[fail[child]])
                queue += child
            }
        }
        out = Array(size) { outs[it].toIntArray() }
    }

    private fun step(n: Int, c: Char): Int {
        val ks = nodeKeys[n]
        var lo = 0; var hi = ks.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val v = ks[mid]
            if (v < c) lo = mid + 1 else if (v > c) hi = mid - 1 else return nodeNext[n][mid]
        }
        return -1
    }

    // Sets bit i of into for every key index i whose keys match line.
    fun match(line: String, into: LongArray) {
        exact[line]?.let { for (i in it) into[i ushr 6] = into[i ushr 6] or (1L shl (i and 63)) }
        if (patOwner.isEmpty()) return
        val len = line.length
        var n = 0
        for (pos in 0 until len) {
            val c = line[pos]
            while (true) {
                val g = step(n, c)
                if (g >= 0) { n = g; break }
                if (n == 0) break
                n = fail[n]
            }
            val o = out[n]
            for (p in o) {
                val ok = when (patKind[p].toInt()) {
                    0 -> true
                    1 -> pos + 1 - patLen[p] == 0
                    else -> pos == len - 1
                }
                if (ok) { val i = patOwner[p]; into[i ushr 6] = into[i ushr 6] or (1L shl (i and 63)) }
            }
        }
    }
}
