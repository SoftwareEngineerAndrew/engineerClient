package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame

// Walls stop line of sight and a doorway shows only a narrow cone, so: the camera's room plus straight lines from its
// tile to the first gap. Given up: far tiles of a big room seen through a door, and walls someone broke.
object TileRule {
    private const val N = DungeonFrame.TILES
    private val DIRS = arrayOf(intArrayOf(1, 0), intArrayOf(-1, 0), intArrayOf(0, 1), intArrayOf(0, -1))

    fun bit(tx: Int, tz: Int): Long = 1L shl (tz * N + tx)

    // A tile is its room's 31 blocks plus the gap column either side, so a camera in a doorway is in both rooms.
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

    // Hypixel rooms are 4 tiles at most; more joined means a singleplayer world (ADM counts it as a dungeon): cull nothing.
    const val MAX_ROOM = 8

    fun room(tx: Int, tz: Int, joined: (Int) -> Boolean): Long {
        var set = bit(tx, tz)
        val stack = IntArray(N * N); var top = 0
        stack[top++] = tz * N + tx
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
            if (java.lang.Long.bitCount(room(tx, tz) { link(it) == Link.JOIN }) > MAX_ROOM) return 0L
            set = set or relevant(tx, tz, link)
        }
        return set
    }
}

// A tile is 32 blocks from -200, so every other chunk spans two tiles: a chunk is culled only when all of it is outside.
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

    fun keeps(cx: Int, cz: Int): Boolean {
        val ix = cx - MIN; val iz = cz - MIN
        return ix in 0 until SPAN && iz in 0 until SPAN && keep[iz * SPAN + ix]
    }

    fun count(test: (Int, Int) -> Boolean): Int {
        var n = 0
        for (i in keep.indices) if (keep[i] && test(i % SPAN + MIN, i / SPAN + MIN)) n++
        return n
    }

    companion object {
        fun chunks(t: Int): IntRange =
            Math.floorDiv(DungeonFrame.tileMin(t) - 1, 16)..Math.floorDiv(DungeonFrame.tileMin(t) + DungeonFrame.TILE_SIZE, 16)

        val MIN: Int = chunks(0).first
        val SPAN: Int = chunks(DungeonFrame.TILES - 1).last - MIN + 1
    }
}
