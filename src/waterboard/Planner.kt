package com.engineerclient.waterboard

import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.collections.ArrayDeque
import kotlin.math.*
import kotlin.random.Random

data class Flip(val tick: Int, val lever: Int)
class Plan(val flips: List<Flip>, val solvedAt: Int, val cost: Double, val window: List<IntRange> = emptyList()) {
    val solved get() = solvedAt != WaterSim.NONE
}

object Replan {
    const val SWAP_MARGIN = 10.0

    fun ahead(leadTicks: Int, budgetMs: Long, untouched: Boolean): Int =
        leadTicks + if (untouched) 0 else Math.ceil(budgetMs / 50.0).toInt()

    fun reach(spacing: Planner.Spacing, t0: Int, last: Flip?, walkNow: IntArray?): IntArray = IntArray(7) { lv ->
        maxOf(0, walkNow?.get(lv) ?: 0, if (last == null) 0 else last.tick + spacing.between(last.lever, lv) - t0)
    }

    fun pick(old: Plan?, new: Plan, newReachable: Boolean): Plan = when {
        old == null || !old.solved -> new
        new.solved && newReachable && new.cost + SWAP_MARGIN < old.cost -> new
        else -> old
    }
}
enum class Objective(private val label: String) {
    FASTEST("Fastest"), SAFEST("Safest"), EASIEST("Easiest"), BALANCED("Balanced");
    override fun toString() = label
    val trials get() = this == SAFEST || this == BALANCED
}

class Planner(private val spacing: Spacing = Spacing(), private val hold: Int = HOLD) {
    class Spacing(val minGap: Int = 4, val reach: Double = 4.5, val blocksPerTick: Double = 0.28) {
        private val table = Array(7) { a -> IntArray(7) { b ->
            val pa = Geometry.LEVER_POS[a]; val pb = Geometry.LEVER_POS[b]
            val walk = max(0.0, hypot((pa[0] - pb[0]).toDouble(), (pa[2] - pb[2]).toDouble()) - 2 * reach)
            max(minGap, minGap + ceil(walk / blocksPerTick).toInt())
        } }
        fun between(a: Int, b: Int) = table[a][b]
        fun from(x: Double, z: Double, lever: Int): Int {
            val p = Geometry.LEVER_POS[lever]
            return 2 + ceil(max(0.0, hypot(p[0] + 0.5 - x, p[2] + 0.5 - z) - 4.0) / blocksPerTick).toInt()
        }
    }

    fun plan(base: WaterSim, seeds: List<List<Flip>>, budgetMs: Long, rnd: Random = Random.Default, first: IntArray? = null,
             horizon: Int = 700, threads: Int = THREADS, objective: Objective = Objective.FASTEST, trials: Int = LIVE_TRIALS,
             iterations: Int = Int.MAX_VALUE): Plan {
        val t0 = base.time + 1
        val levers = base.geo.slotLever.distinct().sorted().toIntArray()
        val starts = (seeds.map { normalize(it, t0) } + listOf(emptyList())).distinct()
        val budgetNs = budgetMs * 1_000_000L
        val seedsRnd = LongArray(threads) { rnd.nextLong() }
        fun ev(t: Int = trials, sb: Long = 0x5eed_0000L) = Evaluator(base, t0, horizon, spacing, first, hold, objective, t, sb)
        val runs = if (threads <= 1) listOf(anneal(ev(), starts, budgetNs, iterations, Xorwow(seedsRnd[0]), levers))
        else joinAll((0 until threads).map { k -> pool.submit<List<Pair<List<Flip>, Double>>> { anneal(ev(), starts, budgetNs, iterations, Xorwow(seedsRnd[k]), levers) } })
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val eval = ev()
        val pick = if (!objective.trials) runs.flatten().minByOrNull { it.second }!!.first else {
            val cands = (starts + runs.flatten().map { it.first }).distinct()
            val chkT = if (trials >= 24) 400 else 40
            fun cheapest(k: Int, step: Int): Pair<Int, Double> {
                val c = ev(chkT, 0x0c4ec4L); var at = -1; var low = Double.POSITIVE_INFINITY
                for (i in k until cands.size step step) {
                    if (Thread.currentThread().isInterrupted) break
                    val v = c.cost(cands[i], low); if (v < low) { low = v; at = i }
                }
                return at to low
            }
            val found = if (threads <= 1) listOf(cheapest(0, 1)) else joinAll((0 until threads).map { k -> pool.submit<Pair<Int, Double>> { cheapest(k, threads) } })
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            cands[found.filter { it.first >= 0 }.minWith(compareBy({ it.second }, { it.first })).first]
        }
        val flips = polish(eval, pick)
        val solved = eval.solvedAt(flips)
        return Plan(flips, solved, eval.cost(flips), if (solved != WaterSim.NONE) windows(eval, flips, solved) else emptyList())
    }

