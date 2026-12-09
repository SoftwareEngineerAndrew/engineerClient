package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame

// Pure. Relevant tiles of 6x6 grid = camera's room + straight N/E/S/W lines from its tile to first gap (walls block LOS;
// doorway 3 wide, deep -> narrow cone). Lost: far tiles of big room seen through a door; broken walls.
object TileRule {
    private const val N = DungeonFrame.TILES
    private val DIRS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))

    // z*6+x, ADM numbering.
    fun bit(tx: Int, tz: Int): Long = 1L shl (tz * N + tx)

    // Tile = room's 31 blocks + gap column each side -> camera in doorway is in both rooms.
    fun tilesAt(block: Int): IntRange {
        val t = Math.floorDiv(block - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        val next = Math.floorDiv(block - DungeonFrame.ORIGIN + 1, DungeonFrame.PITCH)
        return maxOf(0, t)..minOf(N - 1, next)
    }

    fun span(block: Int): Int {
        val t = Math.floorDiv(block - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        val next = Math.floorDiv(block - DungeonFrame.ORIGIN + 1, DungeonFrame.PITCH)
        val first = maxOf(0, t); val last = minOf(N - 1, next)
        return if (first > last) -1 else first * N + last
    }

    // span of a block range: first tile of the low block .. last tile of the high block, -1 if either end is off the grid
    fun boxSpan(lo: Int, hi: Int): Int {
        val a = span(lo)
        val b = span(hi)
        return if (a < 0 || b < 0) -1 else a / N * N + b % N
    }

    // span of the blocks between two coordinates on one axis (a moving thing's last and current position)
    @JvmStatic
    fun pathSpan(a: Double, b: Double): Int = boxSpan(Math.floor(minOf(a, b)).toInt(), Math.floor(maxOf(a, b)).toInt())

    // Max joined room size before "not a Hypixel dungeon, cull nothing": CullTunables.maxRoom.

    // Tiles joined to (tx,tz) through `joined` slots. Inline + fixed-point flood over the set's bits: no stack array and no
    // lambda object (the solver's topology pass calls it with a LinkSource read).
    inline fun room(tx: Int, tz: Int, joined: (Int) -> Boolean): Long {
        var set = bit(tx, tz)
        var frontier = set
        while (frontier != 0L) {
            var grown = 0L
            var f = frontier
            while (f != 0L) {
                val t = java.lang.Long.numberOfTrailingZeros(f)
                f = f and (f - 1)
                val x = t % DungeonFrame.TILES; val z = t / DungeonFrame.TILES
                for (d in 0 until 4) {
                    val dx = STEP_X[d]; val dz = STEP_Z[d]
                    val slot = Links.between(x, z, dx, dz)
                    if (slot < 0) continue
                    val b = bit(x + dx, z + dz)
                    if ((set or grown) and b != 0L) continue
                    if (joined(slot)) grown = grown or b
                }
            }
            set = set or grown
            frontier = grown
        }
        return set
    }

    @PublishedApi internal val STEP_X = intArrayOf(1, -1, 0, 0)
    @PublishedApi internal val STEP_Z = intArrayOf(0, 0, 1, -1)

    fun relevant(tx: Int, tz: Int, link: (Int) -> Link): Long {
        if (tx !in 0 until N || tz !in 0 until N) return 0L
        var set = room(tx, tz) { link(it).joins }
        for (d in DIRS) {
            var x = tx; var z = tz
            while (true) {
                val slot = Links.between(x, z, d[0], d[1])
                if (slot < 0 || !link(slot).passes) break
                x += d[0]; z += d[1]
                set = set or bit(x, z)
            }
        }
        return set
    }

    fun relevantAt(x: Int, z: Int, link: (Int) -> Link): Long {
        var set = 0L
        for (tz in tilesAt(z)) for (tx in tilesAt(x)) {
            if (java.lang.Long.bitCount(room(tx, tz) { link(it) == Link.JOIN }) > CullTunables.maxRoom) return 0L
            set = set or relevant(tx, tz, link)
        }
        return set
    }
}

// Tiles 32 blocks from -200 -> every other chunk spans 2 tiles; chunk culled only if wholly outside the kept tiles. Immutable.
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

    // Chunks off the tile grid hold no room: never culled.
    fun keeps(cx: Int, cz: Int): Boolean {
        val ix = cx - MIN; val iz = cz - MIN
        return ix !in 0 until SPAN || iz !in 0 until SPAN || keep[iz * SPAN + ix]
    }

    fun count(test: (Int, Int) -> Boolean): Int {
        var n = 0
        for (i in keep.indices) if (keep[i] && test(i % SPAN + MIN, i / SPAN + MIN)) n++
        return n
    }

    companion object {
        fun chunks(t: Int): IntRange =
            Math.floorDiv(DungeonFrame.tileMin(t) - 1, 16)..Math.floorDiv(DungeonFrame.tileMin(t) + DungeonFrame.TILE_SIZE, 16)

        // MIN=-13, SPAN=13
        val MIN: Int = chunks(0).first
        val SPAN: Int = chunks(DungeonFrame.TILES - 1).last - MIN + 1
    }
}
