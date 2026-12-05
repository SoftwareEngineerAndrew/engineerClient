package com.engineerclient.waterboard

import kotlin.math.abs
import kotlin.math.roundToInt

// Server's water board kept in step from block packets: WaterSim on server tick w/ each lever flip at its tick; planner plans from this.
// client can't count server ticks (Hypixel pings not 1/tick; lagging server freezes for s while wall clock runs), but every board write
// reaches client at 5t steps sim predicts exactly -> match each packet to its sim send tick, track lag vs wall clock (drift); after freeze
// (old sends arriving late) relock from following packets. lever packet arrives w/ its tick's packets: rewind, replay tick w/ flip; few t later
// move flip to tick later packets agree on. still diverging (missed packets, room resent) -> rebuild from client view.
// ms args = client clock at packet arrival (any origin, consistent).
class Tracker(val geo: Geometry, start: WaterSim, private val originMs: Double) {
    // board at latest sim tick; AHEAD of server so early packets can match
    var head: WaterSim = start.copy(); private set
    // sim tick = wall tick + drift (median of lags)
    var drift = 0.0; private set
    // tick -> lever bits
    private val flipAt = HashMap<Int, Int>()
    // tick -> cells: Hypixel flowing water gets unpredictable random ticks (seen in packets)
    private val randomAt = HashMap<Int, IntArray>()
    var randomTicks = 0; private set
    // per tick board at its end (rewind targets), oldest first, consecutive, KEEP long
    private val snaps = ArrayDeque<WaterSim>()
    // per snap: cells written after its send (block events, landings) go out with next tick's
    private val carries = ArrayDeque<IntArray>()
    private var carry = LinkedHashSet<Int>()
    // tick -> (cell -> view) server sends then
    private val sends = HashMap<Int, HashMap<Int, Int>>()
    private val used = HashSet<Long>()
    private class Obs(val raw: Double, val cell: Int, val view: Int, var tick: Int)
    private val lags = ArrayDeque<Double>()
    private val recent = ArrayDeque<Obs>()
    private var streak = 0
    // flip awaiting check vs later packets once sim passes checkAt
    private class Pending(var tick: Int, val lever: Int, val checkAt: Int)
    private val pending = ArrayList<Pending>()
    private val seen = IntArray(geo.w * geo.h) { Int.MIN_VALUE }
    var resyncs = 0; private set
    var trace: ((String) -> Unit)? = null
    var relocks = 0; private set
    var matched = 0; private set
    var observed = 0; private set
    // lever packets in arrival order (first-placed tick, lever): player's actions for solver. flips: every placed flip
    val arrivals = ArrayList<Pair<Int, Int>>()
    val flips: List<Pair<Int, Int>> get() = flipAt.entries.sortedBy { it.key }.flatMap { (t, b) -> (0..6).filter { b and (1 shl it) != 0 }.map { t to it } }

    init { snaps.addLast(head.copy()); carries.addLast(IntArray(0)) }

    fun raw(ms: Double): Double = (ms - originMs) / 50.0
    fun now(ms: Double): Int = (raw(ms) + drift).roundToInt()

    fun advance(ms: Double) {
        advanceTo(now(ms) + AHEAD)
        refine()
    }

    private fun advanceTo(t: Int) {
        while (head.time < t) stepHead()
    }

    private fun stepHead() {
        val log = HashMap<Int, Int>()
        val dirty = LinkedHashSet<Int>(carry)
        head.onWrite = { c, _ -> dirty += c }
        head.onSend = { for (c in dirty) log[c] = view(head.cells[c]); dirty.clear() }
        head.step(flipAt[head.time + 1] ?: 0, randomAt[head.time + 1])
        head.onWrite = null; head.onSend = null
        carry = dirty
        sends[head.time] = log
        snaps.addLast(head.copy()); carries.addLast(carry.toIntArray())
        while (snaps.size > KEEP) { val old = snaps.removeFirst(); carries.removeFirst(); sends.remove(old.time) }
    }

    private fun rewind(t: Int): Boolean {
        val first = snaps.first().time
        if (t < first || t > head.time) return false
        while (snaps.last().time > t) { val s = snaps.removeLast(); carries.removeLast(); sends.remove(s.time) }
        head = snaps.last().copy()
        carry = LinkedHashSet(carries.last().toList())
        used.removeIf { (it shr 32).toInt() > t }
        return true
    }

    fun lever(ms: Double, lever: Int) {
        val c = now(ms)
        val top = head.time
        val t = if (rewind(c - 1)) c else head.time + 1
        flipAt.merge(t, 1 shl lever) { a, b -> a xor b }
        advanceTo(maxOf(top, t))
        pending += Pending(t, lever, t + 16 + SPAN)
        arrivals += t to lever
    }