    private fun anneal(eval: Evaluator, starts: List<List<Flip>>, budgetNs: Long, iterations: Int, rnd: Xorwow, levers: IntArray): List<Pair<List<Flip>, Double>> {
        val begin = System.nanoTime()
        var best: Pair<List<Flip>, Double>? = null
        val top = ArrayList<Pair<List<Flip>, Double>>()
        fun keep(f: List<Flip>, c: Double) {
            if ((top.size >= 16 && c >= top.last().second) || top.any { it.first == f }) return
            var i = top.size; while (i > 0 && top[i - 1].second > c) i--
            top.add(i, f to c); if (top.size > 16) top.removeAt(16)
        }
        for (s in starts) { val c = eval.cost(s); keep(s, c); if (best == null || c < best.second) best = s to c }
        var cur = best!!.first; var curCost = best.second; var iter = 0
        while (true) {
            val el = System.nanoTime() - begin
            if (el >= budgetNs || iter >= iterations || Thread.currentThread().isInterrupted) break
            iter++
            val temp = 60.0 * (0.5 / 60.0).pow(max(el.toDouble() / budgetNs, iter.toDouble() / iterations))
            val cand = mutate(cur, eval.t0, rnd, levers)
            rnd.mark(); val u = rnd.nextDouble()
            val c = eval.cost(cand, refusedFrom(curCost, u, temp))
            if (c < curCost) rnd.reset()
            if (c < curCost || u < exp((curCost - c) / temp)) { cur = cand; curCost = c; keep(cand, c); if (c < best!!.second) best = cand to c }
            if (iter % 400 == 0 && curCost > best!!.second + 30) { cur = best.first; curCost = best.second }
        }
        return top
    }

    private fun refusedFrom(curCost: Double, u: Double, temp: Double): Double {
        fun refused(c: Double) = c >= curCost && !(u < exp((curCost - c) / temp))
        var b = curCost - temp * ln(u)
        if (b.isNaN() || b == Double.POSITIVE_INFINITY) return Double.POSITIVE_INFINITY
        b += abs(b) * 1e-9 + 1e-6; var n = 0
        while (!refused(b)) { if (++n > 8) return Double.POSITIVE_INFINITY; b += max(1.0, abs(b) * 1e-6) }
        return b
    }

    private fun polish(eval: Evaluator, start: List<Flip>): List<Flip> {
        var cur = start; var c = eval.cost(cur); var changed = true
        while (changed) {
            changed = false
            for (i in cur.indices.reversed()) if (i < cur.size) {
                val t = cur.toMutableList().also { it.removeAt(i) }; val tc = eval.cost(t, c.nextUp())
                if (tc <= c) { cur = t; c = tc; changed = true }
            }
            loop@ for (i in cur.indices) for (j in i + 1 until cur.size) if (cur[i].lever == cur[j].lever) {
                val t = cur.filterIndexed { k, _ -> k != i && k != j }; val tc = eval.cost(t, c.nextUp())
                if (tc <= c) { cur = t; c = tc; changed = true; break@loop }
            }
            for (i in cur.indices) for (d in intArrayOf(-2, -1, 1, 2)) {
                val tick = cur[i].tick + d; if (tick < eval.t0) continue
                val t = cur.toMutableList().also { it[i] = Flip(tick, cur[i].lever) }.sortedBy { it.tick }
                val tc = eval.cost(t, c); if (tc < c) { cur = t; c = tc; changed = true }
            }
        }
        return cur
    }

