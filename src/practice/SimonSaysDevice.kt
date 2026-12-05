package com.engineerclient.practice

// Simon Says (F7 P3 device 1) as Hypixel runs it since Oct 2026 update, measured from recorded runs. Shared by SS Practice + P3 Sim (each draws via Io);
// tick() once per server tick after that tick's presses.
// Start button = start/reset toggle: accepted press while stopped -> fresh pattern at once, round task due ROUND_DELAY t later;
// while started -> reset (round 0, lamps off, buttons gone); reset does NOT cancel round tasks already due nor shows they started.
// Round task: round+1 and show that many lamps; past MAX_ROUNDS completes device. Per-player limiter ~50 ms (LIMIT_MS); dropped press does nothing.
// Show: all lamps off + buttons gone; lamp j at Io.lampTick(j) (8j) lights pattern cell j as it is THEN (later start redraws) and takes its button;
// each lamp off 8t after lit; buttons back at last lamp tick + 10, except under lit lamps.
// Several shows running: buttons return on FIRST one's timer while LAST (round to enter) may still be lighting.
class SimonSaysDevice(private val io: Io) {

    interface Io {
        // MAX_ROUNDS distinct cells 0-15 (row from top, col left->right)
        fun newSequence(): IntArray
        fun lamp(cell: Int, on: Boolean)
        fun button(cell: Int, up: Boolean, pressed: Boolean)
        fun lampTick(j: Int): Int = 8 * j
        fun opened(round: Int) {}
        fun completed(by: String)
    }

    enum class Start { STARTED, RESET, DROPPED, IGNORED }
    // NONE: button absent or still down; IDLE: no round being entered; ROUND: right + round's last -> next round/done in NEXT_ROUND_DELAY t
    enum class Press {
        NONE,
        IDLE,
        RIGHT,
        ROUND,
        WRONG,
    }

    var now = 0L
        private set

    private class Job(val at: Long, val gen: Int, val order: Long, val run: () -> Unit)
    private val jobs = ArrayList<Job>()
    private var gen = 0
    private var order = 0L

    // 0 = this tick's tasks; only clear() drops it
    fun after(ticks: Int, run: () -> Unit) { jobs += Job(now + ticks.coerceAtLeast(0), gen, order++, run) }

    var round = 0
        private set
    var started = false
        private set
    var done = false
        private set
    var sequence = IntArray(MAX_ROUNDS)
        private set
    private var lastStarter = ""
    var accepting = false
        private set
    var next = 0
        private set

    private val lit = BooleanArray(16)
    private val up = BooleanArray(16)
    private val downUntil = LongArray(16)

    // newest show's cells as they light (what a solver shows; older shows' never)
    val shown = ArrayList<Int>()
    private var showId = 0

    private class Last(val tick: Long, val ms: Double)
    private val lastPress = HashMap<String, Last>()
    private val random = java.util.Random()

    fun due(): Int? = if (accepting && next < round) sequence[next] else null

    fun pressable(cell: Int) = up[cell] && downUntil[cell] <= now

    fun tick() {
        while (true) {
            val due = jobs.filter { it.at <= now }
            if (due.isEmpty()) break
            jobs.removeAll(due.toSet())
            for (j in due.sortedBy { it.order }) if (j.gen == gen) j.run()
        }
        now++
    }

    // ms: any clock, same for all of who's presses. limit false = replay of already-accepted presses
    fun start(who: String, ms: Double, limit: Boolean = true): Start {
        if (done) return Start.IGNORED
        if (limit && !limiter(who, ms)) return Start.DROPPED
        if (started) {
            started = false
            reset()
            return Start.RESET
        }
        started = true
        lastStarter = who
        sequence = io.newSequence()
        after(ROUND_DELAY) { nextRound(lastStarter) }
        return Start.STARTED
    }

