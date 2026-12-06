package com.engineerclient.waterboard

import kotlin.math.ln

// Water Board water exactly as Hypixel moves it: MC 1.8 BlockDynamicLiquid/BlockStaticLiquid + scheduled ticks, on board plane (room z=26; glass front/wall back never leak).
// step() = 1 server tick, server order: 1) water-lever flip (Hypixel handles it after prev tick's block packets went out, packet arrives w/ this tick's -> source first flows 4t later, not 5);
// 2) due scheduled water ticks oldest first (all 5t apart -> queue per tick = server order); 3) outlets: water newly in pit toggles that colour's gate (opens closed, closes open);
// 4) block packets out; 5) block events: this tick's levers move pistons (pull = cell clears at once; push = cell becomes moving piston, destroys water, lands LAND t later).
// Non-vanilla: dried-up block leaves nothing below. Not deterministic: flowing water gets random ticks ([randomTick]) -> exact from flips only until first one, then <=few t early, never late; [Tracker] places them from packets.
// 1.8 E/W/N/S visit order matters and depends on room rotation -> [Geometry.of] takes it.
class WaterSim private constructor(
    val geo: Geometry,
    // AIR, SOLID, or a water level 0..15 (8+ falling) plus DYN when it has a tick to come.
    val cells: IntArray,
    // Due tick or NONE; one per cell like server's (pos, block) entries.
    private val due: IntArray,
    private val queue: Array<IntArray>,
    private val queueLen: IntArray,
    // Slot block in board (blocks water).
    val slotIn: BooleanArray,
    private val landAt: IntArray,
) {
    var time: Int = 0; private set
    var sourceOn: Boolean = false; private set
    // Bit per Geometry.OUTLET_X colour; 0 = all open.
    var closed: Int = 0
    // Ticks all gates must stay open to count solved (1 = instant); chest needs a while since water reaching another outlet a tick later recloses one.
    var hold: Int = 1
    var openSince: Int = NONE; internal set
    var solvedAt: Int = NONE
    var wet: Int = 0; private set
    // Arrivals at open-gate outlets (each recloses it).
    var wrongHits: Int = 0; private set
    // (tick shl 3) or outlet; off unless asked for.
    var arrivals: IntArrayList? = null
    // Validation only: the server sends each written block to the client.
    var onWrite: ((Int, Int) -> Unit)? = null
    // Validation only; where block packets go out (after water+outlets, before block events).
    var onSend: (() -> Unit)? = null
    // 0 during water updates, 1 after the block packets went out.
    var phase: Int = 0; private set

    private var adj = 0
    private var queued = 0
    private var landing = 0
    private var touched = true

    // Monte Carlo: each flowing cell random-ticked w/ p=randomRate per tick; null = deterministic. Not copied by copy/setFrom: each trial sets its own.
    var rng: Lcg? = null
    var randomRate = 0.0

    fun copy(): WaterSim {
        val s = WaterSim(geo, cells.copyOf(), due.copyOf(), Array(8) { queue[it].copyOf(maxOf(16, queueLen[it])) }, queueLen.copyOf(), slotIn.copyOf(), landAt.copyOf())
        s.time = time; s.sourceOn = sourceOn; s.closed = closed; s.solvedAt = solvedAt; s.wet = wet; s.wrongHits = wrongHits
        s.hold = hold; s.openSince = openSince; s.queued = queued; s.landing = landing; s.touched = touched
        s.arrivals = arrivals?.copy()
        return s
    }

    // Same board, same pending water ticks (backup plan validity check).
    fun sameAs(o: WaterSim): Boolean = time == o.time && sourceOn == o.sourceOn && closed == o.closed &&
        cells.contentEquals(o.cells) && due.contentEquals(o.due) && slotIn.contentEquals(o.slotIn) && landAt.contentEquals(o.landAt)

    fun setFrom(o: WaterSim) {
        require(o.geo === geo)
        System.arraycopy(o.cells, 0, cells, 0, cells.size)
        System.arraycopy(o.due, 0, due, 0, due.size)
        for (b in 0 until 8) {
            val n = o.queueLen[b]
            if (queue[b].size < n) queue[b] = IntArray(o.queue[b].size)
            System.arraycopy(o.queue[b], 0, queue[b], 0, n); queueLen[b] = n
        }
        System.arraycopy(o.slotIn, 0, slotIn, 0, slotIn.size)
        System.arraycopy(o.landAt, 0, landAt, 0, landAt.size)
        time = o.time; sourceOn = o.sourceOn; closed = o.closed; solvedAt = o.solvedAt; wet = o.wet; wrongHits = o.wrongHits
        hold = o.hold; openSince = o.openSince; queued = o.queued; landing = o.landing; touched = o.touched
        arrivals = o.arrivals?.copy()
    }

    // flips: bit per lever (Geometry.LEVERS order, water lever incl.) whose packet comes w/ this tick's; water lever acts at tick start, others' pistons at end.
    fun step(flips: Int = 0, random: IntArray? = null) {
        time++
        if (flips and WATER_BIT != 0) { time--; phase = 1; setSource(!sourceOn); time++ }
        phase = 0
        if (queueLen[time and 7] != 0) runDue()
        if (random != null) for (c in random) randomTick(c)
        val r = rng
        if (r != null && randomRate > 0.0) {
            val gaps = Gaps.of(randomRate, cells.size)
            var c = gaps.next(r)
            while (c < cells.size) { randomTick(c); c += 1 + gaps.next(r) }
        }
        if (touched) { touched = false; outlets() }
        onSend?.invoke()
        phase = 1
        if (flips and BLOCK_LEVERS != 0) for (k in geo.slotCell.indices) if (flips and (1 shl geo.slotLever[k]) != 0) toggle(k)
        if (landing != 0) for (k in landAt.indices) if (landAt[k] == time) { landAt[k] = NONE; landing--; set(geo.slotCell[k], SOLID, true) }
        if (closed != 0) openSince = NONE
        else {
            if (openSince == NONE) openSince = time
            if (solvedAt == NONE && time - openSince + 1 >= hold) solvedAt = openSince
        }
    }

    fun moving(): Boolean = sourceOn || queued != 0 || landing != 0

    private fun setSource(on: Boolean) {
        sourceOn = on
        set(geo.source, if (on) DYN else SOLID, true)
    }

    private fun toggle(k: Int) {
        val c = geo.slotCell[k]
        if (landAt[k] != NONE) { landAt[k] = NONE; landing--; set(c, SOLID, true) }     // flipped again mid-push: it lands first
        if (slotIn[k]) {
            set(c, AIR, true)                                                   // pulled back: open at once
        } else {
            if (cells[c] >= 0) set(c, AIR, true)                               // pushed into water: the water is destroyed
            // Placed with flag 4 (BlockPistonBase.doMove), so not sent: the client sees it only if the destroyed water had marked
            // the cell; otherwise the cell stays air until the block lands.
            cells[c] = SOLID
            touched = true
            landAt[k] = time + LAND
            landing++
        }
        slotIn[k] = !slotIn[k]
    }

    private fun outlets() {
        var now = 0
        for (o in geo.outletCell.indices) if (cells[geo.outletCell[o]] >= 0) now = now or (1 shl o)
        val arrived = now and wet.inv()
        wet = now
        if (arrived == 0) return
        for (o in geo.outletCell.indices) {
            if (arrived and (1 shl o) == 0) continue
            if (closed and (1 shl o) == 0) wrongHits++
            closed = closed xor (1 shl o)
            arrivals?.add((time shl 3) or o)
        }
    }

    private fun write(c: Int, v: Int) {
        cells[c] = v
        touched = true
        onWrite?.invoke(c, phase)
    }

    private fun set(c: Int, v: Int, notify: Boolean) {
        val before = cells[c]
        write(c, v)
        // Only a new flowing block schedules itself (onBlockAdded).
        if (v >= 0 && v and DYN != 0 && !(before >= 0 && before and DYN != 0)) schedule(c)
        if (notify) notify(c)
    }

    private fun schedule(c: Int) {
        if (due[c] != NONE) return
        val t = time + RATE
        due[c] = t
        val b = t and 7
        if (queueLen[b] == queue[b].size) queue[b] = queue[b].copyOf(2 * queueLen[b])
        queue[b][queueLen[b]++] = c
        queued++
    }

    // BlockStaticLiquid.updateLiquid.
    private fun notify(c: Int) {
        for (d in geo.notifyOrder) {
            val q = c + d
            val v = cells[q]
            if (v >= 0 && v and DYN == 0) { write(q, v or DYN); schedule(q) }
        }
    }

    private fun runDue() {
        val b = time and 7
        val n = queueLen[b]
        queued -= n
        val list = queue[b]
        // All due entries leave the queue before any runs (WorldServer.tickUpdates).
        var m = 0
        for (i in 0 until n) { val c = list[i]; if (due[c] == time) { due[c] = NONE; list[m++] = c } }
        queueLen[b] = 0
        for (i in 0 until m) {
            val c = list[i]
            val v = cells[c]
            if (v >= 0 && v and DYN != 0) update(c)
        }
    }

    private fun level(c: Int): Int { val v = cells[c]; return if (v >= 0) v and 15 else -1 }
    private fun blocked(c: Int): Boolean = cells[c] == SOLID

    private fun checkAdjacent(q: Int, cur: Int): Int {
        var i = level(q)
        if (i < 0) return cur
        if (i == 0) adj++
        if (i >= 8) i = 0
        return if (cur >= 0 && i >= cur) cur else i
    }

    private fun update(c: Int) {
        var i = cells[c] and 15
        if (i > 0) {
            var l = -100
            adj = 0
            for (d in geo.horizontal) l = checkAdjacent(c + d, l)
            var i1 = l + 1
            if (i1 >= 8 || l < 0) i1 = -1
            val up = level(c + geo.w)
            if (up >= 0) i1 = if (up >= 8) up else up + 8
            if (adj >= 2) {
                val below = c - geo.w
                if (cells[below] == SOLID || level(below) == 0) i1 = 0
            }
            if (i1 == i) {
                write(c, i)                                   // settles: still water
            } else {
                i = i1
                if (i1 < 0) {
                    set(c, AIR, true)
                } else {
                    set(c, i1 or DYN, false)
                    schedule(c)
                    notify(c)
                }
            }
        } else {
            write(c, i)
        }
        // Vanilla 1.8 drops a level-7 block below a dried-up one; Hypixel's server leaves nothing below.
        if (i < 0) return
        val below = c - geo.w
        if (cells[below] == AIR) {
            tryFlow(below, if (i >= 8) i else i + 8)
        } else if (i >= 0 && (i == 0 || blocked(below))) {
            val dirs = flowDirections(c)
            val k1 = if (i >= 8) 1 else i + 1
            if (k1 >= 8) return
            for (d in geo.setOrder) if (dirs and dirBit(d) != 0) tryFlow(c + d, k1)
        }
    }

    // WorldServer.updateBlocks after scheduled ticks. 1.8 flowing water ticks randomly (BlockLiquid tickRandomly; only still water disables) = full updateTick -> only ever sooner.
    // Hypixel's unpredictable; measured ~1 per 350 flowing-water ticks (3 in 1116) vs vanilla randomTickSpeed 3 = 1/1365.
    fun randomTick(c: Int) {
        val v = cells[c]
        if (v >= 0 && v and DYN != 0) update(c)
    }

    private fun tryFlow(q: Int, lvl: Int) {
        if (cells[q] == AIR) set(q, lvl or DYN, true)
    }

    private fun dirBit(d: Int): Int = if (d > 0) 1 else 2

    private fun flowDirections(c: Int): Int {
        var best = 1000
        var set = 0
        for (d in geo.horizontal) {
            val q = c + d
            if (blocked(q)) continue
            val v = cells[q]
            if (v >= 0 && v and 15 == 0) continue
            val j = if (blocked(q - geo.w)) flowCost(q, 1, -d) else 0
            if (j < best) set = 0
            if (j <= best) { set = set or dirBit(d); best = j }
        }
        return set
    }

    private fun flowCost(c: Int, dist: Int, cameFrom: Int): Int {
        var best = 1000
        for (d in geo.horizontal) {
            if (d == cameFrom) continue
            val q = c + d
            if (blocked(q)) continue
            val v = cells[q]
            if (v >= 0 && v and 15 == 0) continue
            if (!blocked(q - geo.w)) return dist
            if (dist < 4) {
                val j = flowCost(q, dist + 1, -d)
                if (j < best) best = j
            }
        }
        return best
    }

    companion object {
        const val AIR = -1
        const val SOLID = -2
        const val DYN = 16
        const val NONE = Int.MIN_VALUE
        const val RATE = 5
        // Pushed block lands this many t after piston block event.
        const val LAND = 2
        const val WATER_LEVER = 6
        const val WATER_BIT = 1 shl WATER_LEVER
        const val BLOCK_LEVERS = (1 shl 6) - 1

        fun fresh(geo: Geometry, slotIn: BooleanArray, closed: Int, time: Int = 0): WaterSim {
            val cells = IntArray(geo.w * geo.h) { SOLID }
            for (c in geo.open) cells[c] = AIR
            for (k in geo.slotCell.indices) cells[geo.slotCell[k]] = if (slotIn[k]) SOLID else AIR
            cells[geo.source] = SOLID
            val n = cells.size
            val s = WaterSim(geo, cells, IntArray(n) { NONE }, Array(8) { IntArray(16) }, IntArray(8), slotIn.copyOf(), IntArray(geo.slotCell.size) { NONE })
            s.closed = closed; s.time = time
            return s
        }

        // The server's flowing/still split can't be seen, so all water is taken as still; still water wakes as soon as
        // anything near it changes.
        fun observed(geo: Geometry, slotIn: BooleanArray, closed: Int, water: IntArray, sourceOn: Boolean, wet: Int, time: Int): WaterSim {
            val s = fresh(geo, slotIn, closed, time)
            for (c in water.indices) if (water[c] >= 0 && s.cells[c] == AIR) s.cells[c] = water[c]
            if (sourceOn) { s.cells[geo.source] = 0; s.sourceOn = true }
            s.wet = wet
            // A still block wrong for its neighbours recomputes in 5 ticks.
            for (c in s.cells.indices) if (s.cells[c] >= 0) { s.cells[c] = s.cells[c] or DYN; s.schedule(c) }
            return s
        }
    }
}