    fun reachable(flips: List<Flip>, t0: Int, first: IntArray?): Boolean {
        if (flips.isEmpty()) return true
        if (first != null && flips[0].tick < t0 + first[flips[0].lever]) return false
        for (k in 1 until flips.size) if (flips[k].tick - flips[k - 1].tick < spacing.between(flips[k - 1].lever, flips[k].lever)) return false
        return true
    }

    fun score(base: WaterSim, flips: List<Flip>, first: IntArray? = null, horizon: Int = 700, objective: Objective = Objective.FASTEST, trials: Int = LIVE_TRIALS): Plan {
        val t0 = base.time + 1; val eval = Evaluator(base, t0, horizon, spacing, first, hold, objective, trials)
        val f = normalize(flips, t0); val solved = eval.solvedAt(f)
        return Plan(f, solved, eval.cost(f), if (solved != WaterSim.NONE) windows(eval, f, solved) else emptyList())
    }

    private fun windows(eval: Evaluator, flips: List<Flip>, solved: Int) = flips.indices.map { i ->
        fun ok(d: Int): Boolean {
            val t = flips[i].tick + d; if (t < eval.t0) return false
            return eval.solvesCleanlyBy(flips.toMutableList().also { it[i] = Flip(t, flips[i].lever) }.sortedBy { it.tick }, solved + 10)
        }
        var lo = 0; while (lo > -20 && ok(lo - 1)) lo--
        var hi = 0; while (hi < 20 && ok(hi + 1)) hi++
        lo..hi
    }

    private fun normalize(f: List<Flip>, t0: Int) = f.map { if (it.tick < t0) Flip(t0, it.lever) else it }.sortedBy { it.tick }

    private fun mutate(p: List<Flip>, t0: Int, rnd: Random, levers: IntArray): List<Flip> {
        val f = p.toMutableList(); val last = f.maxOfOrNull { it.tick } ?: t0
        fun lv() = if (rnd.nextInt(8) == 0) WaterSim.WATER_LEVER else levers[rnd.nextInt(levers.size)]
        when (if (f.isEmpty()) 0 else rnd.nextInt(12)) {
            0, 1 -> f += Flip(t0 + rnd.nextInt(max(80, last - t0 + 80)), lv())
            2 -> f.removeAt(rnd.nextInt(f.size))
            3 -> { val i = rnd.nextInt(f.size); f[i] = Flip(f[i].tick, lv()) }
            4 -> { val l = lv(); val t = t0 + rnd.nextInt(max(80, last - t0 + 60)); f += Flip(t, l); f += Flip(t + 10 + rnd.nextInt(120), l) }
            5, 6 -> {
                val d = if (rnd.nextBoolean()) rnd.nextInt(-12, 13) else rnd.nextInt(-3, 4)
                val from = f.sortedBy { it.tick }[rnd.nextInt(f.size)].tick
                for (k in f.indices) if (f[k].tick >= from) f[k] = Flip(max(t0, f[k].tick + d), f[k].lever)
            }
            else -> {
                val i = rnd.nextInt(f.size); val d = if (rnd.nextInt(4) == 0) rnd.nextInt(-40, 41) else rnd.nextInt(-6, 7)
                f[i] = Flip(max(t0, f[i].tick + d), f[i].lever)
            }
        }
        return f.sortedBy { it.tick }
    }