    private fun limiter(who: String, ms: Double): Boolean {
        // server arrival = ms + network noise
        val at = ms + random.nextGaussian() * JITTER_MS
        val last = lastPress[who]
        if (last != null) {
            val ticks = now - last.tick
            if (ticks <= 0 || ticks == 1L && at - last.ms < LIMIT_MS) return false
        }
        lastPress[who] = Last(now, at)
        return true
    }

    private fun reset() {
        round = 0; accepting = false; next = 0
        clearLamps()
        for (c in 0 until 16) setButton(c, false)
    }

    private fun nextRound(by: String) {
        if (done) return
        round++
        if (round > MAX_ROUNDS) { complete(by); return }
        startShow()
    }

    // round shown w/o start press: fresh pattern, round n at once (after wrong press, or practice mode starting on a round); toggle untouched
    fun showRound(n: Int) {
        if (done) return
        sequence = io.newSequence()
        round = n - 1
        nextRound(lastStarter)
    }

    private fun startShow() {
        clearLamps()
        for (c in 0 until 16) setButton(c, false)
        accepting = false; next = 0
        val id = ++showId
        shown.clear()
        val n = round
        for (j in 0 until n) {
            val light = {
                val cell = sequence[j]
                setLamp(cell, true)
                setButton(cell, false)
                if (id == showId) shown += cell
                after(io.lampTick(j + 1) - io.lampTick(j)) { setLamp(cell, false) }
            }
            val at = io.lampTick(j)
            if (at <= 0) light() else after(at, light)
        }
        after(io.lampTick(n) + 10) { buttonsBack(accept = true) }
    }

    // all buttons back except under lit lamps. accept false: stale buttons of restart after wrong press, presses don't count
    fun buttonsBack(accept: Boolean = false) {
        for (c in 0 until 16) if (!lit[c]) setButton(c, true)
        if (accept && round >= 1 && !accepting && !done) {
            accepting = true
            io.opened(round)
        }
    }

    private fun complete(by: String) {
        done = true
        accepting = false
        gen++
        jobs.clear()
        clearLamps()
        for (c in 0 until 16) setButton(c, false)
        shown.clear()
        io.completed(by)
    }

    fun press(cell: Int, who: String): Press {
        if (!pressable(cell)) return Press.NONE
        io.button(cell, true, true)
        downUntil[cell] = now + 3
        after(3) { if (up[cell]) io.button(cell, true, false) }
        if (!accepting || done) return Press.IDLE
        if (cell == sequence[next]) {
            next++
            if (next < round) return Press.RIGHT
            accepting = false
            after(NEXT_ROUND_DELAY) { nextRound(who) }
            return Press.ROUND
        }
        // wrong: round 0, stopped; buttons go 3t later
        accepting = false; next = 0; started = false; round = 0
        after(3) { for (c in 0 until 16) setButton(c, false) }
        return Press.WRONG
    }

    // full wipe incl tasks/shows: new device
    fun clear() {
        gen++
        jobs.clear()
        round = 0; started = false; done = false; accepting = false; next = 0
        shown.clear()
        lastPress.clear()
        clearLamps()
        for (c in 0 until 16) setButton(c, false)
    }

    private fun setLamp(cell: Int, on: Boolean) {
        if (lit[cell] == on) return
        lit[cell] = on
        io.lamp(cell, on)
    }

    private fun clearLamps() { for (c in 0 until 16) setLamp(c, false) }

    private fun setButton(cell: Int, show: Boolean) {
        if (up[cell] == show) return
        up[cell] = show
        io.button(cell, show, false)
    }

    companion object {
        // 5 before Hypixel Oct 2026 update
        const val MAX_ROUNDS = 4
        // start press -> round task: 4t after handling tick (5 after echo). NEXT_ROUND_DELAY: round's last right press -> next show.
        // LIMIT_MS: press reaching server closer than this after last accepted is dropped. JITTER_MS: per-press arrival noise
        const val ROUND_DELAY = 4
        const val NEXT_ROUND_DELAY = 6
        const val LIMIT_MS = 49.0
        const val JITTER_MS = 6.0
    }
}
