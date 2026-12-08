package com.engineerclient.splits

import com.engineerclient.dungeon.F7Boss
import java.util.Locale

data class Stamp(val realMs: Long, val tick: Int)
data class Split(val label: String, val start: Stamp, val stop: Stamp?)

object SplitFormat {
    fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.2f", ms / 1000.0) + "s"
    fun minutes(ms: Long): String {
        val tenths = Math.round(ms / 100.0)
        val secs = String.format(Locale.ROOT, "%.1f", tenths % 600 / 10.0) + "s"
        return if (tenths < 600) secs else "${tenths / 600}m $secs"
    }
    fun line(label: String, realMs: Long, ticks: Long, fmt: (Long) -> String = ::seconds) =
        label.take(2).replace('&', '§').let { c -> "$c${label.drop(2)} §b> $c${fmt(realMs)} §8(§7${fmt(ticks * 50L)}§8)" }
}

class SplitTracker {
    data class Clock(val ms: Long, val ticks: Int)
    private class Pending(val phase: Int, val before: (String) -> Clock, val head: Clock)
    private class Phase(val label: String, val starts: (String) -> Boolean)

    private var start: Stamp? = null; private val starts = arrayOfNulls<Stamp>(PHASES.size); private var end: Stamp? = null; private var pending: Pending? = null
    fun reset() { start = null; end = null; pending = null; starts.fill(null) }

    fun startAt(label: String, before: (String) -> Clock, now: Stamp? = null, head: Clock = Clock(0, 0)) {
        reset(); val i = PHASES.indexOfFirst { it.label == label }.takeIf { it >= 0 } ?: return
        pending = Pending(i, before, head); if (now != null) fill(now)
    }

    private fun fill(at: Stamp) {
        val p = pending ?: return; pending = null
        var s = Stamp(at.realMs - p.head.ms, at.tick - p.head.ticks); starts[p.phase] = s
        for (j in p.phase - 1 downTo 0) { val c = p.before(PHASES[j].label); s = Stamp(s.realMs - c.ms, s.tick - c.ticks); starts[j] = s }
        start = starts[0]
    }

    fun onChat(msg: String, at: Stamp) {
        pending?.let { if (PHASES[it.phase].starts(msg)) fill(at); return }
        if (start == null) { if (msg == MORT) { start = at; starts[0] = at }; return }
        if (end != null) return
        if (EXTRA_STATS.matches(msg)) { end = at; return }
        for (i in 1 until PHASES.size) if (starts[i] == null && PHASES[i].starts(msg)) starts[i] = at
    }

    fun splits() = PHASES.indices.mapNotNull { i -> starts[i]?.let { Split(PHASES[i].label, it, (i + 1 until PHASES.size).firstNotNullOfOrNull { k -> starts[k] } ?: end) } }
    val running get() = start != null && end == null
    fun counting(label: String): Boolean { if (end != null) return false; for (i in PHASES.indices.reversed()) if (starts[i] != null) return PHASES[i].label == label; return false }
    fun split(label: String): Split? {
        for (i in PHASES.indices) if (PHASES[i].label == label) {
            val from = starts[i] ?: return null
            var next: Stamp? = null; for (j in i + 1 until PHASES.size) starts[j]?.let { next = it; break }
            return Split(label, from, next ?: end)
        }
        return null
    }

    companion object {
        fun phaseOf(msg: String): Int { if (msg == MORT) return 0; for (i in PHASES.size - 1 downTo 1) if (PHASES[i].starts(msg)) return i; return -1 }
        fun label(phase: Int) = PHASES.getOrNull(phase)?.label
        const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
        const val OPEN = "&aOpen"; const val BLOOD = "&cBlood"; const val PORTAL = "&dPortal"; const val MAXOR = "&5Maxor"; const val STORM = "&bStorm"
        const val TERMS = "&6Terms"; const val GOLDOR = "&eGoldor"; const val NECRON = "&cNecron"; const val DRAGONS = "&dDragons"
        const val RELICS_PLACED = "[BOSS] Wither King: You... again?"
        val EXTRA_STATS = Regex("^ +> EXTRA STATS <$")
        private val PHASES = listOf(
            Phase(OPEN) { false }, Phase(BLOOD) { it.startsWith("[BOSS] The Watcher: ") },
            Phase(PORTAL) { it == "[BOSS] The Watcher: You have proven yourself. You may pass." },
            Phase(MAXOR) { it == F7Boss.MAXOR_START }, Phase(STORM) { it == F7Boss.STORM_START }, Phase(TERMS) { it == F7Boss.GOLDOR_START },
            Phase(GOLDOR) { it == F7Boss.CORE_OPEN }, Phase(NECRON) { it == "[BOSS] Necron: You went further than any human before, congratulations." },
            Phase(DRAGONS) { it == RELICS_PLACED },
        )
    }
}

class BossMoments {
    var watcherHandle: Stamp? = null; private set; private var watcherMoved: Stamp? = null; private var allIn: Stamp? = null
    fun reset() { watcherHandle = null; watcherMoved = null; allIn = null }
    fun onChat(msg: String, at: Stamp) { if (msg == "[BOSS] The Watcher: Let's see how you can handle this." && watcherHandle == null) watcherHandle = at }
    fun onWatcherMoved(at: Stamp) { if (watcherHandle != null && watcherMoved == null) watcherMoved = at }
    val waitingForWatcher get() = watcherHandle != null && watcherMoved == null
    fun onEveryoneInCore(at: Stamp) { if (allIn == null) allIn = at }
    val waitingForCore get() = allIn == null
}