    private class Evaluator(val base: WaterSim, val t0: Int, val horizon: Int, val spacing: Spacing, val first: IntArray?, val hold: Int,
                            val objective: Objective, val trials: Int, seedBase: Long = 0x5eed_0000L) {
        private val sim = base.copy(); var wrongs = 0
        private val seeds = LongArray(trials) { seedBase + 7919L * it }; private val rng = Lcg()
        private var ticks = IntArray(16); private var levers = IntArray(16); private var n = 0
        private var deadline = Int.MAX_VALUE; private var clean = false; private var bound = Double.POSITIVE_INFINITY
        private var cut = false; private var partial = 0.0; private var flipCost = 0.0; private var effortCost = 0.0; private var feasCost = 0.0

        fun solvedAt(f: List<Flip>): Int { n = 0; for (fl in f) add(fl.tick, fl.lever); run(null); return sim.solvedAt }
        fun solvesCleanlyBy(f: List<Flip>, by: Int): Boolean {
            deadline = by; clean = true; n = 0; for (fl in f) add(fl.tick, fl.lever); run(null); deadline = Int.MAX_VALUE; clean = false
            return !cut && sim.solvedAt != WaterSim.NONE && sim.solvedAt <= by && wrongs == 0
        }
        private fun add(tick: Int, lever: Int) {
            if (n == ticks.size) { ticks = ticks.copyOf(2 * n); levers = levers.copyOf(2 * n) }
            var j = n++; while (j > 0 && ticks[j - 1] > tick) { ticks[j] = ticks[j - 1]; levers[j] = levers[j - 1]; j-- }
            ticks[j] = tick; levers[j] = lever
        }
        private fun run(rng: Lcg?) {
            sim.setFrom(base); sim.rng = rng; sim.randomRate = if (rng != null) 1.0 / 350 else 0.0
            sim.hold = hold; sim.solvedAt = WaterSim.NONE; cut = false
            val cutting = clean || deadline != Int.MAX_VALUE || bound != Double.POSITIVE_INFINITY
            val wrong0 = base.wrongHits; var i = 0; val end = t0 + horizon
            while (sim.time < end) {
                var bits = 0; while (i < n && ticks[i] == sim.time + 1) { bits = bits xor (1 shl levers[i]); i++ }
                sim.step(bits); if (sim.solvedAt != WaterSim.NONE) break
                if (i >= n && !sim.moving()) { if (sim.closed == 0) sim.solvedAt = sim.openSince; break }
                if (!cutting) continue
                val soonest = if (sim.closed == 0) sim.openSince else sim.time + 1; val w = sim.wrongHits - wrong0
                if (soonest > deadline || (clean && w > 0) || (bound != Double.POSITIVE_INFINITY && total(over(max(0, soonest - t0) + 15.0 * w)) >= bound)) { cut = true; break }
            }
            sim.rng = null; wrongs = sim.wrongHits - wrong0
        }
        private fun over(x: Double) = if (objective.trials) (partial + x) / trials else x
        private fun total(x: Double) = when (objective) { Objective.FASTEST, Objective.SAFEST -> x + flipCost; Objective.EASIEST -> x + flipCost + effortCost; Objective.BALANCED -> x + 0.5 * (flipCost + effortCost) } + feasCost
        private fun outcome() = if (sim.solvedAt != WaterSim.NONE) max(0, sim.solvedAt - t0).toDouble() else 10_000.0 + 1_000.0 * Integer.bitCount(sim.closed)

        fun cost(f: List<Flip>, refuse: Double = Double.POSITIVE_INFINITY): Double {
            flipCost = f.size * when (objective) { Objective.FASTEST -> 2.0; Objective.SAFEST -> 6.0; else -> 40.0 }
            effortCost = if (objective == Objective.EASIEST || objective == Objective.BALANCED) (1 until f.size).sumOf { k ->
                val need = spacing.between(f[k - 1].lever, f[k].lever); val gap = f[k].tick - f[k - 1].tick
                0.5 * (need - spacing.minGap) + if (gap < need + 10) 2.0 * (need + 10 - gap) else 0.0
            } else 0.0
            feasCost = f.indices.sumOf { k ->
                if (k == 0) first?.let { val need = t0 + it[f[0].lever]; if (f[0].tick < need) 20.0 * (need - f[0].tick) else 0.0 } ?: 0.0
                else { val need = spacing.between(f[k - 1].lever, f[k].lever); val gap = f[k].tick - f[k - 1].tick; if (gap < need) 20.0 * (need - gap) else 0.0 }
            }
            bound = refuse
            val x = if (objective.trials) {
                partial = 0.0
                for (k in 0 until trials) {
                    rng.seed(seeds[k]); n = 0; for (fl in f) add(max(t0, fl.tick + rng.nextInt(5) - 2), fl.lever)
                    run(rng); if (cut) { partial = -1.0; break }
                    partial += outcome() + 15.0 * wrongs
                    if (total(partial / trials) >= bound) { cut = true; break }
                }
                partial / trials
            } else { n = 0; for (fl in f) add(fl.tick, fl.lever); run(null); outcome() + 15.0 * wrongs }
            bound = Double.POSITIVE_INFINITY
            if (cut) return Double.POSITIVE_INFINITY
            var c = total(x); if (c >= refuse) return Double.POSITIVE_INFINITY
            if (objective.trials) { n = 0; for (fl in f) add(fl.tick, fl.lever); run(null) }
            if (sim.solvedAt != WaterSim.NONE) c += 5.0 * f.count { it.tick > sim.solvedAt }
            return c
        }
    }

