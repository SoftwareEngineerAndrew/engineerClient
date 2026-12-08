package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import kotlin.math.*

enum class Link {
    GAP, CLOSED_DOOR, OPEN_DOOR, JOIN, UNKNOWN;
    val passes: Boolean get() = this != GAP
    val passesOpen: Boolean get() = this == OPEN_DOOR || this == JOIN || this == UNKNOWN
    val joins: Boolean get() = this == JOIN || this == UNKNOWN
    val isDoor: Boolean get() = this == OPEN_DOOR || this == CLOSED_DOOR
}

fun interface Columns { fun empty(x: Int, z: Int): Boolean? }
fun interface DoorBlocks { fun isSealed(axis: Char, tx: Int, tz: Int): Boolean }

object Links {
    const val COUNT = 60
    const val MIDDLE = 15
    val BESIDE = intArrayOf(8, 9, 10, 20, 21, 22, 23)
    private const val E_COUNT = (DungeonFrame.TILES - 1) * DungeonFrame.TILES

    fun index(axis: Char, tx: Int, tz: Int): Int = when (axis) {
        'E' -> if (tx in 0 until DungeonFrame.TILES - 1 && tz in 0 until DungeonFrame.TILES) tz * (DungeonFrame.TILES - 1) + tx else -1
        else -> if (tx in 0 until DungeonFrame.TILES && tz in 0 until DungeonFrame.TILES - 1) E_COUNT + tz * DungeonFrame.TILES + tx else -1
    }
    fun between(tx: Int, tz: Int, dx: Int, dz: Int): Int = when {
        dx > 0 -> index('E', tx, tz); dx < 0 -> index('E', tx - 1, tz)
        dz > 0 -> index('S', tx, tz); else -> index('S', tx, tz - 1)
    }
    fun cell(axis: Char, tx: Int, tz: Int, along: Int): Pair<Int, Int> = cellX(axis, tx, along) to cellZ(axis, tz, along)
    fun cellX(axis: Char, tx: Int, along: Int): Int = DungeonFrame.tileMin(tx) + if (axis == 'E') DungeonFrame.TILE_SIZE else along
    fun cellZ(axis: Char, tz: Int, along: Int): Int = DungeonFrame.tileMin(tz) + if (axis == 'E') along else DungeonFrame.TILE_SIZE

    fun read(axis: Char, tx: Int, tz: Int, columns: Columns): Link = read(axis, tx, tz, columns, null)
    fun read(axis: Char, tx: Int, tz: Int, columns: Columns, doors: DoorBlocks?): Link {
        val middle = columns.empty(cellX(axis, tx, MIDDLE), cellZ(axis, tz, MIDDLE)) ?: return Link.UNKNOWN
        var besideCount = 0
        for (a in BESIDE) if (columns.empty(cellX(axis, tx, a), cellZ(axis, tz, a)) == false) besideCount++
        if (besideCount * 2 > BESIDE.size) return Link.JOIN
        if (middle) return Link.GAP
        return if (doors != null && doors.isSealed(axis, tx, tz)) Link.CLOSED_DOOR else Link.OPEN_DOOR
    }
    fun read(i: Int, columns: Columns): Link = read(i, columns, null)
    fun read(i: Int, columns: Columns, doors: DoorBlocks?): Link =
        if (i < E_COUNT) read('E', i % (DungeonFrame.TILES - 1), i / (DungeonFrame.TILES - 1), columns, doors)
        else read('S', (i - E_COUNT) % DungeonFrame.TILES, (i - E_COUNT) / DungeonFrame.TILES, columns, doors)
}

