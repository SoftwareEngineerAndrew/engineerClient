package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame

/**
 * What stands between two neighbouring tiles of the dungeon's 6x6 grid, as the dungeon map draws it: read from the blocks
 * in the 1-block gap between the two tiles ([Links.read]).
 */
enum class Link {
    /** Nothing: two rooms' walls face each other across an empty gap. The map's gap. */
    GAP,
    /** A doorway between two rooms currently sealed by a wither, blood, or entrance door. */
    CLOSED_DOOR,
    /** An open doorway between two rooms. */
    OPEN_DOOR,
    /** One room on both tiles: its own blocks run across the gap. */
    JOIN,
    /** The gap's chunk isn't loaded. Counts as joined: only what is known to be out of sight is left out. */
    UNKNOWN;

    /** A straight line of tiles goes on through it (open or closed door, join, or unknown). */
    val passes: Boolean get() = this != GAP
    /** Can currently be seen through (not a gap and not a sealed door). */
    val passesOpen: Boolean get() = this == OPEN_DOOR || this == JOIN || this == UNKNOWN
    /** The tiles either side are one room. */
    val joins: Boolean get() = this == JOIN || this == UNKNOWN
    /** Whether this slot is a doorway (open or closed). */
    val isDoor: Boolean get() = this == OPEN_DOOR || this == CLOSED_DOOR
}

/** The loaded blocks, by column. */
fun interface Columns {
    /** Whether column ([x], [z]) has no block at any height; null when its chunk isn't loaded. */
    fun empty(x: Int, z: Int): Boolean?
}

/** Optional check for whether a doorway's 3x4 opening is completely sealed by opaque blocks. */
fun interface DoorBlocks {
    fun isSealed(axis: Char, tx: Int, tz: Int): Boolean
}

/**
 * The 60 places two tiles meet (the dungeon pack's door slots): axis 'E' between tile (tx, tz) and (tx + 1, tz), 'S'
 * between (tx, tz) and (tx, tz + 1). Pure.
 */
object Links {
    const val COUNT = 60
    /** The middle of a tile side, along it from the tile's corner: where doors stand. */
    const val MIDDLE = 15
    /**
     * Columns of the gap to either side of a door, clear of its unit, along the side. They share the middle column's
     * chunk (8 to 23 along the side is one chunk), so a slot is read whole or not at all.
     */
    val BESIDE = intArrayOf(8, 9, 10, 20, 21, 22, 23)

    private const val E_COUNT = (DungeonFrame.TILES - 1) * DungeonFrame.TILES

    /** The slot's number (0 until [COUNT]), or -1 when ([tx], [tz]) has no such neighbour on the grid. */
    fun index(axis: Char, tx: Int, tz: Int): Int = when (axis) {
        'E' -> if (tx in 0 until DungeonFrame.TILES - 1 && tz in 0 until DungeonFrame.TILES) tz * (DungeonFrame.TILES - 1) + tx else -1
        else -> if (tx in 0 until DungeonFrame.TILES && tz in 0 until DungeonFrame.TILES - 1) E_COUNT + tz * DungeonFrame.TILES + tx else -1
    }

    /** The slot between tile ([tx], [tz]) and its neighbour ([dx], [dz]) away (one of them 0, the other 1 or -1), or -1 off the grid. */
    fun between(tx: Int, tz: Int, dx: Int, dz: Int): Int = when {
        dx > 0 -> index('E', tx, tz)
        dx < 0 -> index('E', tx - 1, tz)
        dz > 0 -> index('S', tx, tz)
        else -> index('S', tx, tz - 1)
    }

    /** World (x, z) of the gap cell [along] the side of slot ([axis], [tx], [tz]). */
    fun cell(axis: Char, tx: Int, tz: Int, along: Int): Pair<Int, Int> =
        if (axis == 'E') (DungeonFrame.tileMin(tx) + DungeonFrame.TILE_SIZE) to (DungeonFrame.tileMin(tz) + along)
        else (DungeonFrame.tileMin(tx) + along) to (DungeonFrame.tileMin(tz) + DungeonFrame.TILE_SIZE)

    /** World X of the gap cell [along] the side of slot ([axis], [tx], [tz]). */
    fun cellX(axis: Char, tx: Int, along: Int): Int =
        if (axis == 'E') DungeonFrame.tileMin(tx) + DungeonFrame.TILE_SIZE else DungeonFrame.tileMin(tx) + along

    /** World Z of the gap cell [along] the side of slot ([axis], [tx], [tz]). */
    fun cellZ(axis: Char, tz: Int, along: Int): Int =
        if (axis == 'E') DungeonFrame.tileMin(tz) + along else DungeonFrame.tileMin(tz) + DungeonFrame.TILE_SIZE

    /** What stands in slot ([axis], [tx], [tz]), from its gap's columns. */
    fun read(axis: Char, tx: Int, tz: Int, columns: Columns): Link = read(axis, tx, tz, columns, null)

    /** What stands in slot ([axis], [tx], [tz]), distinguishing open vs sealed doorways when [doors] is supplied. */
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

    /** [read] of slot number [i]. */
    fun read(i: Int, columns: Columns): Link = read(i, columns, null)

    /** [read] of slot number [i] with optional [doors] check. */
    fun read(i: Int, columns: Columns, doors: DoorBlocks?): Link =
        if (i < E_COUNT) read('E', i % (DungeonFrame.TILES - 1), i / (DungeonFrame.TILES - 1), columns, doors)
        else read('S', (i - E_COUNT) % DungeonFrame.TILES, (i - E_COUNT) / DungeonFrame.TILES, columns, doors)
}