    companion object {
        const val HOLD = 10; const val LIVE_TRIALS = 6
        fun iterations(budgetMs: Long, objective: Objective) = (budgetMs * if (objective.trials) 6 else 60).toInt()
        val THREADS = maxOf(1, minOf(2, Runtime.getRuntime().availableProcessors() - 2))
        private fun <T> joinAll(fs: List<Future<T>>) = try { fs.map { it.get() } } catch (e: InterruptedException) { fs.forEach { it.cancel(true) }; throw e }
        private val pool = Executors.newFixedThreadPool(THREADS) { r -> Thread(r, "ec-waterboard-planner").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    }
}

class Xorwow(seed: Long) : Random() {
    private var x = seed.toInt(); private var y = (seed shr 32).toInt(); private var z = 0; private var w = 0
    private var v = x.inv(); private var addend = (x shl 10) xor (y ushr 4); private val saved = IntArray(6)
    init { repeat(64) { nextInt() } }
    override fun nextInt(): Int {
        var t = x; t = t xor (t ushr 2); x = y; y = z; z = w; val v0 = v; w = v0
        t = (t xor (t shl 1)) xor v0 xor (v0 shl 4); v = t; addend += 362437; return t + addend
    }
    override fun nextBits(bitCount: Int) = nextInt().ushr(32 - bitCount) and (-bitCount).shr(31)
    fun mark() { saved[0] = x; saved[1] = y; saved[2] = z; saved[3] = w; saved[4] = v; saved[5] = addend }
    fun reset() { x = saved[0]; y = saved[1]; z = saved[2]; w = saved[3]; v = saved[4]; addend = saved[5] }
}

class Tracker(val geo: Geometry, start: WaterSim, private val originMs: Double) {
    var head: WaterSim = start.copy(); private set
    var drift = 0.0; private set
    private val flipAt = HashMap<Int, Int>(); private val randomAt = HashMap<Int, IntArray>()
    private val snaps = ArrayDeque<WaterSim>(); private val carries = ArrayDeque<IntArray>()
    private var carry = LinkedHashSet<Int>(); private val sends = HashMap<Int, HashMap<Int, Int>>()
    private val used = HashSet<Long>()
    private class Obs(val raw: Double, val cell: Int, val view: Int, var tick: Int)
    private val lags = ArrayDeque<Double>(); private val recent = ArrayDeque<Obs>()
    private var streak = 0; private var gateOff = 0
    private class Pending(var tick: Int, val lever: Int, val checkAt: Int)
    private val pending = ArrayList<Pending>()
    private val seen = IntArray(geo.w * geo.h) { Int.MIN_VALUE }
    val arrivals = ArrayList<Pair<Int, Int>>()

    init { snaps.addLast(head.copy()); carries.addLast(IntArray(0)) }

    fun raw(ms: Double) = (ms - originMs) / 50.0
    fun now(ms: Double) = (raw(ms) + drift).roundToInt()
    fun advance(ms: Double) { advanceTo(now(ms) + AHEAD); refine() }
    private fun advanceTo(t: Int) { while (head.time < t) stepHead() }