object TileRule {
    private const val N = DungeonFrame.TILES
    const val MAX_ROOM = 8
    private val DIRS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))

    fun bit(tx: Int, tz: Int): Long = 1L shl (tz * N + tx)
    fun tilesAt(block: Int): IntRange = maxOf(0, Math.floorDiv(block - DungeonFrame.ORIGIN, DungeonFrame.PITCH))..minOf(N - 1, Math.floorDiv(block - DungeonFrame.ORIGIN + 1, DungeonFrame.PITCH))
    fun span(block: Int): Int { val r = tilesAt(block); return if (r.isEmpty()) -1 else r.first * N + r.last }

    fun room(tx: Int, tz: Int, joined: (Int) -> Boolean): Long {
        var set = bit(tx, tz); val stack = IntArray(N * N); var top = 0; stack[top++] = tz * N + tx
        while (top > 0) {
            val t = stack[--top]; val x = t % N; val z = t / N
            for (d in DIRS) {
                val slot = Links.between(x, z, d[0], d[1])
                if (slot < 0 || !joined(slot)) continue
                val b = bit(x + d[0], z + d[1])
                if (set and b == 0L) { set = set or b; stack[top++] = (z + d[1]) * N + x + d[0] }
            }
        }
        return set
    }

    fun relevant(tx: Int, tz: Int, link: (Int) -> Link): Long {
        if (tx !in 0 until N || tz !in 0 until N) return 0L
        var set = room(tx, tz) { link(it).joins }
        for (d in DIRS) {
            var x = tx; var z = tz
            while (true) {
                val slot = Links.between(x, z, d[0], d[1]); if (slot < 0 || !link(slot).passes) break
                x += d[0]; z += d[1]; set = set or bit(x, z)
            }
        }
        return set
    }

    fun relevantAt(x: Int, z: Int, link: (Int) -> Link): Long {
        var set = 0L
        for (tz in tilesAt(z)) for (tx in tilesAt(x)) {
            if (java.lang.Long.bitCount(room(tx, tz) { link(it) == Link.JOIN }) > MAX_ROOM) return 0L
            set = set or relevant(tx, tz, link)
        }
        return set
    }
}

class CullMask(val tiles: Long) {
    private val keep = BooleanArray(SPAN * SPAN)
    val kept: Int
    init {
        for (t in 0 until DungeonFrame.TILE_COUNT) {
            if (tiles and (1L shl t) == 0L) continue
            val x = chunks(t % DungeonFrame.TILES); val z = chunks(t / DungeonFrame.TILES)
            for (cz in z) for (cx in x) keep[(cz - MIN) * SPAN + (cx - MIN)] = true
        }
        kept = keep.count { it }
    }
    fun keeps(cx: Int, cz: Int): Boolean = (cx - MIN).let { ix -> (cz - MIN).let { iz -> ix in 0 until SPAN && iz in 0 until SPAN && keep[iz * SPAN + ix] } }
    fun count(test: (Int, Int) -> Boolean): Int {
        var n = 0; for (i in keep.indices) if (keep[i] && test(i % SPAN + MIN, i / SPAN + MIN)) n++; return n
    }
    companion object {
        fun chunks(t: Int): IntRange = Math.floorDiv(DungeonFrame.tileMin(t) - 1, 16)..Math.floorDiv(DungeonFrame.tileMin(t) + DungeonFrame.TILE_SIZE, 16)
        val MIN: Int = chunks(0).first
        val SPAN: Int = chunks(DungeonFrame.TILES - 1).last - MIN + 1
    }
}

object PortalRule {
    const val ROOF_Y = 105.0; const val MAX_STEPS = 5; const val MARGIN = 1.5
    const val ANGLE_MARGIN_DEG = 15.0; const val DOOR_Y_MIN = 69.0; const val DOOR_Y_MAX = 73.0
    private const val QUEUE_CAP = 64; private const val QUEUE_MASK = QUEUE_CAP - 1
    private val DX = intArrayOf(1, -1, 0, 0); private val DZ = intArrayOf(0, 0, 1, -1)

    class Solver {
        private val rx0 = FloatArray(DungeonFrame.TILE_COUNT); private val ry0 = FloatArray(DungeonFrame.TILE_COUNT)
        private val rx1 = FloatArray(DungeonFrame.TILE_COUNT); private val ry1 = FloatArray(DungeonFrame.TILE_COUNT)
        private val steps = IntArray(DungeonFrame.TILE_COUNT); private val queue = IntArray(QUEUE_CAP); private val projOut = FloatArray(4)

