package com.engineerclient.splits

import com.engineerclient.dungeon.F7Boss
import java.util.Locale

// Necron's split ends at EXTRA STATS on F7 (no end animation since the Oct 2026 boss update); on M7 at the Wither
// King's first line, said once every relic is placed, and Dragons run from there to EXTRA STATS.

data class Stamp(val realMs: Long, val tick: Int)

// [stop] is null while running; the HUD counts it up to now.
data class Split(val label: String, val start: Stamp, val stop: Stamp?)

object SplitFormat {

    fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.2f", ms / 1000.0) + "s"

    fun minutes(ms: Long): String {
        // Rounded to the tenth before splitting, so 119.97 s carries to 2m 0.0s, not 1m 60.0s.
        val tenths = Math.round(ms / 100.0)
        val secs = String.format(Locale.ROOT, "%.1f", tenths % 600 / 10.0) + "s"
        return if (tenths < 600) secs else "${tenths / 600}m $secs"
    }
}

class SplitTracker {

    private var start: Stamp? = null
    private val starts = arrayOfNulls<Stamp>(PHASES.size)
    private var end: Stamp? = null

    fun reset() {
        start = null; end = null
        starts.fill(null)
        pending = null
    }

    private class Pending(val phase: Int, val before: (String) -> Clock, val head: Clock)

    data class Clock(val ms: Long, val ticks: Int)

    private var pending: Pending? = null

    // Earlier phases are filled in back from the start so Pace and Enter read as if they had been played.
    fun startAt(label: String, before: (String) -> Clock, now: Stamp? = null, head: Clock = Clock(0, 0)) {
        reset()
        val i = PHASES.indexOfFirst { it.label == label }.takeIf { it >= 0 } ?: return
        pending = Pending(i, before, head)
        if (now != null) fill(now)
    }

    private fun fill(at: Stamp) {
        val p = pending ?: return
        pending = null
        var s = Stamp(at.realMs - p.head.ms, at.tick - p.head.ticks)
        starts[p.phase] = s
        for (j in p.phase - 1 downTo 0) {
            val c = p.before(PHASES[j].label)
            s = Stamp(s.realMs - c.ms, s.tick - c.ticks)
            starts[j] = s
        }
        start = starts[0]
    }

    fun onChat(msg: String, at: Stamp) {
        pending?.let { p ->
            if (PHASES[p.phase].starts(msg)) fill(at)
            return
        }
        if (start == null) {
            if (msg == MORT) { start = at; starts[0] = at }
            return
        }
        if (end != null) return
        if (EXTRA_STATS.matches(msg)) { end = at; return }
        for (i in 1 until PHASES.size) {
            if (starts[i] == null && PHASES[i].starts(msg)) starts[i] = at
        }
    }

    fun splits(): List<Split> = PHASES.indices.mapNotNull { i ->
        val from = starts[i] ?: return@mapNotNull null
        val next = (i + 1 until PHASES.size).firstNotNullOfOrNull { starts[it] }
        Split(PHASES[i].label, from, next ?: end)
    }

    val running get() = start != null && end == null

    fun counting(label: String): Boolean {
        if (end != null) return false
        for (i in PHASES.indices.reversed()) if (starts[i] != null) return PHASES[i].label == label
        return false
    }

    fun split(label: String): Split? {
        for (i in PHASES.indices) {
            if (PHASES[i].label != label) continue
            val from = starts[i] ?: return null
            var next: Stamp? = null
            for (j in i + 1 until PHASES.size) { val s = starts[j]; if (s != null) { next = s; break } }
            return Split(PHASES[i].label, from, next ?: end)
        }
        return null
    }

    private class Phase(val label: String, val starts: (String) -> Boolean)

    companion object {
        // Mort's line starts the first; -1 needs no run start, so a rejoined run still reads.
        fun phaseOf(msg: String): Int {
            if (msg == MORT) return 0
            for (i in PHASES.size - 1 downTo 1) if (PHASES[i].starts(msg)) return i
            return -1
        }

        fun label(phase: Int): String? = PHASES.getOrNull(phase)?.label

        const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."

        const val OPEN = "&aOpen"
        const val BLOOD = "&cBlood"
        const val PORTAL = "&dPortal"
        const val MAXOR = "&5Maxor"
        const val STORM = "&bStorm"
        const val TERMS = "&6Terms"
        const val GOLDOR = "&eGoldor"
        const val NECRON = "&cNecron"
        const val DRAGONS = "&dDragons"

        // Comes 64-69 ticks after the last relic goes in (180 recorded M7 runs); the rest of his opening is scripted (+62, +124, +310).
        const val RELICS_PLACED = "[BOSS] Wither King: You... again?"

        val EXTRA_STATS = Regex("^ +> EXTRA STATS <$")

        // The Watcher's greeting varies, so any line of his opens Blood; the one-shot guard in [onChat] makes it the first.
        private val PHASES = listOf(
            Phase(OPEN) { false },
            Phase(BLOOD) { it.startsWith("[BOSS] The Watcher: ") },
            Phase(PORTAL) { it == "[BOSS] The Watcher: You have proven yourself. You may pass." },
            Phase(MAXOR) { it == F7Boss.MAXOR_START },
            Phase(STORM) { it == F7Boss.STORM_START },
            Phase(TERMS) { it == F7Boss.GOLDOR_START },
            Phase(GOLDOR) { it == F7Boss.CORE_OPEN },
            // "Finally, I heard so much about you." is never said on F7; Necron's first line there
            // is always this one.
            Phase(NECRON) { it == "[BOSS] Necron: You went further than any human before, congratulations." },
            Phase(DRAGONS) { it == RELICS_PLACED },
        )
    }
}
