package com.engineerclient.chat

import com.google.gson.GsonBuilder
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * The chat-hider rule set, plain Kotlin so it loads and tests headlessly.
 *
 * Shape of `chat/hidden.json`: `custom` rules first — a hand-written regex with `show` or
 * `block`, matched anywhere in the line, first match wins — then `block`, message templates to
 * hide, each an anchored regex over the whole message. Colour codes are stripped before
 * matching; a multi-line message is matched as one string with `\n` in it.
 */
class ChatRules(val custom: List<Custom>, val block: List<Block>) {

    data class Custom(val regex: String = "", val action: String = "block", val untilBlank: Boolean = false)
    data class Block(val regex: String = "", val template: String = "", val family: String = "")

    class Match(val label: String, val untilBlank: Boolean)
    private class Compiled(val pattern: Pattern, val block: Boolean, label: String, val anchored: Boolean, untilBlank: Boolean = false) {
        val match = Match(label, untilBlank)
        val prefix: String
        val needs: String?

        init {
            val (p, n) = literals(pattern.pattern(), anchored)
            prefix = p
            needs = n?.takeIf { it.length > p.length }
        }

        fun test(text: String): Boolean {
            if (!text.startsWith(prefix)) return false
            if (needs != null && !text.contains(needs)) return false
            val m = pattern.matcher(text)
            return if (anchored) m.matches() else m.find()
        }
    }

    private val compiled: List<Compiled>
    val invalid: List<String>
    // Rules by the first character of their literal prefix; the rest are tried on every line.
    private val byFirst = HashMap<Char, IntArray>()
    private val always: IntArray

    init {
        val ok = ArrayList<Compiled>()
        val bad = ArrayList<String>()
        for (c in custom) {
            try { ok += Compiled(Pattern.compile(c.regex), c.action == "block", "custom ${c.regex}", anchored = false, c.untilBlank) }
            catch (e: PatternSyntaxException) { bad += c.regex }
        }
        for (b in block) {
            try { ok += Compiled(Pattern.compile(b.regex), true, b.template, anchored = true) }
            catch (e: PatternSyntaxException) { bad += b.regex }
        }
        compiled = ok
        invalid = bad
        val rest = ArrayList<Int>()
        val keyed = HashMap<Char, ArrayList<Int>>()
        for ((i, r) in ok.withIndex()) {
            if (r.prefix.isEmpty()) rest += i else keyed.getOrPut(r.prefix[0]) { ArrayList() } += i
        }
        always = rest.toIntArray()
        for ((k, v) in keyed) byFirst[k] = v.toIntArray()
    }

    val size: Int get() = compiled.size

    /** The label of the rule that hides [text], or null when nothing does. [text] has no § codes. */
    fun hides(text: String): String? = match(text)?.label

    /** The rule that hides [text], or null when nothing does. */
    fun match(text: String): Match? {
        val keyed = if (text.isEmpty()) EMPTY else byFirst[text[0]] ?: EMPTY
        var a = 0
        var k = 0
        // Both lists are in rule order, so walking them together keeps first match wins.
        while (a < always.size || k < keyed.size) {
            val i = if (k >= keyed.size || (a < always.size && always[a] < keyed[k])) always[a++] else keyed[k++]
            val r = compiled[i]
            if (r.test(text)) return if (r.block) r.match else null
        }
        return null
    }