        fun relevantAt(
            cx: Double, cy: Double, cz: Double, yawDeg: Float, pitchDeg: Float, fovDeg: Float, aspect: Float,
            useFrustum: Boolean, cullClosedDoors: Boolean, trackBrokenWalls: Boolean, broken: BooleanArray?, link: (Int) -> Link,
        ): Long {
            if (cy > ROOF_Y) return 0L
            val txRange = TileRule.tilesAt(Math.floor(cx).toInt()); val tzRange = TileRule.tilesAt(Math.floor(cz).toInt())
            if (txRange.isEmpty() || tzRange.isEmpty()) return 0L
            var cameraMask = 0L; var startMask = 0L
            for (tz in tzRange) for (tx in txRange) {
                if (java.lang.Long.bitCount(TileRule.room(tx, tz) { link(it) == Link.JOIN }) > TileRule.MAX_ROOM) return 0L
                cameraMask = cameraMask or TileRule.bit(tx, tz); startMask = startMask or TileRule.room(tx, tz) { link(it).joins }
            }
            if (startMask == 0L) return 0L

            var head = 0; var tail = 0; var reachedMask = startMask; var inQueueMask = cameraMask
            for (t in 0 until DungeonFrame.TILE_COUNT) {
                val bit = 1L shl t
                if ((cameraMask and bit) != 0L) { rx0[t] = -1f; ry0[t] = -1f; rx1[t] = 1f; ry1[t] = 1f; steps[t] = 0; queue[tail++ and QUEUE_MASK] = t }
                else if ((startMask and bit) != 0L) { rx0[t] = 1f; ry0[t] = 1f; rx1[t] = -1f; ry1[t] = -1f; steps[t] = Int.MAX_VALUE }
            }

            val yr = Math.toRadians(yawDeg.toDouble()); val pr = Math.toRadians(pitchDeg.toDouble())
            val fx = -sin(yr) * cos(pr); val fy = -sin(pr); val fz = cos(yr) * cos(pr)
            val rx = -cos(yr); val rz = -sin(yr)
            val ux = -rz * fy; val uy = rz * fx - rx * fz; val uz = rx * fy
            val tanY = tan(Math.toRadians(min(150.0, max(30.0, fovDeg.toDouble()) + ANGLE_MARGIN_DEG) * 0.5))
            val tanX = tanY * max(0.5, aspect.toDouble())

            while (head < tail) {
                val t = queue[head++ and QUEUE_MASK]; inQueueMask = inQueueMask and (1L shl t).inv()
                val tx = t % DungeonFrame.TILES; val tz = t / DungeonFrame.TILES
                val c0 = rx0[t]; val c1 = ry0[t]; val c2 = rx1[t]; val c3 = ry1[t]; val curSteps = steps[t]
                for (d in 0 until 4) {
                    val nx = tx + DX[d]; val nz = tz + DZ[d]
                    if (nx !in 0 until DungeonFrame.TILES || nz !in 0 until DungeonFrame.TILES) continue
                    val slot = Links.between(tx, tz, DX[d], DZ[d]); if (slot < 0) continue
                    val lk = link(slot); val isJoin = lk == Link.JOIN
                    val isBroken = !isJoin && trackBrokenWalls && broken != null && slot < broken.size && broken[slot]
                    if (!isJoin && (curSteps >= MAX_STEPS || (lk == Link.GAP && !isBroken) || (lk == Link.CLOSED_DOOR && cullClosedDoors && !isBroken))) continue
                    var nx0 = c0; var ny0 = c1; var nx1 = c2; var ny1 = c3
                    if (useFrustum && lk != Link.UNKNOWN) {
                        val acrossX = d < 2
                        val gap = (DungeonFrame.ORIGIN + DungeonFrame.PITCH * (if (acrossX) min(tx, nx) else min(tz, nz)) + DungeonFrame.TILE_SIZE).toDouble()
                        val a0 = DungeonFrame.tileMin(if (acrossX) tz else tx).toDouble()
                        val y0 = if (isJoin || isBroken) 0.0 else DOOR_Y_MIN - MARGIN
                        val y1 = if (isJoin || isBroken) 140.0 else DOOR_Y_MAX + MARGIN
                        val s0 = if (isJoin || isBroken) a0 - MARGIN else a0 + 14.0 - MARGIN
                        val s1 = if (isJoin || isBroken) a0 + DungeonFrame.TILE_SIZE + MARGIN else a0 + 17.0 + MARGIN
                        val ok = if (acrossX) projectBox(cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, tanX, tanY, gap - 1.0 - MARGIN, y0, s0, gap + 2.0 + MARGIN, y1, s1, c0, c1, c2, c3, projOut)
                        else projectBox(cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, tanX, tanY, s0, y0, gap - 1.0 - MARGIN, s1, y1, gap + 2.0 + MARGIN, c0, c1, c2, c3, projOut)
                        if (!ok) continue
                        nx0 = projOut[0]; ny0 = projOut[1]; nx1 = projOut[2]; ny1 = projOut[3]
                    }
                    val nSteps = if (isJoin) curSteps else curSteps + 1
                    val n = nz * DungeonFrame.TILES + nx; val nBit = 1L shl n
                    if ((reachedMask and nBit) != 0L) {
                        if (rx0[n] > rx1[n]) { rx0[n] = nx0; ry0[n] = ny0; rx1[n] = nx1; ry1[n] = ny1; steps[n] = nSteps }
                        else if (rx0[n] <= nx0 && ry0[n] <= ny0 && rx1[n] >= nx1 && ry1[n] >= ny1 && steps[n] <= nSteps) continue
                        else { rx0[n] = min(rx0[n], nx0); ry0[n] = min(ry0[n], ny0); rx1[n] = max(rx1[n], nx1); ry1[n] = max(ry1[n], ny1); steps[n] = min(steps[n], nSteps) }
                    } else {
                        reachedMask = reachedMask or nBit; rx0[n] = nx0; ry0[n] = ny0; rx1[n] = nx1; ry1[n] = ny1; steps[n] = nSteps
                    }
                    if ((inQueueMask and nBit) == 0L) { inQueueMask = inQueueMask or nBit; queue[tail++ and QUEUE_MASK] = n }
                }
            }
            return reachedMask
        }