    fun cell(ms: Double, cell: Int, view: Int) {
        seen[cell] = view
        val r = raw(ms)
        val e = (r + drift).roundToInt()
        advanceTo(e + AHEAD)
        observed++
        val t = nearest(cell, view, e, 6)
        val o = Obs(r, cell, view, t ?: Int.MIN_VALUE)
        recent.addLast(o); while (recent.size > 80) recent.removeFirst()
        trace?.invoke("cell ${geo.x(cell)},${geo.y(cell)} v$view raw ${"%.1f".format(r)} e $e -> $t (head ${head.time}, drift ${"%.1f".format(drift)}) sendsAtE ${sends[e]?.entries?.joinToString { "${geo.x(it.key)},${geo.y(it.key)}=${it.value}" }}")
        // a run of misses is drift or a lag burst, not random ticks: left to relock/resync, not searched packet by packet
        val tt = t ?: if (streak < 2) randomTick(cell, view, e) else null
        if (tt != null) {
            o.tick = tt
            used += key(tt, cell); matched++; streak = 0
            lags.addLast(tt - r); while (lags.size > 15) lags.removeFirst()
            drift = lags.sorted()[lags.size / 2]
            return
        }
        if (++streak >= 6) relock()
        checkDivergence(ms)
    }

    // unexplained packet tried as random tick on cell/neighbour, flowing then, <=RANDOM_SPAN t before; first that reproduces it exactly kept (rewind+replay).
    // signature: cell updated off its 5t step, sooner than scheduled (own scheduled tick then finds it settled/merged). -> matched tick or null
    private fun randomTick(cell: Int, view: Int, e: Int): Int? {
        val top = head.time
        val first = snaps.first().time
        for (t in e - RANDOM_SPAN..e + 1) {
            if (t <= first || t > top) continue
            val before = snaps.firstOrNull { it.time == t - 1 } ?: continue
            for (d in intArrayOf(0, geo.w, -geo.w, 1, -1)) {
                val c = cell + d
                if (c !in before.cells.indices) continue
                val v = before.cells[c]
                if (v < 0 || v and WaterSim.DYN == 0) continue
                if (randomAt[t]?.contains(c) == true) continue
                randomAt[t] = (randomAt[t] ?: IntArray(0)) + c
                rewind(t - 1); advanceTo(top)
                val m = nearest(cell, view, e, 2)
                if (m != null) { randomTicks++; trace?.invoke("random tick ${geo.x(c)},${geo.y(c)} at $t"); return m }
                val left = randomAt[t]!!.filter { it != c }.toIntArray()
                if (left.isEmpty()) randomAt.remove(t) else randomAt[t] = left
                rewind(t - 1); advanceTo(top)
            }
        }
        return null
    }

    // client view: water level (flowing/still look same), AIR or SOLID
    private fun view(v: Int) = if (v >= 0) v and 15 else v

    private fun key(t: Int, cell: Int) = (t.toLong() shl 32) or (cell.toLong() and 0xffffffffL)

    private fun nearest(cell: Int, view: Int, e: Int, span: Int): Int? {
        var best: Int? = null
        for (t in e - span..e + span) {
            if (sends[t]?.get(cell) != view || key(t, cell) in used) continue
            if (best == null || abs(t - e) < abs(best - e)) best = t
        }
        return best
    }

    private fun relock() {
        val hist = HashMap<Int, Double>()
        val lo = snaps.first().time
        for (o in recent.toList().takeLast(30)) for ((t, m) in sends) {
            if (t < lo || m[o.cell] != o.view) continue
            val k = (t - o.raw).roundToInt()
            hist.merge(k, 1.0, Double::plus); hist.merge(k - 1, 0.5, Double::plus); hist.merge(k + 1, 0.5, Double::plus)
        }
        val best = hist.maxByOrNull { it.value } ?: return
        if (best.value >= 8 && abs(best.key - drift) >= 2) { drift = best.key.toDouble(); lags.clear(); lags.addLast(drift); streak = 0; relocks++ }
    }

    private fun checkDivergence(ms: Double) {
        if (recent.size < 40) return
        val last = recent.toList().takeLast(40)
        val ok = last.count { it.tick != Int.MIN_VALUE }
        if (ok >= 20) return
        val before = relocks
        relock()
        if (relocks != before) { for (o in last) o.tick = 0; return }      // found the lag again: give it 40 packets
        if (ok >= 12) return
        resync(ms)
    }

