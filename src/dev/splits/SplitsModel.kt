package com.devgineerclient.splits

import com.engineerclient.dungeon.F7Boss
import java.util.Locale

// Engineer Splits format (11 lines, fixed names/colours/order): Pace &3 total | Open &a start->Watcher 1st line | Blood &c ->
// "You have proven yourself" | Portal &d ->Maxor 1st | Enter &9 =Open+Blood+Portal | Maxor &5 ->Storm 1st | Storm &b ->Goldor 1st |
// Terms &6 ->"The Core entrance is opening!" | Goldor &e ->Necron 1st | Necron &c ->EXTRA STATS (F7; no end anim since Oct 2026
// update) or M7 ->Wither King "You... again?" | Dragons &d M7 ->EXTRA STATS. Split shown only once started; Pace = running total, no PB.
// Pure (no MC): feed chat + clock stamps, read lines.

data class Stamp(val realMs: Long, val tick: Int)

data class Split(val label: String, val start: Stamp, val stop: Stamp?)

object SplitFormat {

    fun seconds(ms: Long): String = String.format(Locale.ROOT, "%.2f", ms / 1000.0) + "s"

    fun minutes(ms: Long): String {
        // round to 0.1 first: 119.97s -> 2m 0.0s not 1m 60.0s
        val tenths = Math.round(ms / 100.0)
        return "${tenths / 600}m " + String.format(Locale.ROOT, "%.1f", tenths % 600 / 10.0) + "s"
    }

    // "${c}${name} &b> ${c}${real}s &8(&7${server}s&8)"
    fun line(label: String, realMs: Long, ticks: Long, format: (Long) -> String = ::seconds): String {
        val colour = label.take(2).replace('&', '§')
        val name = label.drop(2)
        return "$colour$name §b> $colour${format(realMs)} §8(§7${format(ticks * 50L)}§8)"
    }

    fun line(split: Split, now: Stamp): String {
        val stop = split.stop ?: now
        return line(split.label, stop.realMs - split.start.realMs, (stop.tick - split.start.tick).toLong())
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

    // P3 Sim mid-run start: earlier phases back-filled [before] long so Pace/Enter look played. now != null -> starts now, head into it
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

    fun split(label: String): Split? = splits().firstOrNull { it.label == label }

    fun lines(now: Stamp): List<String> {
        val splits = splits()
        if (splits.isEmpty()) return emptyList()
        val out = mutableListOf(total(PACE, splits, now))
        for (split in splits) {
            out += SplitFormat.line(split, now)
            if (split.label == PORTAL) out += total(ENTER, splits.take(3), now)
        }
        return out
    }

    private fun total(label: String, splits: List<Split>, now: Stamp): String {
        var ms = 0L; var ticks = 0L
        for (s in splits) {
            val stop = s.stop ?: now
            ms += stop.realMs - s.start.realMs
            ticks += stop.tick - s.start.tick
        }
        return SplitFormat.line(label, ms, ticks, SplitFormat::minutes)
    }

    private class Phase(val label: String, val starts: (String) -> Boolean)

    companion object {
        const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."

        const val PACE = "&3Pace"
        const val OPEN = "&aOpen"
        const val BLOOD = "&cBlood"
        const val PORTAL = "&dPortal"
        const val ENTER = "&9Enter"
        const val MAXOR = "&5Maxor"
        const val STORM = "&bStorm"
        const val TERMS = "&6Terms"
        const val GOLDOR = "&eGoldor"
        const val NECRON = "&cNecron"
        const val DRAGONS = "&dDragons"

        // M7: all relics placed; 64-69t after last (180 recorded M7 runs)
        const val RELICS_PLACED = "[BOSS] Wither King: You... again?"

        val EXTRA_STATS = Regex("^ +> EXTRA STATS <$")

        // Watcher greeting varies -> any Watcher line opens Blood; onChat guard keeps first
        private val PHASES = listOf(
            Phase(OPEN) { false },
            Phase(BLOOD) { it.startsWith("[BOSS] The Watcher: ") },
            Phase(PORTAL) { it == "[BOSS] The Watcher: You have proven yourself. You may pass." },
            Phase(MAXOR) { it == F7Boss.MAXOR_START },
            Phase(STORM) { it == F7Boss.STORM_START },
            Phase(TERMS) { it == F7Boss.GOLDOR_START },
            Phase(GOLDOR) { it == F7Boss.CORE_OPEN },
            // F7 never says "Finally, I heard so much about you." -> this is always Necron's 1st line
            Phase(NECRON) { it == "[BOSS] Necron: You went further than any human before, congratulations." },
            Phase(DRAGONS) { it == RELICS_PLACED },
        )
    }
}
