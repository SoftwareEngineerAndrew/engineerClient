package com.engineerclient.waterboard

import kotlin.math.ln

class Geometry private constructor(
    val rotation: String,
    val open: IntArray,
    val slotCell: IntArray,
    val slotLever: IntArray,
) {
    val w = X1 - X0 + 1
    val h = Y1 - Y0 + 1
    val source = cell(15, 82)
    val outletCell = IntArray(OUTLET_X.size) { cell(OUTLET_X[it], 58) }
    val horizontal: IntArray
    val setOrder: IntArray
    val notifyOrder: IntArray

    init {
        val plus = when (rotation) { "NORTH" -> 'W'; "WEST" -> 'S'; "SOUTH" -> 'E'; "EAST" -> 'N'; else -> error("rotation $rotation") }
        val minus = when (plus) { 'N' -> 'S'; 'S' -> 'N'; 'E' -> 'W'; else -> 'E' }
        fun rel(f: Char) = if (f == plus) 1 else if (f == minus) -1 else null
        horizontal = "NESW".mapNotNull(::rel).toIntArray()
        setOrder = "NSWE".mapNotNull(::rel).toIntArray()
        notifyOrder = "WEDUNS".mapNotNull { when (it) { 'D' -> -w; 'U' -> w; else -> rel(it) } }.toIntArray()
    }

    fun cell(x: Int, y: Int) = (y - Y0) * w + (x - X0)
    fun x(c: Int) = c % w + X0
    fun y(c: Int) = c / w + Y0
    fun slotAt(c: Int) = slotCell.indexOf(c)

    companion object {
        const val X0 = 4; const val X1 = 26; const val Y0 = 56; const val Y1 = 83
        const val BX0 = 5; const val BX1 = 25; const val BY0 = 57; const val BY1 = 80; const val PLANE_Z = 26
        val OUTLET_X = intArrayOf(24, 20, 15, 10, 6)
        val GATE_Z = intArrayOf(19, 18, 17, 16, 15)
        val LEVER_POS = arrayOf(intArrayOf(20, 61, 20), intArrayOf(20, 61, 15), intArrayOf(20, 61, 10), intArrayOf(10, 61, 20), intArrayOf(10, 61, 15), intArrayOf(10, 61, 10), intArrayOf(15, 60, 5))
        const val SLOT_CHARS = "QGCDET"

        fun parse(rows: List<String>, rotation: String): Pair<Geometry, BooleanArray> {
            val w = X1 - X0 + 1
            fun c(x: Int, y: Int) = (y - Y0) * w + (x - X0)
            val open = ArrayList<Int>(); val slots = ArrayList<Int>(); val levers = ArrayList<Int>(); val inn = ArrayList<Boolean>()
            for ((i, row) in rows.withIndex()) {
                val y = BY1 - i
                for ((j, ch) in row.withIndex()) {
                    val x = BX0 + j
                    if (ch == '.') { if (y <= 78 || x == 15) open += c(x, y) }
                    else if (ch.uppercaseChar() in SLOT_CHARS) { slots += c(x, y); levers += SLOT_CHARS.indexOf(ch.uppercaseChar()); inn += ch.isUpperCase() }
                }
            }
            for (y in 79..81) if (c(15, y) !in open) open += c(15, y)
            return Geometry(rotation, open.toIntArray(), slots.toIntArray(), levers.toIntArray()) to inn.toBooleanArray()
        }
    }
}

