package com.engineerclient.terminals

import com.engineerclient.dungeon.F7Boss
import com.adm.events.core.PostGuard
import com.adm.events.core.Event
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.M7Phases

object P3Progress {
    enum class Kind { Terminal, Lever, Device; val word = name.lowercase() }

    class Task(val name: String, val activated: Boolean, val kind: Kind, val done: Int, val total: Int) {
        val action get() = if (activated) "activated" else "completed"
        val last get() = done == total
    }

    interface P3Event : Event
    object Start : P3Event
    class Done(val task: Task) : P3Event
    object Gate : P3Event
    class SectionEnd(val section: Int) : P3Event
    object Core : P3Event

    var running = false; private set
    var section = 1; private set
    var gate = false; private set
    private var last = false
    private var count = 0

    private fun digits(s: String, end: Int): Int {
        var i = end
        while (i > 0 && s[i - 1] in '0'..'9') i--
        return i
    }

    private fun nameChar(c: Char) = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_'

    // "<name> activated|completed a terminal|lever|device! (n/m)"
    fun parse(s: String): Task? {
        if (s.length < 20 || s[s.length - 1] != ')') return null
        val totalAt = digits(s, s.length - 1)
        if (totalAt == s.length - 1 || s[totalAt - 1] != '/') return null
        val doneAt = digits(s, totalAt - 1)
        if (doneAt == totalAt - 1 || doneAt < 3 || s[doneAt - 1] != '(' || s[doneAt - 2] != ' ' || s[doneAt - 3] != '!') return null
        val space = s.indexOf(' ')
        if (space !in 1..16) return null
        for (c in 0 until space) if (!nameChar(s[c])) return null
        val activated = s.startsWith("activated a ", space + 1)
        if (!activated && !s.startsWith("completed a ", space + 1)) return null
        val word = s.substring(space + 13, doneAt - 3)
        val kind = Kind.entries.firstOrNull { it.word == word } ?: return null
        val done = s.substring(doneAt, totalAt - 1).toIntOrNull() ?: return null
        val total = s.substring(totalAt, s.length - 1).toIntOrNull() ?: return null
        return Task(s.substring(0, space), activated, kind, done, total)
    }

    private var lastLine: String? = null
    private var lastTask: Task? = null

    // For same line's later chat events (ModifyChat).
    fun taskOf(s: String): Task? = lastTask?.takeIf { lastLine == s }

    fun line(s: String, task: Task?) {
        if (DungeonUtils.getF7Phase() == M7Phases.Unknown && !com.engineerclient.p3sim.P3Sim.inSim && F7Boss.phase == M7Phases.Unknown) return
        when (s) {
            F7Boss.GOLDOR_START -> if (!running) start()
            F7Boss.CORE_OPEN -> { running = false; Core.postAndCatch() }
            F7Boss.GATE -> {
                if (!running) start()
                gate = true
                Gate.postAndCatch()
                if (last) end()
            }
            else -> {
                val t = task ?: return
                lastLine = s; lastTask = t
                if (!running) start()
                // Count went back = next section (gate line missed).
                if (t.done < count) end()
                count = t.done
                if (PostGuard.wants<Done>()) Done(t).postAndCatch()
                if (t.last) { if (gate || section == 4) end() else last = true }
            }
        }
    }

    private fun start() {
        running = true
        section = 1; gate = false; last = false; count = 0
        Start.postAndCatch()
    }

    private fun end() {
        val ended = section
        section++; gate = false; last = false; count = 0
        if (PostGuard.wants<SectionEnd>()) SectionEnd(ended).postAndCatch()
    }

    // P3 Sim start at section n without prior lines.
    fun simStart(n: Int) {
        running = n in 1..4
        section = n.coerceIn(1, 5); gate = false; last = false; count = 0
    }

    fun reset() {
        running = false
        section = 1; gate = false; last = false; count = 0
        lastLine = null; lastTask = null
    }
}
