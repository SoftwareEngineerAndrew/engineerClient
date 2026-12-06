package com.engineerclient.waterboard

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.random.Random

// Plan to switch to if the next flip goes wrong (packet outside its window, or none = missed), solved from the live board while
// you walk to it: on the failure the swap is instant and its flips start Reaction Time later (live replan adds planning time).
// base: board at plan start, committed: flips up to it (deviated one incl.) -> used only if the live board reaches the same base.
class Backup(val base: WaterSim, val committed: List<Flip>, val plan: Plan)

class Backups(val plan: List<Flip>, val next: Flip, val lead: Int, val objective: Objective) {
    val byTick = ConcurrentHashMap<Int, Backup>()
    private val tasks = ArrayList<Future<*>>()

    fun cancel() { tasks.forEach { it.cancel(true) } }

    fun start(planner: Planner, spacing: Planner.Spacing, head: WaterSim, window: IntRange) {
        for (t in ticks(next, window, head.time + 1)) tasks += pool.submit {
            if (Thread.currentThread().isInterrupted) return@submit
            runCatching { solve(planner, spacing, head, plan, next, t, missedAt(next, window), lead, objective, Random.Default) }
                .getOrNull()?.let { byTick[t] = it }
        }
    }

    companion object {
        const val MISSED = Int.MIN_VALUE
        const val LATE = 6
        const val EARLY = 3
        const val BUDGET = 200L

        // WaterBoardSolver's overdue rule: no packet by then = missed
        fun missedAt(next: Flip, window: IntRange) = next.tick + window.last + 6

        // Deviations the shown plan may not survive, likeliest first: just outside the window, outward; missed after the late ones
        // reachable before it's declared. earliest: board before it is already simulated -> can't be based on.
        fun ticks(next: Flip, window: IntRange, earliest: Int): List<Int> {
            val out = ArrayList<Int>()
            for (k in 1..LATE) {
                out += next.tick + window.last + k
                if (k <= EARLY) out += next.tick + window.first - k
            }
            return out.filter { it >= earliest } + MISSED
        }

        // Backup for the next flip landing on `at` (MISSED: never, noticed at `detect`). Kept old plan if new isn't clearly better.
        fun solve(planner: Planner, spacing: Planner.Spacing, head: WaterSim, plan: List<Flip>, next: Flip, at: Int, detect: Int,
                  lead: Int, objective: Objective, rnd: Random, budgetMs: Long = BUDGET): Backup {
            val others = plan.toMutableList().also { it.remove(next) }
            val flips = (if (at == MISSED) others else others + Flip(at, next.lever)).sortedBy { it.tick }
            val start = (if (at == MISSED) detect else at) + lead
            val committed = flips.filter { it.tick <= start }
            val base = head.copy()
            val bits = HashMap<Int, Int>()
            for (f in committed) if (f.tick > base.time) bits.merge(f.tick, 1 shl f.lever) { a, b -> a xor b }
            while (base.time < start) base.step(bits[base.time + 1] ?: 0)
            val rest = flips.filter { it.tick > start }
            val old = if (rest.isEmpty()) null else planner.score(base, rest, objective = objective)
            // you're at the last committed lever on its tick; missed: by the missed lever when noticed
            val last = (committed + if (at == MISSED) listOf(Flip(detect, next.lever)) else emptyList()).maxByOrNull { it.tick }
            val t0 = base.time + 1
            val first = Replan.reach(spacing, t0, last, null)
            val p = planner.plan(base, listOf(rest), budgetMs, rnd, first, threads = 1, objective = objective,
                iterations = Planner.iterations(budgetMs, objective))
            return Backup(base, committed, Replan.pick(old, p, planner.reachable(p.flips, t0, first)))
        }

        private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "ec-waterboard-backup").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    }
}