// = java.util.Random sequence, no locking.
class Lcg(seed: Long = 0L) {
    private var s = 0L
    init { seed(seed) }

    fun seed(v: Long) { s = (v xor MULT) and MASK }

    private fun next(bits: Int): Int {
        s = (s * MULT + 0xBL) and MASK
        return (s ushr (48 - bits)).toInt()
    }

    fun nextInt(bound: Int): Int {
        var r = next(31)
        val m = bound - 1
        if (bound and m == 0) return ((bound.toLong() * r) shr 31).toInt()
        var u = r
        while (true) { r = u % bound; if (u - r + m >= 0) return r; u = next(31) }
    }

    fun next53(): Long = (next(26).toLong() shl 27) + next(27)

    private companion object {
        const val MULT = 0x5DEECE66DL
        const val MASK = (1L shl 48) - 1
    }
}

// floor(ln(1 - u) / ln(1 - rate)) steps up only as u's 53 bits do, so each gap's start is found once and looked up.
class Gaps private constructor(private val rate: Double, private val cap: Int) {
    private val from = LongArray(cap + 1)
    private val coarse = IntArray(1 shl BITS)

    init {
        val lq = ln(1.0 - rate)
        fun gap(m: Long): Int = (ln(1.0 - m * UNIT) / lq).toInt()
        for (k in 1..cap) {
            var lo = from[k - 1]; var hi = (1L shl 53) - 1
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (gap(mid) >= k) hi = mid else lo = mid + 1 }
            from[k] = if (gap(lo) >= k) lo else Long.MAX_VALUE
        }
        var k = 0
        for (i in coarse.indices) {
            val m = i.toLong() shl (53 - BITS)
            while (k < cap && from[k + 1] <= m) k++
            coarse[i] = k
        }
    }

    fun next(r: Lcg): Int {
        val m = r.next53()
        var k = coarse[(m ushr (53 - BITS)).toInt()]
        while (k < cap && from[k + 1] <= m) k++
        return k
    }

    companion object {
        private const val BITS = 12
        private const val UNIT = 1.0 / (1L shl 53)
        @Volatile private var last: Gaps? = null
        fun of(rate: Double, cap: Int): Gaps {
            val g = last
            if (g != null && g.rate == rate && g.cap == cap) return g
            return Gaps(rate, cap).also { last = it }
        }
    }
}

class IntArrayList(cap: Int = 16) {
    var a = IntArray(cap); private set
    var size = 0; private set
    fun add(v: Int) { if (size == a.size) a = a.copyOf(a.size * 2); a[size++] = v }
    operator fun get(i: Int) = a[i]
    fun copy(): IntArrayList { val o = IntArrayList(maxOf(1, size)); for (i in 0 until size) o.add(a[i]); return o }
    fun clear() { size = 0 }
}
