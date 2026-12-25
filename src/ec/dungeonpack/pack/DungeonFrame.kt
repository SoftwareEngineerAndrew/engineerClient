package com.engineerclient.dungeonpack.pack

// Hypixel real coords (ADM scanner works unmodified). 6x6 grid from x,z=-200, pitch 32; room 31 blocks, 1-block gap column
// between tiles = doors. +x east, +z south, y absolute. Pure. Boss arena at positive coords.
object DungeonFrame {
    const val ORIGIN = -200
    const val PITCH = 32
    // 32nd column = door gap.
    const val TILE_SIZE = 31
    const val TILES = 6
    const val TILE_COUNT = TILES * TILES // 36 units, FORMAT-runstate 6.3

    const val DUNGEON_MAX = ORIGIN + PITCH * (TILES - 1) + TILE_SIZE - 1 // -10

    // Doors 3w x 4h (69..72, frame top 73) x 3 deep (FORMAT-layouts 2). Verified on lossless captures
    // (dungeon-recorder-data-2026-10-16, 18 doors / 3 runs): every door opening changes exactly y 69..72, along 14..16,
    // across offsets {30, 31, 0}; y 73 (lintel) and along 13/17 (pillars) never change. Opening = door block -> barrier,
    // then barrier -> air ~13-15 ticks later (barrier is invisible and not solid-render, so the first step already reads open).
    const val DOOR_Y_MIN = 69
    const val DOOR_Y_MAX = 72
    // Lintel block row = exclusive top face of the opening in world coordinates.
    const val DOOR_TOP_EXCLUSIVE = DOOR_Y_MAX + 1
    // Door blocks along the wall, offset from the tile's min corner (centre = tileCentre offset 15; pillars at 13 and 17).
    const val DOOR_ALONG_MIN = 14
    const val DOOR_ALONG_MAX = 16
    // Early-out band for door/wall block changes: the grid plus the gap column on either side
    // (ORIGIN - 1 .. DUNGEON_MAX + 1 = -201..-9); slots outside 0..TILES-1 are rejected by Links.index anyway.
    const val DOOR_BAND_MIN = ORIGIN - 1
    const val DOOR_BAND_MAX = DUNGEON_MAX + 1

    // Across-wall offset (floorMod(c - ORIGIN, PITCH)) of a door block: last column of a tile, the gap column, first column of the next.
    fun isDoorAcross(offset: Int): Boolean = offset == TILE_SIZE - 1 || offset == TILE_SIZE || offset == 0

    fun inDoorBand(c: Int): Boolean = c in DOOR_BAND_MIN..DOOR_BAND_MAX

    fun tileMin(t: Int): Int = ORIGIN + PITCH * t

    // -185 + 32t; column ADM hashes to name a room.
    fun tileCentre(t: Int): Int = tileMin(t) + 15

    // null outside grid or in gap column (door).
    fun roomTileIndexOrNull(v: Double): Int? {
        val b = Math.floor(v).toInt()
        val t = Math.floorDiv(b - ORIGIN, PITCH)
        if (t !in 0 until TILES) return null
        return if (b - tileMin(t) <= TILE_SIZE - 1) t else null
    }

    fun tileOf(x: Double, z: Double): Tile? {
        val tx = roomTileIndexOrNull(x) ?: return null
        val tz = roomTileIndexOrNull(z) ?: return null
        return Tile(tx, tz)
    }

    // 'E' joins (tx,tz)-(tx+1,tz) at (-169+32tx, -185+32tz); 'S' joins (tx,tz)-(tx,tz+1) at (-185+32tx, -169+32tz). 60 slots (FORMAT-layouts 2).
    fun doorSpot(axis: Char, tx: Int, tz: Int): Pair<Int, Int> = when (axis) {
        'E' -> (ORIGIN + 31 + PITCH * tx) to (tileCentre(tz))
        'S' -> tileCentre(tx) to (ORIGIN + 31 + PITCH * tz)
        else -> throw IllegalArgumentException("door axis must be E or S, not '$axis'")
    }

    fun slotTiles(axis: Char, tx: Int, tz: Int): Pair<Tile, Tile> = when (axis) {
        'E' -> Tile(tx, tz) to Tile(tx + 1, tz)
        'S' -> Tile(tx, tz) to Tile(tx, tz + 1)
        else -> throw IllegalArgumentException("door axis must be E or S, not '$axis'")
    }

    fun isSlot(axis: Char, tx: Int, tz: Int): Boolean = when (axis) {
        'E' -> tx in 0..TILES - 2 && tz in 0 until TILES
        'S' -> tx in 0 until TILES && tz in 0..TILES - 2
        else -> false
    }
}
