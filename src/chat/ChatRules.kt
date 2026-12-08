package com.engineerclient.chat

import com.google.gson.GsonBuilder
import java.util.regex.*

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
            prefix = p; needs = n?.takeIf { it.length > p.length }
        }
        fun test(text: String): Boolean {
            if (!text.startsWith(prefix) || (needs != null && !text.contains(needs))) return false
            val m = pattern.matcher(text)
            return if (anchored) m.matches() else m.find()
        }
    }

    private val compiled: List<Compiled>
    val invalid: List<String>
    private val byFirst = HashMap<Char, IntArray>()
    private val always: IntArray

    init {
        val ok = ArrayList<Compiled>(); val bad = ArrayList<String>()
        for (c in custom) try { ok += Compiled(Pattern.compile(c.regex), c.action == "block", "custom ${c.regex}", false, c.untilBlank) } catch (_: PatternSyntaxException) { bad += c.regex }
        for (b in block) try { ok += Compiled(Pattern.compile(b.regex), true, b.template, true) } catch (_: PatternSyntaxException) { bad += b.regex }
        compiled = ok; invalid = bad
        val rest = ArrayList<Int>(); val keyed = HashMap<Char, ArrayList<Int>>()
        for ((i, r) in ok.withIndex()) if (r.prefix.isEmpty()) rest += i else keyed.getOrPut(r.prefix[0], ::ArrayList) += i
        always = rest.toIntArray()
        for ((k, v) in keyed) byFirst[k] = v.toIntArray()
    }

    val size: Int get() = compiled.size
    fun hides(text: String): String? = match(text)?.label

    fun match(text: String): Match? {
        val keyed = if (text.isEmpty()) EMPTY else byFirst[text[0]] ?: EMPTY
        var a = 0; var k = 0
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

        fun strip(text: String): String {
            if (text.indexOf('§') < 0) return dropCounter(text.trim())
            val sb = StringBuilder(text.length); var i = 0; val n = text.length
            while (i < n) {
                val c = text[i]
                if (c == '§' && i + 1 < n && !lineEnd(text[i + 1])) {
                    i += if (text[i + 1].isHighSurrogate() && i + 2 < n && text[i + 2].isLowSurrogate()) 3 else 2; continue
                }
                sb.append(c); i++
            }
            return dropCounter(sb.toString().trim())
        }

        private fun lineEnd(c: Char) = c == '\n' || c == '\r' || c == '\u0085' || c == ' ' || c == ' '
        private fun space(c: Char) = c == ' ' || c == '\t' || c == '\n' || c == '\u000B' || c == '\u000C' || c == '\r'

        private fun dropCounter(t: String): String {
            var end = t.length
            if (end > 0 && t[end - 1] == '\u0085') end--
            if (end < 4 || t[end - 1] != ')') return t
            var j = end - 2
            while (j >= 0 && t[j] in '0'..'9') j--
            return if (j == end - 2 || j < 1 || t[j] != '(' || !space(t[j - 1])) t else t.substring(0, j - 1) + t.substring(end)
        }

        internal fun literals(re: String, anchored: Boolean): Pair<String, String?> {
            var i = 0; var inPrefix = anchored
            if (re.startsWith("^")) { i = 1; inPrefix = true }
            val prefix = StringBuilder(); val run = StringBuilder(); var best: String? = null
            val none = "" to null
            fun endRun() { if (run.length > (best?.length ?: 0)) best = run.toString(); run.setLength(0); inPrefix = false }
            fun quant(at: Int) = at < re.length && re[at] in "?*+{"
            fun skipQuant(at: Int): Int {
                var j = if (re[at] == '{') re.indexOf('}', at).also { if (it < 0) return -1 } else at
                j++; if (j < re.length && re[j] in "?+") j++; return j
            }
            fun classEnd(from: Int): Int {
                var j = from + 1; if (re.getOrNull(j) == '^') j++; if (re.getOrNull(j) == ']') return -1; var d = 1
                while (j < re.length) {
                    val c = re[j]; if (c == '\\') { j += 2; continue }
                    if (c == '[') d++ else if (c == ']' && --d == 0) return j; j++
                }; return -1
            }
            fun groupEnd(from: Int): Int {
                var d = 0; var j = from
                while (j < re.length) {
                    when (re[j]) {
                        '\\' -> { j += 2; continue }
                        '[' -> { j = classEnd(j); if (j < 0) return -1 }
                        '(' -> d++; ')' -> if (--d == 0) return j
                    }; j++
                }; return -1
            }
            while (i < re.length) {
                val c = re[i]; val lit: Char; var next: Int
                when (c) {
                    '|', '?', '*', '+', '{', ')', ']', '}' -> return none
                    '\\' -> {
                        val e = re.getOrNull(i + 1) ?: return none
                        if (e.isLetterOrDigit()) {
                            if (e in "pPxuckNQE0") return none
                            endRun(); next = i + 2
                            if (quant(next)) next = skipQuant(next).takeIf { it >= 0 } ?: return none
                            i = next; continue
                        }
                        lit = e; next = i + 2
                    }
                    '(', '[', '.', '^', '$' -> {
                        if (c == '(' && re.getOrNull(i + 1) == '?' && (re.getOrNull(i + 2) ?: return none) !in ":=!<>") return none
                        endRun()
                        next = when (c) { '(' -> groupEnd(i); '[' -> classEnd(i); else -> i }
                        if (next < 0) return none; next++
                        if (quant(next)) next = skipQuant(next).takeIf { it >= 0 } ?: return none
                        i = next; continue
                    }
                    else -> { lit = c; next = i + 1 }
                }
                if (quant(next)) {
                    if (re[next] == '+') { run.append(lit); if (inPrefix) prefix.append(lit) }
                    endRun(); i = skipQuant(next).takeIf { it >= 0 } ?: return none; continue
                }
                run.append(lit); if (inPrefix) prefix.append(lit); i = next
            }
            endRun()
            return prefix.toString() to best
        }

        fun parse(json: String): ChatRules = (gson.fromJson(json, RulesFile::class.java) ?: RulesFile()).let { ChatRules(it.custom, it.block) }
        fun merged(user: ChatRules, base: ChatRules) = ChatRules(user.custom + base.custom, user.block + base.block)
        fun bundled(): ChatRules = bundledText()?.let(::parse) ?: ChatRules(emptyList(), emptyList())
        fun bundledText(): String? = ChatRules::class.java.getResourceAsStream("/chat/hidden.json")?.bufferedReader()?.use { it.readText() }
    }

    private class RulesFile(val version: Int = 0, val custom: List<Custom> = emptyList(), val block: List<Block> = emptyList())
}