    companion object {
        private val gson = GsonBuilder().create()
        private val EMPTY = IntArray(0)

        /**
         * What rules match against: colour codes removed and the whole message trimmed. Hypixel
         * centres many lines with leading spaces, and the rules were built from trimmed log lines
         * with compact-chat counters removed, so the counter comes off here too.
         */
        fun strip(text: String): String {
            val sb = StringBuilder(text.length)
            var i = 0
            val n = text.length
            while (i < n) {
                val c = text[i]
                if (c == '§' && i + 1 < n && !lineEnd(text[i + 1])) {
                    i += if (text[i + 1].isHighSurrogate() && i + 2 < n && text[i + 2].isLowSurrogate()) 3 else 2
                    continue
                }
                sb.append(c)
                i++
            }
            return dropCounter(sb.toString().trim())
        }

        private fun lineEnd(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || c == ' '

        private fun space(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

        // Compact-chat repeat counters, e.g. ADM's " (3)" sibling on a stacked line.
        private fun dropCounter(t: String): String {
            // A regex `$` also matches before one final line terminator, and trim leaves only U+0085 there.
            var end = t.length
            if (end > 0 && t[end - 1] == '\u0085') end--
            if (end < 4 || t[end - 1] != ')') return t
            var j = end - 2
            while (j >= 0 && t[j] in '0'..'9') j--
            if (j == end - 2 || j < 1 || t[j] != '(' || !space(t[j - 1])) return t
            return t.substring(0, j - 1) + t.substring(end)
        }

        /**
         * A literal every match starts with, and the longest literal every match contains, read off the pattern
         * conservatively: empty and null when it can't tell.
         */
        internal fun literals(re: String, anchored: Boolean): Pair<String, String?> {
            var i = 0
            var inPrefix = anchored
            if (re.startsWith("^")) { i = 1; inPrefix = true }
            val prefix = StringBuilder()
            val run = StringBuilder()
            var best: String? = null
            val none = "" to null
            fun endRun() {
                if (run.length > (best?.length ?: 0)) best = run.toString()
                run.setLength(0)
                inPrefix = false
            }
            fun quantifier(at: Int) = at < re.length && re[at] in "?*+{"
            fun skipQuant(at: Int): Int {
                var j = at
                if (re[j] == '{') { j = re.indexOf('}', j); if (j < 0) return -1 }
                j++
                if (j < re.length && (re[j] == '?' || re[j] == '+')) j++
                return j
            }
            // End of the class opening at [from]; -1 when it can't be read safely.
            fun classEnd(from: Int): Int {
                var j = from + 1
                if (re.getOrNull(j) == '^') j++
                if (re.getOrNull(j) == ']') return -1
                var depth = 1
                while (j < re.length) {
                    val d = re[j]
                    if (d == '\\') { j += 2; continue }
                    if (d == '[') depth++ else if (d == ']') { depth--; if (depth == 0) return j }
                    j++
                }
                return -1
            }
            fun groupEnd(from: Int): Int {
                var depth = 0
                var j = from
                while (j < re.length) {
                    val d = re[j]
                    when (d) {
                        '\\' -> { j += 2; continue }
                        '[' -> { j = classEnd(j); if (j < 0) return -1 }
                        '(' -> depth++
                        ')' -> { depth--; if (depth == 0) return j }
                    }
                    j++
                }
                return -1
            }
            while (i < re.length) {
                val c = re[i]
                val lit: Char
                var next: Int
                when (c) {
                    '|', '?', '*', '+', '{', ')', ']', '}' -> return none
                    '\\' -> {
                        val e = re.getOrNull(i + 1) ?: return none
                        if (e.isLetterOrDigit()) {
                            if (e in "pPxuckNQE0") return none
                            endRun()
                            next = i + 2
                            if (quantifier(next)) next = skipQuant(next).takeIf { it >= 0 } ?: return none
                            i = next
                            continue
                        }
                        lit = e
                        next = i + 2
                    }
                    '(', '[', '.', '^', '$' -> {
                        if (c == '(' && re.getOrNull(i + 1) == '?' && (re.getOrNull(i + 2) ?: return none) !in ":=!<>") return none
                        endRun()
                        next = when (c) {
                            '(' -> groupEnd(i)
                            '[' -> classEnd(i)
                            else -> i
                        }
                        if (next < 0) return none
                        next++
                        if (quantifier(next)) next = skipQuant(next).takeIf { it >= 0 } ?: return none
                        i = next
                        continue
                    }
                    else -> { lit = c; next = i + 1 }
                }
                if (quantifier(next)) {
                    if (re[next] == '+') { run.append(lit); if (inPrefix) prefix.append(lit) }
                    endRun()
                    i = skipQuant(next).takeIf { it >= 0 } ?: return none
                    continue
                }
                run.append(lit)
                if (inPrefix) prefix.append(lit)
                i = next
            }
            endRun()
            return prefix.toString() to best
        }

        fun parse(json: String): ChatRules {
            val file = gson.fromJson(json, RulesFile::class.java) ?: RulesFile()
            return ChatRules(file.custom, file.block)
        }

        /** [user]'s rules ahead of [base]'s, so a player's own rule wins. */
        fun merged(user: ChatRules, base: ChatRules) = ChatRules(user.custom + base.custom, user.block + base.block)

        /** The rules shipped in the jar. */
        fun bundled(): ChatRules = bundledText()?.let(::parse) ?: ChatRules(emptyList(), emptyList())

        fun bundledText(): String? = ChatRules::class.java.getResourceAsStream("/chat/hidden.json")?.bufferedReader()?.use { it.readText() }
    }

    private class RulesFile(
        val version: Int = 0,
        val custom: List<Custom> = emptyList(),
        val block: List<Block> = emptyList(),
    )
}
