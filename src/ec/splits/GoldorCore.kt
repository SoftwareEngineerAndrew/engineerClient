package com.engineerclient.splits

import java.util.Locale

// Goldor sub split: who entered core + when, Goldor setting off; server ticks from "The Core entrance is opening!".
// watched from S4 start: nobody can leave inner chamber (core box z>=54, Hypixel snaps back) -> first seen in = in for good,
// even pre-open (at door). Goldor waits for all alive, sets off 0-2t after last in (max 7; 35 recorded F7 runs); new entries
// ignored from GRACE after. exact = in view tick before entering; in when watch started = no time (pre-S4).
// death while watched = in from death (can't be waited for), marked dead. no MC refs (module feeds) -> headless tests
class GoldorCore {
    // tick = entry server tick; exact = seen tick before; beforeS4 = in at watch start; died = death, not way in
    class Entry(val tick: Int, val exact: Boolean, val beforeS4: Boolean, val died: Boolean = false)

    // watch start tick: S4 start, or core open if S4 unseen
    var startTick: Int? = null; private set
    var openTick: Int? = null; private set
    // server ticks after core open
    var goldorMoved: Int? = null; private set
    var pasted = false
    private val inside = LinkedHashMap<String, Entry>()
    // last look (round) each player in view; look = client tick -> server lag can't fake gap
    private val seen = HashMap<String, Int>()
    private val deadAtStart = HashSet<String>()
    private var round = 0
    // Necron spoke: stop watching (display stays till run end)
    private var necron = false

    private var now = 0

    val watching get() = startTick != null && !necron && goldorMoved.let { g -> g == null || now < openTick!! + g + GRACE }
    val active get() = startTick != null && !necron

    fun reset() { startTick = null; openTick = null; goldorMoved = null; pasted = false; inside.clear(); seen.clear(); deadAtStart.clear(); round = 0; necron = false }

    fun onS4(tick: Int) { if (startTick == null) startTick = tick }

    fun onCoreOpen(tick: Int) {
        if (openTick != null) return
        if (startTick == null) startTick = tick
        openTick = tick
    }

    // each client tick before its observe()s; true while watching
    fun look(tick: Int): Boolean {
        now = tick
        if (!watching) return false
        round++
        return true
    }

    // inCore null = out of view. first look in counts; once in, never out
    fun observe(name: String, inCore: Boolean?, tick: Int) {
        if (!watching || inCore == null) return
        val before = seen.put(name, round)
        if (!inCore || name in inside) return
        // in at first look = in before watch start
        val first = round == 1
        inside[name] = Entry(tick, exact = first || before == round - 1, beforeS4 = first)
    }

    fun onDeath(name: String, tick: Int) {
        if (!watching || name in inside || name in deadAtStart) return
        // dead at first look = died pre-S4, untimed
        if (round == 1) { deadAtStart += name; return }
        inside[name] = Entry(tick, exact = true, beforeS4 = false, died = true)
    }

    fun counted(alive: Collection<String>): List<String> = (alive + inside.filterValues { it.died }.keys).distinct()

    fun onGoldorMoved(tick: Int) {
        val open = openTick ?: return
        if (goldorMoved == null) goldorMoved = tick - open
    }

    fun onNecron() { if (startTick != null) necron = true }

    fun entry(name: String): Entry? = inside[name]

    fun lastIn(alive: Collection<String>): Pair<String, Entry>? {
        if (alive.isEmpty() || alive.any { it !in inside }) return null
        return alive.map { it to inside.getValue(it) }.maxByOrNull { it.second.tick }
    }

    // all alive in on lastIn tick (group leap ties)
    private fun lastNames(alive: Collection<String>): List<String> {
        val t = lastIn(alive)?.second?.tick ?: return emptyList()
        return alive.filter { inside.getValue(it).tick == t }
    }

    // from core open; "in" pre-open, ~ = guess
    private fun time(e: Entry): String {
        val open = openTick
        return when {
            e.beforeS4 -> "already in"
            open == null -> "in"
            else -> (if (e.exact) "" else "~") + secs(e.tick - open)
        }
    }

    // arrival order, me white; green, teal pre-open, last-of-all gold, guess grey ~; missing alive listed w/ "..."
    fun lines(now: Int, me: String?, alive: Collection<String>): List<String> {
        if (startTick == null) return emptyList()
        val open = openTick
        val out = mutableListOf(if (open == null) "§eCore §8(S4)" else "§eCore")
        val last = lastIn(alive)
        val lastNames = lastNames(alive)
        for ((name, e) in inside) {
            val colour = when {
                name in lastNames -> "§6"
                !e.exact -> "§8"
                open == null || e.tick < open -> "§3"
                else -> "§a"
            }
            out += "${if (name == me) "§f" else "§7"}$name $colour${if (e.died) "☠ " else ""}${time(e)}"
        }
        for (name in alive) if (name !in inside) out += "${if (name == me) "§f" else "§7"}$name §8..."
        if (open != null) {
            val gap = goldorMoved?.let { g -> last?.let { " §8(" + signed(open + g - it.second.tick) + " after the last in)" } }.orEmpty()
            out += "§eGoldor moved " + (goldorMoved?.let { "§f" + secs(it) + gap } ?: "§8...")
        }
        return out
    }

    // Paste Last In Core: last of all 5 + time; null if someone out, any guess, or last in pre-S4
    fun pasteLine(alive: Collection<String>): String? {
        val open = openTick ?: return null
        val e = lastIn(alive)?.second ?: return null
        if (alive.any { !inside.getValue(it).exact } || e.beforeS4) return null
        val t = e.tick - open
        return "Last in core: ${lastNames(alive).joinToString(" & ")} ${secs(t)}" + if (t < 0) " (before the core opened)" else ""
    }

    companion object {
        // ticks still watched after Goldor sets off: detected via his pos, can precede last entry by <=2t (35 recorded runs)
        const val GRACE = 10
        fun secs(ticks: Int): String = String.format(Locale.ROOT, "%.2fs", ticks / 20.0)
        private fun signed(ticks: Int) = (if (ticks >= 0) "+" else "-") + secs(Math.abs(ticks))
    }
}
