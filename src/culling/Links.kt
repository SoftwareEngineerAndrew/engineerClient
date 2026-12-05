package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame

// What separates two neighbouring tiles of the 6x6 grid, read from the 1-block gap between them.
enum class Link {
    GAP,
    CLOSED_DOOR,
    OPEN_DOOR,
    JOIN,
    // Unloaded chunk counts as joined: only what is known to be out of sight is culled.
    UNKNOWN;

    val passes: Boolean get() = this != GAP
    val passesOpen: Boolean get() = this == OPEN_DOOR || this == JOIN || this == UNKNOWN
    val joins: Boolean get() = this == JOIN || this == UNKNOWN
    val isDoor: Boolean get() = this == OPEN_DOOR || this == CLOSED_DOOR
}

fun interface Columns {
    // null when its chunk isn't loaded.
    fun empty(x: Int, z: Int): Boolean?
}

fun interface DoorBlocks {
    fun isSealed(axis: Char, tx: Int, tz: Int): Boolean
}

// Axis 'E' is between (tx, tz) and (tx + 1, tz), 'S' between (tx, tz) and (tx, tz + 1).
object Links {
    const val COUNT = 60
    const val MIDDLE = 15
    // Same chunk as the middle column (8 to 23 is one chunk), so a slot is read whole or not at all.
    val BESIDE = intArrayOf(8, 9, 10, 20, 21, 22, 23)

    private const val E_COUNT = (DungeonFrame.TILES - 1) * DungeonFrame.TILES

    fun index(axis: Char, tx: Int, tz: Int): Int = when (axis) {
        'E' -> if (tx in 0 until DungeonFrame.TILES - 1 && tz in 0 until DungeonFrame.TILES) tz * (DungeonFrame.TILES - 1) + tx else -1
        else -> if (tx in 0 until DungeonFrame.TILES && tz in 0 until DungeonFrame.TILES - 1) E_COUNT + tz * DungeonFrame.TILES + tx else -1
    }

    fun between(tx: Int, tz: Int, dx: Int, dz: Int): Int = when {
        dx > 0 -> index('E', tx, tz)
        dx < 0 -> index('E', tx - 1, tz)
        dz > 0 -> index('S', tx, tz)
        else -> index('S', tx, tz - 1)
    }

    fun cell(axis: Char, tx: Int, tz: Int, along: Int): Pair<Int, Int> =
        if (axis == 'E') (DungeonFrame.tileMin(tx) + DungeonFrame.TILE_SIZE) to (DungeonFrame.tileMin(tz) + along)
        else (DungeonFrame.tileMin(tx) + along) to (DungeonFrame.tileMin(tz) + DungeonFrame.TILE_SIZE)

    fun cellX(axis: Char, tx: Int, along: Int): Int =
        if (axis == 'E') DungeonFrame.tileMin(tx) + DungeonFrame.TILE_SIZE else DungeonFrame.tileMin(tx) + along

    fun cellZ(axis: Char, tz: Int, along: Int): Int =
        if (axis == 'E') DungeonFrame.tileMin(tz) + along else DungeonFrame.tileMin(tz) + DungeonFrame.TILE_SIZE

    fun read(axis: Char, tx: Int, tz: Int, columns: Columns): Link = read(axis, tx, tz, columns, null)

    fun read(axis: Char, tx: Int, tz: Int, columns: Columns, doors: DoorBlocks?): Link {
        val middle = columns.empty(cellX(axis, tx, MIDDLE), cellZ(axis, tz, MIDDLE)) ?: return Link.UNKNOWN
        var besideCount = 0
        for (i in BESIDE.indices) {
            if (columns.empty(cellX(axis, tx, BESIDE[i]), cellZ(axis, tz, BESIDE[i])) == false) besideCount++
        }
        if (besideCount * 2 > BESIDE.size) return Link.JOIN
        if (middle) return Link.GAP
        return if (doors != null && doors.isSealed(axis, tx, tz)) Link.CLOSED_DOOR else Link.OPEN_DOOR
    }

    fun read(i: Int, columns: Columns): Link = read(i, columns, null)

    fun read(i: Int, columns: Columns, doors: DoorBlocks?): Link =
        if (i < E_COUNT) read('E', i % (DungeonFrame.TILES - 1), i / (DungeonFrame.TILES - 1), columns, doors)
        else read('S', (i - E_COUNT) % DungeonFrame.TILES, (i - E_COUNT) / DungeonFrame.TILES, columns, doors)
}