class WaterSim private constructor(
    val geo: Geometry,
    val cells: IntArray,
    private val due: IntArray,
    private val queue: Array<IntArray>,
    private val queueLen: IntArray,
    val slotIn: BooleanArray,
    private val landAt: IntArray,
) {
    var time = 0; private set
    var sourceOn = false; private set
    var closed = 0
    var hold = 1
    var openSince = NONE; internal set
    var solvedAt = NONE
    var wet = 0; private set
    var wrongHits = 0; private set
    var onWrite: ((Int, Int) -> Unit)? = null
    var onSend: (() -> Unit)? = null
    var phase = 0; private set
    private var adj = 0; private var queued = 0; private var landing = 0; private var touched = true
    var rng: Lcg? = null
    var randomRate = 0.0

    fun copy() = WaterSim(geo, cells.copyOf(), due.copyOf(), Array(8) { queue[it].copyOf(maxOf(16, queueLen[it])) }, queueLen.copyOf(), slotIn.copyOf(), landAt.copyOf()).also {
        it.time = time; it.sourceOn = sourceOn; it.closed = closed; it.solvedAt = solvedAt; it.wet = wet; it.wrongHits = wrongHits
        it.hold = hold; it.openSince = openSince; it.queued = queued; it.landing = landing; it.touched = touched
    }

    // Same board, same pending water ticks (backup plan validity check).
    fun sameAs(o: WaterSim): Boolean = time == o.time && sourceOn == o.sourceOn && closed == o.closed &&
        cells.contentEquals(o.cells) && due.contentEquals(o.due) && slotIn.contentEquals(o.slotIn) && landAt.contentEquals(o.landAt)

    fun setFrom(o: WaterSim) {
        System.arraycopy(o.cells, 0, cells, 0, cells.size)
        System.arraycopy(o.due, 0, due, 0, due.size)
        for (b in 0..7) {
            val n = o.queueLen[b]
            if (queue[b].size < n) queue[b] = IntArray(o.queue[b].size)
            System.arraycopy(o.queue[b], 0, queue[b], 0, n); queueLen[b] = n
        }
        System.arraycopy(o.slotIn, 0, slotIn, 0, slotIn.size)
        System.arraycopy(o.landAt, 0, landAt, 0, landAt.size)
        time = o.time; sourceOn = o.sourceOn; closed = o.closed; solvedAt = o.solvedAt; wet = o.wet; wrongHits = o.wrongHits
        hold = o.hold; openSince = o.openSince; queued = o.queued; landing = o.landing; touched = o.touched
    }

    fun step(flips: Int = 0, random: IntArray? = null) {
        time++
        if (flips and WATER_BIT != 0) { time--; phase = 1; sourceOn = !sourceOn; set(geo.source, if (sourceOn) DYN else SOLID, true); time++ }
        phase = 0
        if (queueLen[time and 7] != 0) runDue()
        if (random != null) for (c in random) randomTick(c)
        val r = rng
        if (r != null && randomRate > 0.0) {
            val gaps = Gaps.of(randomRate, cells.size); var c = gaps.next(r)
            while (c < cells.size) { randomTick(c); c += 1 + gaps.next(r) }
        }
        if (touched) { touched = false; outlets() }
        onSend?.invoke()
        phase = 1
        if (flips and BLOCK_LEVERS != 0) for (k in geo.slotCell.indices) if (flips and (1 shl geo.slotLever[k]) != 0) toggle(k)
        if (landing != 0) for (k in landAt.indices) if (landAt[k] == time) { landAt[k] = NONE; landing--; set(geo.slotCell[k], SOLID, true) }
        if (closed != 0) openSince = NONE
        else { if (openSince == NONE) openSince = time; if (solvedAt == NONE && time - openSince + 1 >= hold) solvedAt = openSince }
    }

    fun moving() = sourceOn || queued != 0 || landing != 0

    private fun toggle(k: Int) {
        val c = geo.slotCell[k]
        if (landAt[k] != NONE) { landAt[k] = NONE; landing--; set(c, SOLID, true) }
        if (slotIn[k]) set(c, AIR, true)
        else {
            if (cells[c] >= 0) set(c, AIR, true)
            cells[c] = SOLID; touched = true; landAt[k] = time + LAND; landing++
        }
        slotIn[k] = !slotIn[k]
    }

    private fun outlets() {
        var now = 0
        for (o in geo.outletCell.indices) if (cells[geo.outletCell[o]] >= 0) now = now or (1 shl o)
        val arrived = now and wet.inv(); wet = now
        if (arrived == 0) return
        for (o in geo.outletCell.indices) if (arrived and (1 shl o) != 0) {
            if (closed and (1 shl o) == 0) wrongHits++
            closed = closed xor (1 shl o)
        }
    }

    private fun write(c: Int, v: Int) { cells[c] = v; touched = true; onWrite?.invoke(c, phase) }
    private fun set(c: Int, v: Int, notify: Boolean) {
        val before = cells[c]; write(c, v)
        if (v >= 0 && v and DYN != 0 && !(before >= 0 && before and DYN != 0)) schedule(c)
        if (notify) notify(c)
    }
    private fun schedule(c: Int) {
        if (due[c] != NONE) return
        val t = time + RATE; due[c] = t; val b = t and 7
        if (queueLen[b] == queue[b].size) queue[b] = queue[b].copyOf(2 * queueLen[b])
        queue[b][queueLen[b]++] = c; queued++
    }
    private fun notify(c: Int) {
        for (d in geo.notifyOrder) { val q = c + d; val v = cells[q]; if (v >= 0 && v and DYN == 0) { write(q, v or DYN); schedule(q) } }
    }
    private fun runDue() {
        val b = time and 7; val n = queueLen[b]; queued -= n; val list = queue[b]; var m = 0
        for (i in 0 until n) { val c = list[i]; if (due[c] == time) { due[c] = NONE; list[m++] = c } }
        queueLen[b] = 0
        for (i in 0 until m) { val c = list[i]; val v = cells[c]; if (v >= 0 && v and DYN != 0) update(c) }
    }

    private fun level(c: Int) = cells[c].let { if (it >= 0) it and 15 else -1 }
    private fun checkAdjacent(q: Int, cur: Int): Int {
        var i = level(q); if (i < 0) return cur; if (i == 0) adj++; if (i >= 8) i = 0
        return if (cur >= 0 && i >= cur) cur else i
    }

    private fun update(c: Int) {
        var i = cells[c] and 15
        if (i > 0) {
            var l = -100; adj = 0
            for (d in geo.horizontal) l = checkAdjacent(c + d, l)
            var i1 = l + 1; if (i1 >= 8 || l < 0) i1 = -1
            val up = level(c + geo.w); if (up >= 0) i1 = if (up >= 8) up else up + 8
            if (adj >= 2) { val below = c - geo.w; if (cells[below] == SOLID || level(below) == 0) i1 = 0 }
            if (i1 == i) write(c, i)
            else { i = i1; if (i1 < 0) set(c, AIR, true) else { set(c, i1 or DYN, false); schedule(c); notify(c) } }
        } else write(c, i)
        if (i < 0) return
        val below = c - geo.w
        if (cells[below] == AIR) { if (cells[below] == AIR) set(below, (if (i >= 8) i else i + 8) or DYN, true) }
        else if (i == 0 || cells[below] == SOLID) {
            val k1 = if (i >= 8) 1 else i + 1; if (k1 >= 8) return
            val dirs = flowDirections(c)
            for (d in geo.setOrder) if (dirs and (if (d > 0) 1 else 2) != 0 && cells[c + d] == AIR) set(c + d, k1 or DYN, true)
        }
    }

    fun randomTick(c: Int) { val v = cells[c]; if (v >= 0 && v and DYN != 0) update(c) }

    private fun flowDirections(c: Int): Int {
        var best = 1000; var set = 0
        for (d in geo.horizontal) {
            val q = c + d; if (cells[q] == SOLID) continue
            val v = cells[q]; if (v >= 0 && v and 15 == 0) continue
            val j = if (cells[q - geo.w] == SOLID) flowCost(q, 1, -d) else 0
            if (j < best) set = 0; if (j <= best) { set = set or (if (d > 0) 1 else 2); best = j }
        }
        return set
    }

    private fun flowCost(c: Int, dist: Int, cameFrom: Int): Int {
        var best = 1000
        for (d in geo.horizontal) {
            if (d == cameFrom) continue
            val q = c + d; if (cells[q] == SOLID) continue
            val v = cells[q]; if (v >= 0 && v and 15 == 0) continue
            if (cells[q - geo.w] != SOLID) return dist
            if (dist < 4) { val j = flowCost(q, dist + 1, -d); if (j < best) best = j }
        }
        return best
    }

    companion object {
        const val AIR = -1; const val SOLID = -2; const val DYN = 16; const val NONE = Int.MIN_VALUE
        const val RATE = 5; const val LAND = 2; const val WATER_LEVER = 6; const val WATER_BIT = 1 shl 6; const val BLOCK_LEVERS = 63

        fun fresh(geo: Geometry, slotIn: BooleanArray, closed: Int, time: Int = 0): WaterSim {
            val cells = IntArray(geo.w * geo.h) { SOLID }
            for (c in geo.open) cells[c] = AIR
            for (k in geo.slotCell.indices) cells[geo.slotCell[k]] = if (slotIn[k]) SOLID else AIR
            cells[geo.source] = SOLID
            return WaterSim(geo, cells, IntArray(cells.size) { NONE }, Array(8) { IntArray(16) }, IntArray(8), slotIn.copyOf(), IntArray(geo.slotCell.size) { NONE }).also {
                it.closed = closed; it.time = time
            }
        }

        fun observed(geo: Geometry, slotIn: BooleanArray, closed: Int, water: IntArray, sourceOn: Boolean, wet: Int, time: Int) =
            fresh(geo, slotIn, closed, time).apply {
                for (c in water.indices) if (water[c] >= 0 && cells[c] == AIR) cells[c] = water[c]
                if (sourceOn) { cells[geo.source] = 0; this.sourceOn = true }
                this.wet = wet
                for (c in cells.indices) if (cells[c] >= 0) { cells[c] = cells[c] or DYN; schedule(c) }
            }
    }
}

