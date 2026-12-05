package com.devgineerclient.splits

// Necron hit cue under his sub splits. Since Hypixel Oct 2026 boss update; n = server t from his first line:
// hit1 @20%: leaves mid 81-84 (82 typ), unhittable 7t; once hit, put back on mid ~93-125 (F7), up to ~158 (M7).
// kill: floor lifts on grid (n=5 mod 20), slot 265; ARGH! at 269-273 regardless of hit1 lateness. Death on later grid t, earliest 365; TNT burst 4-12 after (typ 369-377).
// One grid t late -> burst ~391; slower -> he leaves mid again ~492. Death = TNT burst (onDeath) or END_LINE. Other hits no effect. No MC deps: module feeds pos, TNT, clock.
class NecronHitCue {

    private var start: Int? = null
    private var left1: Int? = null
    private var back1: Int? = null
    private var argh: Int? = null
    private var ended = false

    fun reset() { start = null; left1 = null; back1 = null; argh = null; ended = false }

    fun onStart(tick: Int) { reset(); start = tick }

    fun onDeath() { if (start != null) ended = true }

    fun onChat(msg: String, tick: Int) {
        when {
            msg in START_LINES -> onStart(tick)
            msg == ARGH -> if (start != null && !ended && argh == null) argh = tick
            msg == END_LINE -> onDeath()
        }
    }

    fun onPosition(tick: Int, fromMid: Double) {
        if (start == null || ended) return
        when {
            left1 == null -> if (fromMid > OFF_MID) left1 = tick
            back1 == null -> if (fromMid < ON_MID) back1 = tick
        }
    }

    val active get() = start != null && !ended

    private fun n0() = start ?: 0
    private fun rel(t: Int?) = t?.let { it - n0() }

    // ARGH! said 4-8t after floor-lift grid t; 265 until it comes.
    private fun floorLift(): Int = rel(argh)?.let { maxOf(FIRST_SLOT, grid(it - ARGH_DELAY)) } ?: FIRST_SLOT

    fun line(tick: Int): String? {
        if (!active) return null
        val n = tick - n0()
        val l1 = rel(left1); val b1 = rel(back1)

        // hit1 window: sidestep end -> teleport back
        if (b1 == null) {
            val open = (l1 ?: L1) + SIDESTEP
            if (l1 == null || n < open) return wait(1, 20, open - n)
            return now("§e20%", B1_DEADLINE - n, 0)
        }
        val lift = floorLift()
        val death = lift + KILL

        // kill window: floor lift -> first grid t he can die on
        if (n < lift && argh == null) return done(b1) + " §8· " + wait(2, null, lift - n)
        return now("§ckill", death - n, grid(n) - death)
    }

    private fun wait(hit: Int, pct: Int?, ticks: Int) =
        "§7" + (if (pct == null) "Kill" else "Hit $hit §e$pct%") + " §7in §f" + SplitFormat.seconds(ticks.coerceAtLeast(0) * 50L)

    private fun now(what: String, left: Int, lost: Int) =
        if (left >= 0 && lost <= 0) "§6§lHIT NOW $what §7· §f" + SplitFormat.seconds(left * 50L) + " §7left"
        else "§c§lHIT NOW $what §7· §clate" + (if (lost > 0) " +" + SplitFormat.seconds(lost * 50L) else "")

    private fun done(b1: Int) = if (b1 <= B1_DEADLINE) "§aHit 1 on time" else "§eHit 1 in, late"

    companion object {
        const val L1 = 82
        const val SIDESTEP = 7
        const val FIRST_SLOT = 265
        const val ARGH_DELAY = 8
        // Latest back-on-mid seen still making ARGH! on 265 (M7; F7 ~125). Later never observed -> cutoff for "on time", not a known cost.
        const val B1_DEADLINE = 158
        // earliest death = floor lift + 100 (365)
        const val KILL = 100
        val START_LINES = setOf(
            "[BOSS] Necron: Finally, I heard so much about you. The Eye likes you very much.",
            "[BOSS] Necron: You went further than any human before, congratulations.",
        )
        const val ARGH = "[BOSS] Necron: ARGH!"
        // Pre-update death line, still handled.
        const val END_LINE = "[BOSS] Necron: All this, for nothing..."
        // dist from mid (server pos): sidestep off / teleport back
        const val OFF_MID = 0.5
        const val ON_MID = 0.05

        fun grid(n: Int): Int = if (n <= 5) 5 else 5 + ((n - 5 + 19) / 20) * 20
    }
}
