package com.devgineerclient.splits

// Since Hypixel's Oct 2026 boss update, n counting server ticks from his first line:
// hit 1 at 20%: he leaves mid at 81-84, can't be hit for 7, and is back on mid at ~93-125 (F7), up to ~158 (M7).
// The kill: ARGH! at 269-273 (slot 265, n = 5 mod 20); he dies on a later grid tick, 365 earliest, TNT burst 4-12 after.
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

    // ARGH! is said 4-8 after the grid tick the floor lifted on; 265 until it comes.
    private fun floorLift(): Int = rel(argh)?.let { maxOf(FIRST_SLOT, grid(it - ARGH_DELAY)) } ?: FIRST_SLOT

    fun line(tick: Int): String? {
        if (!active) return null
        val n = tick - n0()
        val l1 = rel(left1); val b1 = rel(back1)

        // Hit 1: from the end of the sidestep to his teleport back.
        if (b1 == null) {
            val open = (l1 ?: L1) + SIDESTEP
            if (l1 == null || n < open) return wait(1, 20, open - n)
            return now("§e20%", B1_DEADLINE - n, 0)
        }
        val lift = floorLift()
        val death = lift + KILL

        // The kill: from the floor lifting to the first grid tick he can die on.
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
        // Later than this was never seen, so it's where hit 1 stops counting as on time, not a known cost.
        const val B1_DEADLINE = 158
        const val KILL = 100
        val START_LINES = setOf(
            "[BOSS] Necron: Finally, I heard so much about you. The Eye likes you very much.",
            "[BOSS] Necron: You went further than any human before, congratulations.",
        )
        const val ARGH = "[BOSS] Necron: ARGH!"
        // Pre-update death line, still handled should it come.
        const val END_LINE = "[BOSS] Necron: All this, for nothing..."
        const val OFF_MID = 0.5
        const val ON_MID = 0.05

        fun grid(n: Int): Int = if (n <= 5) 5 else 5 + ((n - 5 + 19) / 20) * 20
    }
}
