package com.engineerclient.splits

import com.engineerclient.dungeon.F7Boss
import java.util.Locale

// Pure (headless-testable): feed chat + clock stamps, read splits. Splits (start line -> next split's): Open run start ->
// Watcher's first line; Blood -> "You have proven yourself"; Portal -> Maxor first line; Maxor; Storm; Terms -> core opening;
// Goldor -> Necron first line; Necron -> EXTRA STATS on F7 (no end animation since 5 Oct 2026 boss update; no "All this, for
// nothing..."), on M7 -> Wither King "You... again?" (all relics placed); Dragons (M7) -> EXTRA STATS.
// Derived: Pace = all so far, Enter = Open+Blood+Portal. A split appears only once started.

// Real ms + server tick count.
data class Stamp(val realMs: Long, val tick: Int)

// stop null while running; HUD counts to now.
data class Split(val label: String, val start: Stamp, val stop: Stamp?)

object SplitFormat {

    fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.2f", ms / 1000.0) + "s"

    fun minutes(ms: Long): String {
        // Round to tenth first: 119.97s -> 2m 0.0s, not 1m 60.0s.
        val tenths = Math.round(ms / 100.0)
        val secs = String.format(Locale.ROOT, "%.1f", tenths % 600 / 10.0) + "s"
        return if (tenths < 600) secs else "${tenths / 600}m $secs"
    }
}

// onChat with colour codes stripped; reset on world load.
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

    // P3 Sim: run starts at label's phase; earlier phases backfilled as before() long so Pace/Enter read as played. now -> starts
    // then (no own line), head already into it; else on its usual line.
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

    // = split(label)?.stop == null, without the Split.
    fun open(label: String): Boolean {
        for (i in PHASES.indices) {
            if (PHASES[i].label != label) continue
            if (starts[i] == null) return false
            for (j in i + 1 until PHASES.size) if (starts[j] != null) return false
            return end == null
        }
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
        // Phase msg starts; Mort's line = first; -1 none. No run start needed -> rejoined run still reads.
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

        // M7: 64-69t after last relic placed (180 recorded M7 runs); rest of his opening scripted (+62, +124, +310).
        const val RELICS_PLACED = "[BOSS] Wither King: You... again?"

        val EXTRA_STATS = Regex("^ +> EXTRA STATS <$")

        // Watcher greeting varies -> any line of his opens Blood (onChat one-shot guard = first). Other lines verified vs recorded F7 runs.
        private val PHASES = listOf(
            Phase(OPEN) { false },
            Phase(BLOOD) { it.startsWith("[BOSS] The Watcher: ") },
            Phase(PORTAL) { it == "[BOSS] The Watcher: You have proven yourself. You may pass." },
            Phase(MAXOR) { it == F7Boss.MAXOR_START },
            Phase(STORM) { it == F7Boss.STORM_START },
            Phase(TERMS) { it == F7Boss.GOLDOR_START },
            Phase(GOLDOR) { it == F7Boss.CORE_OPEN },
            // F7 never says "Finally, I heard so much about you."; this is always Necron's first line there.
            Phase(NECRON) { it == "[BOSS] Necron: You went further than any human before, congratulations." },
            Phase(DRAGONS) { it == RELICS_PLACED },
        )
    }
}