    fun resync(ms: Double) {
        trace?.invoke("RESYNC at ${now(ms)}")
        val water = IntArray(seen.size) { -1 }
        for (c in seen.indices) if (seen[c] >= 0) water[c] = seen[c]
        // cells never sent since we started keep what the board had
        for (c in head.cells.indices) if (seen[c] == Int.MIN_VALUE && head.cells[c] >= 0) water[c] = head.cells[c] and 15
        var wet = 0
        for (o in geo.outletCell.indices) if (water[geo.outletCell[o]] >= 0) wet = wet or (1 shl o)
        val src = head.sourceOn
        val rebuilt = WaterSim.observed(geo, head.slotIn, head.closed, water, src, wet, now(ms))
        rebuilt.solvedAt = head.solvedAt; rebuilt.hold = head.hold; rebuilt.openSince = head.openSince
        head = rebuilt
        snaps.clear(); carries.clear(); snaps.addLast(head.copy()); carries.addLast(IntArray(0)); sends.clear(); used.clear(); carry.clear(); recent.clear(); pending.clear()
        flipAt.keys.removeIf { it > head.time }
        randomAt.keys.removeIf { it > head.time }
        streak = 0; resyncs++
    }

    // gate wool. sim toggles gates itself (water at outlet) and runs ahead, so wool overrules only when sim's server tick of a moment ago
    // disagreed a while. still: board untouched -> take wool as is
    fun gates(ms: Double, closed: Int, still: Boolean = false) {
        if (still) {
            val diff = head.closed xor closed
            if (diff != 0) { for (x in snaps) x.closed = x.closed xor diff; head.closed = closed }
            gateOff = 0
            return
        }
        val t = now(ms) - 3
        val s = snaps.lastOrNull { it.time <= t } ?: return
        if (s.closed == closed) { gateOff = 0; return }
        if (++gateOff < 12) return
        val diff = s.closed xor closed
        for (x in snaps) x.closed = x.closed xor diff
        head.closed = head.closed xor diff
        gateOff = 0; gateFixes++
    }
    private var gateOff = 0
    var gateFixes = 0; private set

    // move each flip to tick (within SPAN) later packets agree with best
    private fun refine() {
        val it = pending.iterator()
        while (it.hasNext()) {
            val p = it.next()
            val lastSeen = recent.lastOrNull()?.let { (it.raw + drift).roundToInt() } ?: continue
            if (lastSeen < p.checkAt) continue
            it.remove()
            val from = p.tick - SPAN - 1
            val base = snaps.firstOrNull { s -> s.time == from } ?: continue
            val window = recent.filter { o -> (o.raw + drift).roundToInt() in p.tick - SPAN..p.checkAt + 2 }
            if (window.size < 4) continue
            var best = p.tick; var bestScore = -1
            for (c in p.tick - SPAN..p.tick + SPAN) {
                val bits = HashMap(flipAt)
                bits.merge(p.tick, 1 shl p.lever) { a, b -> a xor b }
                bits.merge(c, 1 shl p.lever) { a, b -> a xor b }
                val s = base.copy()
                val log = HashMap<Int, HashMap<Int, Int>>()
                val dirty = LinkedHashSet<Int>()
                s.onWrite = { cell, _ -> dirty += cell }
                s.onSend = { val m = log.getOrPut(s.time) { HashMap() }; for (d in dirty) m[d] = view(s.cells[d]); dirty.clear() }
                while (s.time < p.checkAt + 4) s.step(bits[s.time + 1] ?: 0, randomAt[s.time + 1])
                var score = 0
                for (o in window) {
                    val e = (o.raw + drift).roundToInt()
                    // the lever's own blocks (pulled at once, landing 3 ticks on) say most about when it was flipped
                    if ((e - 3..e + 3).any { t -> log[t]?.get(o.cell) == o.view }) score += if (geo.slotAt(o.cell) >= 0) 3 else 1
                }
                if (score > bestScore || (score == bestScore && c == p.tick)) { bestScore = score; best = c }
            }
            if (best != p.tick) {
                flipAt.merge(p.tick, 1 shl p.lever) { a, b -> a xor b }
                flipAt.merge(best, 1 shl p.lever) { a, b -> a xor b }
                flipAt.entries.removeIf { e -> e.value == 0 }
                val top = head.time
                if (rewind(minOf(best, p.tick) - 1)) advanceTo(top)
            }
        }
    }

    companion object {
        const val AHEAD = 6
        const val KEEP = 120
        const val SPAN = 8
        const val RANDOM_SPAN = 4
    }
}
