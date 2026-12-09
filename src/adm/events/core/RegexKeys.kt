package com.adm.events.core

// Derives ChatKeys from a regex so a listener keyed on its own patterns cannot drift from them. Sound by construction:
// every line the regex accepts matches one of the derived keys (keys are a necessary condition, never sufficient).
// fullMatch = the caller uses Regex.matches (whole line), so the pattern is implicitly anchored at both ends.
// Per top-level alternative: fully literal and anchored both ends -> exact; literal run at an anchored start -> prefix;
// literal run at an anchored end -> suffix; otherwise the longest required literal run -> contains. An alternative with no
// required literal makes the whole regex unkeyable (null): the caller must then stay unkeyed rather than guess.
// Anything this parser doesn't model exactly is unkeyable: options/flags, inline flags, \Q..\E, \c, letter or digit
// escapes other than known classes/assertions and control literals, nested classes. '$' anchors only under fullMatch
// (find() also matches before a final line terminator).
object RegexKeys {
    private const val BREAK_ESCAPES = "dDsSwWbBAGZzhHvVRX"

    fun of(regex: Regex, fullMatch: Boolean): ChatKeys? {
        if (regex.options.isNotEmpty() || regex.toPattern().flags() != 0) return null
        val pattern = regex.pattern
        if (!modelled(pattern)) return null
        val alts = splitTopLevel(pattern) ?: return null
        var keys: ChatKeys? = null
        for (alt in alts) {
            val k = alternative(alt, fullMatch) ?: return null
            keys = if (keys == null) k else keys + k
        }
        return keys
    }

    fun ofAll(regexes: Collection<Regex>, fullMatch: Boolean): ChatKeys? {
        var keys: ChatKeys? = null
        for (r in regexes) {
            val k = of(r, fullMatch) ?: return null
            keys = if (keys == null) k else keys + k
        }
        return keys
    }

    // constructs that change how the rest is read: \Q, \c (takes any next char), inline flags, nested classes
    private fun modelled(p: String): Boolean {
        var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> {
                    if (i + 1 >= p.length) return false
                    val e = p[i + 1]
                    if (e == 'Q' || e == 'E' || e == 'c') return false
                    i += 2; continue
                }
                c == '[' -> { i = classEnd(p, i) ?: return false; continue }
                c == '(' && i + 2 < p.length && p[i + 1] == '?' && (p[i + 2].isLetter() || p[i + 2] == '-') -> return false
            }
            i++
        }
        return true
    }

    // Splits on '|' outside groups/classes; null on unbalanced input.
    private fun splitTopLevel(p: String): List<String>? {
        val out = ArrayList<String>()
        var depth = 0; var start = 0; var i = 0
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> { i += 2; continue }
                c == '[' -> { i = classEnd(p, i) ?: return null; continue }
                c == '(' -> depth++
                c == ')' -> { depth--; if (depth < 0) return null }
                c == '|' && depth == 0 -> { out += p.substring(start, i); start = i + 1 }
            }
            i++
        }
        if (depth != 0) return null
        out += p.substring(start)
        return out
    }

    // One alternative as a sequence of atoms: literal chars (escaped punctuation included) or "breaks" (anything else).
    private fun alternative(a: String, fullMatch: Boolean): ChatKeys? {
        var p = a
        var anchoredStart = fullMatch
        val anchoredEnd = fullMatch
        if (p.startsWith("^")) { anchoredStart = true; p = p.substring(1) }

        // runs of required literal text, with whether each run touches the start / end of the alternative
        val runs = ArrayList<String>()
        val cur = StringBuilder()
        var firstRunAtStart = false
        var lastRunAtEnd = false
        var sawBreak = false
        var i = 0
        fun flush() { if (cur.isNotEmpty()) { if (runs.isEmpty() && !sawBreak) firstRunAtStart = true; runs += cur.toString(); cur.setLength(0) } }
        fun brk() { flush(); sawBreak = true }
        while (i < p.length) {
            val c = p[i]
            var lit: Char? = null
            var atomEnd: Int
            when {
                c == '\\' -> {
                    if (i + 1 >= p.length) return null
                    val e = p[i + 1]
                    lit = when {
                        !e.isLetterOrDigit() -> e
                        e in BREAK_ESCAPES -> null // class / assertion
                        e == 'n' -> '\n'; e == 't' -> '\t'; e == 'r' -> '\r'; e == 'f' -> '\u000C'
                        e == 'a' -> '\u0007'; e == 'e' -> '\u001B'
                        else -> return null // \u \x \0 \p \k \N backreferences ...: not modelled
                    }
                    atomEnd = i + 2
                }
                // trailing '$': strict end only under fullMatch (anchoredEnd already set); else no end anchor
                c == '$' && i == p.length - 1 -> { i++; continue }
                c == '$' || c == '^' -> atomEnd = i + 1 // zero-width assertion inside the alternative
                c == '(' -> { atomEnd = groupEnd(p, i) ?: return null }
                c == '[' -> { atomEnd = classEnd(p, i) ?: return null }
                c == '.' -> atomEnd = i + 1
                c == '?' || c == '*' || c == '+' || c == '{' -> return null // stray quantifier: give up
                else -> { lit = c; atomEnd = i + 1 }
            }
            // quantifier after the atom: the atom is optional or repeated -> not a fixed literal
            var q = atomEnd
            if (q < p.length && (p[q] == '?' || p[q] == '*' || p[q] == '+')) q++
            else if (q < p.length && p[q] == '{') { val close = p.indexOf('}', q); if (close < 0) return null; q = close + 1 }
            if (q < p.length && (p[q] == '?' || p[q] == '+')) q++ // lazy / possessive
            if (lit != null && q == atomEnd) cur.append(lit) else brk()
            i = q
        }
        if (cur.isNotEmpty()) { lastRunAtEnd = true }
        flush()
        if (runs.isEmpty()) return null
        if (runs.size == 1 && !sawBreak && anchoredStart && anchoredEnd) return ChatKeys.exact(runs[0])
        if (firstRunAtStart && anchoredStart) return ChatKeys.prefix(runs[0])
        if (lastRunAtEnd && anchoredEnd) return ChatKeys.suffix(runs[runs.size - 1])
        return ChatKeys.contains(runs.maxBy { it.length })
    }

    private fun groupEnd(p: String, open: Int): Int? {
        var depth = 0; var i = open
        while (i < p.length) {
            val c = p[i]
            when {
                c == '\\' -> { i += 2; continue }
                c == '[' -> { i = classEnd(p, i) ?: return null; continue }
                c == '(' -> depth++
                c == ')' -> { depth--; if (depth == 0) return i + 1 }
            }
            i++
        }
        return null
    }

    // End (exclusive) of the class opening at `open`; a leading ']' (after an optional '^') is literal, as in
    // java.util.regex. Null when unclosed or nested (an unescaped '[' inside: union/intersection, not modelled).
    private fun classEnd(p: String, open: Int): Int? {
        var i = open + 1
        if (i < p.length && p[i] == '^') i++
        if (i < p.length && p[i] == ']') i++
        while (i < p.length) {
            when (p[i]) {
                '\\' -> i++
                '[' -> return null
                ']' -> return i + 1
            }
            i++
        }
        return null
    }
}
