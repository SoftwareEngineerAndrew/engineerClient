package com.engineerclient.terminals.roles

/** One stack alert per section: what to show each tick. Nothing here touches Minecraft. */
class StackTracker {
    fun interface Done { fun done(n: Int): Boolean }

    private var section = 0
    private var found: MelodyStack.Found? = null
    private var stack: String? = null
    private var alerted = false
    private var ticks = 0

    val up get() = stack != null

    fun reset() {
        section = 0; found = null; stack = null; alerted = false; ticks = 0
    }

    /** Whether to look for melody this tick: not once alerted, nor once a strong source has said where it is. */
    fun needsFind(sec: Int) = sec != section || !alerted && found?.strong != true

    /** The stack to show this tick, else null. [mine] null: your class isn't known yet, so it waits. */
    fun tick(sec: Int, find: MelodyStack.Found?, mine: SectionRole?, done: Done, repeat: Int): String? {
        if (sec == 0) { reset(); return null }
        if (sec != section) { reset(); section = sec }
        if (!alerted) {
            if (find != null && found?.strong != true) found = find
            val m = found?.terminal ?: return null
            if (done.done(m) || mine == null) return null
            val s = MelodyStack.stackFor(mine, m) ?: return null
            stack = s; alerted = true; ticks = 0
            return s
        }
        val s = stack ?: return null
        val m = found?.terminal ?: return null
        val target = s.toIntOrNull()
        if (done.done(m) || target != null && done.done(target)) { stack = null; return null }
        return if (repeat > 0 && ++ticks % repeat == 0) s else null
    }
}