class Lcg(seed: Long = 0L) {
    private var s = 0L
    init { seed(seed) }
    fun seed(v: Long) { s = (v xor 0x5DEECE66DL) and ((1L shl 48) - 1) }
    private fun next(bits: Int): Int { s = (s * 0x5DEECE66DL + 0xBL) and ((1L shl 48) - 1); return (s ushr (48 - bits)).toInt() }
    fun nextInt(bound: Int): Int {
        var u = next(31); val m = bound - 1
        if (bound and m == 0) return ((bound.toLong() * u) shr 31).toInt()
        while (true) { val r = u % bound; if (u - r + m >= 0) return r; u = next(31) }
    }
    fun next53() = (next(26).toLong() shl 27) + next(27)
}

class Gaps private constructor(private val rate: Double, private val cap: Int) {
    private val from = LongArray(cap + 1)
    private val coarse = IntArray(1 shl 12)
    init {
        val lq = ln(1.0 - rate)
        fun gap(m: Long) = (ln(1.0 - m * (1.0 / (1L shl 53))) / lq).toInt()
        for (k in 1..cap) {
            var lo = from[k - 1]; var hi = (1L shl 53) - 1
            while (lo < hi) { val mid = (lo + hi) ushr 1; if (gap(mid) >= k) hi = mid else lo = mid + 1 }
            from[k] = if (gap(lo) >= k) lo else Long.MAX_VALUE
        }
        var k = 0
        for (i in coarse.indices) { val m = i.toLong() shl 41; while (k < cap && from[k + 1] <= m) k++; coarse[i] = k }
    }
    fun next(r: Lcg): Int {
        val m = r.next53(); var k = coarse[(m ushr 41).toInt()]
        while (k < cap && from[k + 1] <= m) k++; return k
    }
    companion object {
        @Volatile private var last: Gaps? = null
        fun of(rate: Double, cap: Int) = last?.takeIf { it.rate == rate && it.cap == cap } ?: Gaps(rate, cap).also { last = it }
    }
}
