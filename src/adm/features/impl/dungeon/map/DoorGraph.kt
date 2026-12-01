package com.adm.features.impl.dungeon.map

import com.adm.features.impl.dungeon.map.tile.DungeonRoom

/** Which rooms the doors on the map join, rebuilt only when the doors or rooms on the map change. */
object DoorGraph {
    var version = 0
        private set
    private var print = 0L
    private var links = HashMap<DungeonRoom, MutableSet<DungeonRoom>>()

    fun roomAt(tile: Int): DungeonRoom? = DungeonScan.tiles.getOrNull(tile)?.room

    /** Each room's neighbours through a door, never itself. */
    fun links(): Map<DungeonRoom, Set<DungeonRoom>> {
        val now = fingerprint()
        if (now != print) {
            print = now
            version++
            val next = HashMap<DungeonRoom, MutableSet<DungeonRoom>>()
            for (d in DungeonScan.doors.values) {
                val a = roomAt(d.originTileIndex) ?: continue
                val b = roomAt(d.destinationTileIndex) ?: continue
                if (a === b) continue
                next.getOrPut(a) { HashSet() } += b
                next.getOrPut(b) { HashSet() } += a
            }
            links = next
        }
        return links
    }

    private fun fingerprint(): Long {
        var h = DungeonScan.doors.size.toLong() * 31 + DungeonScan.rooms.size
        for (d in DungeonScan.doors.values) {
            h = h * 31 + System.identityHashCode(roomAt(d.originTileIndex))
            h = h * 31 + System.identityHashCode(roomAt(d.destinationTileIndex))
            h = h * 31 + d.type.ordinal
        }
        val rooms = DungeonScan.rooms
        for (i in rooms.indices) h = h * 31 + rooms[i].type.ordinal
        return h
    }
}
