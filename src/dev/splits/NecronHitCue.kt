package com.devgineerclient.splits

import com.engineerclient.splits.SplitFormat

class NecronHitCue {
    private var start: Int? = null; private var left1: Int? = null; private var back1: Int? = null; private var argh: Int? = null; private var ended = false
    fun reset() { start = null; left1 = null; back1 = null; argh = null; ended = false }
    fun onDeath() { if (start != null) ended = true }

    fun onChat(msg: String, tick: Int) {
        when (msg) {
            in START_LINES -> { reset(); start = tick }
            "[BOSS] Necron: ARGH!" -> if (active && argh == null) argh = tick
            "[BOSS] Necron: All this, for nothing..." -> onDeath()
        }
    }

    fun onPosition(tick: Int, fromMid: Double) {
        if (!active) return
        if (left1 == null) { if (fromMid > 0.5) left1 = tick } else if (back1 == null && fromMid < 0.05) back1 = tick
    }

    val active get() = start != null && !ended

    fun line(tick: Int): String? {
        val s = start ?: return null; if (ended) return null
        val n = tick - s; val l1 = left1?.minus(s); val b1 = back1?.minus(s)
        if (b1 == null) {
            val open = (l1 ?: 82) + 7
            return if (l1 == null || n < open) wait(1, 20, open - n) else now("§e20%", 158 - n, 0)
        }
        val lift = argh?.let { maxOf(265, grid(it - s - 8)) } ?: 265; val death = lift + 100
        return if (n < lift && argh == null) "${if (b1 <= 158) "§aHit 1 on time" else "§eHit 1 in, late"} §8· ${wait(2, null, lift - n)}"
        else now("§ckill", death - n, grid(n) - death)
    }

    private fun wait(hit: Int, pct: Int?, ticks: Int) = "§7${if (pct == null) "Kill" else "Hit $hit §e$pct%"} §7in §f${SplitFormat.seconds(ticks.coerceAtLeast(0) * 50L)}"
    private fun now(what: String, left: Int, lost: Int) = if (left >= 0 && lost <= 0) "§6§lHIT NOW $what §7· §f${SplitFormat.seconds(left * 50L)} §7left" else "§c§lHIT NOW $what §7· §clate${if (lost > 0) " +${SplitFormat.seconds(lost * 50L)}" else ""}"

    companion object {
        val START_LINES = setOf("[BOSS] Necron: Finally, I heard so much about you. The Eye likes you very much.", "[BOSS] Necron: You went further than any human before, congratulations.")
        fun grid(n: Int) = if (n <= 5) 5 else 5 + ((n - 5 + 19) / 20) * 20
    }
}