        private fun projectBox(
            cx: Double, cy: Double, cz: Double, fx: Double, fy: Double, fz: Double, rx: Double, rz: Double,
            ux: Double, uy: Double, uz: Double, tanX: Double, tanY: Double,
            x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double,
            c0: Float, c1: Float, c2: Float, c3: Float, out: FloatArray,
        ): Boolean {
            var anyFront = false; var anyBehind = false
            var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
            for (k in 0 until 8) {
                val dx = (if ((k and 1) == 0) x0 else x1) - cx; val dy = (if ((k and 2) == 0) y0 else y1) - cy; val dz = (if ((k and 4) == 0) z0 else z1) - cz
                val depth = dx * fx + dy * fy + dz * fz
                if (depth <= 0.1) anyBehind = true else {
                    anyFront = true
                    val sx = ((dx * rx + dz * rz) / (depth * tanX)).toFloat(); val sy = ((dx * ux + dy * uy + dz * uz) / (depth * tanY)).toFloat()
                    if (sx < minX) minX = sx; if (sx > maxX) maxX = sx; if (sy < minY) minY = sy; if (sy > maxY) maxY = sy
                }
            }
            if (!anyFront) return false
            if (anyBehind) { out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3; return true }
            val nx0 = max(minX, c0); val ny0 = max(minY, c1); val nx1 = min(maxX, c2); val ny1 = min(maxY, c3)
            if (nx0 < nx1 && ny0 < ny1) { out[0] = nx0; out[1] = ny0; out[2] = nx1; out[3] = ny1; return true }
            return false
        }
    }
}