    private fun stepHead() {
        val log = HashMap<Int, Int>(); val dirty = LinkedHashSet<Int>(carry)
        head.onWrite = { c, _ -> dirty += c }
        head.onSend = { for (c in dirty) log[c] = if (head.cells[c] >= 0) head.cells[c] and 15 else head.cells[c]; dirty.clear() }
        head.step(flipAt[head.time + 1] ?: 0, randomAt[head.time + 1])
        head.onWrite = null; head.onSend = null; carry = dirty; sends[head.time] = log
        snaps.addLast(head.copy()); carries.addLast(carry.toIntArray())
        while (snaps.size > 120) { val old = snaps.removeFirst(); carries.removeFirst(); sends.remove(old.time) }
    }

    private fun rewind(t: Int): Boolean {
        if (t < snaps.first().time || t > head.time) return false
        while (snaps.last().time > t) { val s = snaps.removeLast(); carries.removeLast(); sends.remove(s.time) }
        head = snaps.last().copy(); carry = LinkedHashSet(carries.last().toList())
        used.removeIf { (it shr 32).toInt() > t }
        return true
    }

    fun lever(ms: Double, lever: Int) {
        val c = now(ms); val top = head.time; val t = if (rewind(c - 1)) c else head.time + 1
        flipAt.merge(t, 1 shl lever) { a, b -> a xor b }; advanceTo(maxOf(top, t))
        pending += Pending(t, lever, t + 24); arrivals += t to lever
    }

    fun cell(ms: Double, cell: Int, view: Int) {
        seen[cell] = view; val r = raw(ms); val e = (r + drift).roundToInt()
        advanceTo(e + AHEAD)
        val t = nearest(cell, view, e, 6); val o = Obs(r, cell, view, t ?: Int.MIN_VALUE)
        recent.addLast(o); while (recent.size > 80) recent.removeFirst()
        val tt = t ?: if (streak < 2) randomTick(cell, view, e) else null
        if (tt != null) {
            o.tick = tt; used += key(tt, cell); streak = 0
            lags.addLast(tt - r); while (lags.size > 15) lags.removeFirst()
            drift = lags.sorted()[lags.size / 2]; return
        }
        if (++streak >= 6) relock()
        if (recent.size >= 40) {
            val last = recent.toList().takeLast(40); val ok = last.count { it.tick != Int.MIN_VALUE }
            if (ok < 20) { if (relock()) { for (x in last) x.tick = 0; return }; if (ok < 12) resync(ms) }
        }
    }

    private fun randomTick(cell: Int, view: Int, e: Int): Int? {
        val top = head.time; val first = snaps.first().time
        for (t in e - 4..e + 1) {
            if (t <= first || t > top) continue
            val before = snaps.firstOrNull { it.time == t - 1 } ?: continue
            for (d in intArrayOf(0, geo.w, -geo.w, 1, -1)) {
                val c = cell + d; if (c !in before.cells.indices) continue
                val v = before.cells[c]; if (v < 0 || v and WaterSim.DYN == 0 || randomAt[t]?.contains(c) == true) continue
                randomAt[t] = (randomAt[t] ?: IntArray(0)) + c; rewind(t - 1); advanceTo(top)
                nearest(cell, view, e, 2)?.let { return it }
                val left = randomAt[t]!!.filter { it != c }.toIntArray()
                if (left.isEmpty()) randomAt.remove(t) else randomAt[t] = left
                rewind(t - 1); advanceTo(top)
            }
        }
        return null
    }

    private fun key(t: Int, cell: Int) = (t.toLong() shl 32) or (cell.toLong() and 0xffffffffL)
    private fun nearest(cell: Int, view: Int, e: Int, span: Int): Int? {
        var best: Int? = null
        for (t in e - span..e + span) if (sends[t]?.get(cell) == view && key(t, cell) !in used && (best == null || abs(t - e) < abs(best - e))) best = t
        return best
    }

    private fun relock(): Boolean {
        val hist = HashMap<Int, Double>(); val lo = snaps.first().time
        for (o in recent.toList().takeLast(30)) for ((t, m) in sends) if (t >= lo && m[o.cell] == o.view) {
            val k = (t - o.raw).roundToInt()
            hist.merge(k, 1.0, Double::plus); hist.merge(k - 1, 0.5, Double::plus); hist.merge(k + 1, 0.5, Double::plus)
        }
        val best = hist.maxByOrNull { it.value } ?: return false
        if (best.value >= 8 && abs(best.key - drift) >= 2) { drift = best.key.toDouble(); lags.clear(); lags.addLast(drift); streak = 0; return true }
        return false
    }

