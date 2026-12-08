package adm.line

import adm.line.Catalogue.Kind

// The dungeon's map as the log has told it: which room covers each cell, the doors between cells, the puzzles' patterns.
object Dungeon {
    class Room(val kind: Kind, val turn: Int, val cells: IntArray) {
        var patterns: IntArray? = null
            internal set
    }

    val rooms = ArrayList<Room>()
    // i * 6 + j, i east and j south from the cell at -200, -200
    val cells = arrayOfNulls<Room>(36)
    // (i * 6 + j) * 2, then + 1 for the edge east of the cell, + 0 for the one south: a door's stamp, -1 for none
    val doors = IntArray(72) { -1 }
    val floors = arrayOfNulls<IntArray>(72)
    // moves on every change, so what is drawn from the map is redrawn only then
    var changes = 0
        private set

    fun door(edge: Int) = doors[edge].takeIf { it >= 0 }?.let(Catalogue::door)

    internal fun reset() {
        rooms.clear()
        cells.fill(null)
        doors.fill(-1)
        floors.fill(null)
        changes++
    }

    internal fun take(l: Line) {
        when (l) {
            is RoomPlaced -> room(l)
            is RoomPuzzle -> cells[l.cell]?.patterns = l.patterns
            is DoorSeen -> doors[l.edge] = l.stamp
            is DoorFloor -> floors[l.edge] = l.floor
            else -> return
        }
        changes++
    }

    // A room told again (a world sent again) keeps what was known of it.
    private fun room(l: RoomPlaced) {
        val kind = Catalogue.kinds[l.room]
        val turn = l.turn
        val at = kind.cells(l.cell / 6, l.cell % 6, l.tile, turn).filter { it >= 0 }.toIntArray()
        val was = cells[at[0]]
        if (was != null && was.kind === kind && was.turn == turn && was.cells.contentEquals(at)) return
        val r = Room(kind, turn, at)
        for (n in at) cells[n] = r
        rooms.removeAll { o -> o.cells.none { cells[it] === o } }
        rooms += r
    }
}