    private fun resync(ms: Double) {
        val water = IntArray(seen.size) { -1 }
        for (c in seen.indices) if (seen[c] >= 0) water[c] = seen[c]
        for (c in head.cells.indices) if (seen[c] == Int.MIN_VALUE && head.cells[c] >= 0) water[c] = head.cells[c] and 15
        var wet = 0; for (o in geo.outletCell.indices) if (water[geo.outletCell[o]] >= 0) wet = wet or (1 shl o)
        head = WaterSim.observed(geo, head.slotIn, head.closed, water, head.sourceOn, wet, now(ms)).also {
            it.solvedAt = head.solvedAt; it.hold = head.hold; it.openSince = head.openSince
        }
        snaps.clear(); carries.clear(); snaps.addLast(head.copy()); carries.addLast(IntArray(0)); sends.clear(); used.clear(); carry.clear(); recent.clear(); pending.clear()
        flipAt.keys.removeIf { it > head.time }; randomAt.keys.removeIf { it > head.time }; streak = 0
    }

    fun gates(ms: Double, closed: Int, still: Boolean = false) {
        if (still) { val diff = head.closed xor closed; if (diff != 0) { for (x in snaps) x.closed = x.closed xor diff; head.closed = closed }; gateOff = 0; return }
        val s = snaps.lastOrNull { it.time <= now(ms) - 3 } ?: return
        if (s.closed == closed) { gateOff = 0; return }
        if (++gateOff < 12) return
        val diff = s.closed xor closed; for (x in snaps) x.closed = x.closed xor diff; head.closed = head.closed xor diff; gateOff = 0
    }

    private fun refine() {
        val it = pending.iterator()
        while (it.hasNext()) {
            val p = it.next(); val lastSeen = recent.lastOrNull()?.let { (it.raw + drift).roundToInt() } ?: continue
            if (lastSeen < p.checkAt) continue; it.remove()
            val base = snaps.firstOrNull { s -> s.time == p.tick - 9 } ?: continue
            val window = recent.filter { o -> (o.raw + drift).roundToInt() in p.tick - 8..p.checkAt + 2 }
            if (window.size < 4) continue
            var best = p.tick; var bestScore = -1
            for (c in p.tick - 8..p.tick + 8) {
                val bits = HashMap(flipAt); bits.merge(p.tick, 1 shl p.lever) { a, b -> a xor b }; bits.merge(c, 1 shl p.lever) { a, b -> a xor b }
                val s = base.copy(); val log = HashMap<Int, HashMap<Int, Int>>(); val dirty = LinkedHashSet<Int>()
                s.onWrite = { cell, _ -> dirty += cell }
                s.onSend = { val m = log.getOrPut(s.time) { HashMap() }; for (d in dirty) m[d] = if (s.cells[d] >= 0) s.cells[d] and 15 else s.cells[d]; dirty.clear() }
                while (s.time < p.checkAt + 4) s.step(bits[s.time + 1] ?: 0, randomAt[s.time + 1])
                var score = 0
                for (o in window) { val e = (o.raw + drift).roundToInt(); if ((e - 3..e + 3).any { t -> log[t]?.get(o.cell) == o.view }) score += if (geo.slotAt(o.cell) >= 0) 3 else 1 }
                if (score > bestScore || (score == bestScore && c == p.tick)) { bestScore = score; best = c }
            }
            if (best != p.tick) {
                flipAt.merge(p.tick, 1 shl p.lever) { a, b -> a xor b }; flipAt.merge(best, 1 shl p.lever) { a, b -> a xor b }
                flipAt.entries.removeIf { it.value == 0 }
                val top = head.time; if (rewind(minOf(best, p.tick) - 1)) advanceTo(top)
            }
        }
    }

    companion object { const val AHEAD = 6 }
}
