package com.adm.features.impl.dungeon.map

// A puzzle room whose centre-column core matches no known core (the column can cross puzzle blocks that change, seen on
// Ice Fill: ADR 2026-12-13..20, 13 runs where the tab listed Ice Fill and the room stayed nameless) gets no data, so no
// rotation, no RoomEnterEvent and no solver. The tab names every discovered puzzle: if exactly one tab puzzle has no
// identified room and exactly one puzzle room is nameless, they are the same room. Pure, so it is testable headless.
object PuzzleFallback {
    // tab text for both blaze rooms: can't tell Higher from Lower, so never assigned
    const val BLAZE_TAB = "Higher Or Lower"
    private const val UNKNOWN_TAB = "???"

    fun tabName(roomName: String): String = if (roomName == "Higher Blaze" || roomName == "Lower Blaze") BLAZE_TAB else roomName

    // tabPuzzles: tab display names ("???" = not discovered); identified: names of puzzle rooms that have data;
    // namelessRooms: puzzle rooms on the map without data; mapPuzzleRooms: all puzzle rooms on the map (named or not).
    // Returns the room name to assign, or null when not certain.
    fun match(tabPuzzles: Collection<String>, identified: Collection<String>, namelessRooms: Int, mapPuzzleRooms: Int): String? {
        if (namelessRooms != 1) return null
        val named = tabPuzzles.filterTo(HashSet()) { it != UNKNOWN_TAB }
        // tab and map must list the same number of puzzles: a puzzle named in the tab whose room the map has not painted
        // yet (separate packets) would otherwise be pinned on the wrong nameless room
        if (named.size != mapPuzzleRooms) return null
        val known = identified.mapTo(HashSet()) { tabName(it) }
        var candidate: String? = null
        for (name in named) {
            if (name in known) continue
            if (candidate != null) return null
            candidate = name
        }
        return candidate?.takeUnless { it == BLAZE_TAB }
    }

    // One puzzle room as WorldScan sees it: name = identified puzzle (null = nameless), seen = opened on the map.
    // WorldScan identifies closed puzzle rooms whose chunk is loaded; the tab only names opened ones, so only seen rooms
    // are counted against the tab, while every identified room still rules its name out (Neon 4 review, second pass).
    class MapPuzzle(val name: String?, val seen: Boolean)

    fun resolve(tabPuzzles: Collection<String>, rooms: List<MapPuzzle>): String? {
        var nameless = 0
        var seen = 0
        val identified = ArrayList<String>(rooms.size)
        for (room in rooms) {
            if (room.seen) seen++
            val name = room.name
            if (name == null) nameless++ else identified += name
        }
        return match(tabPuzzles, identified, nameless, seen)
    }

    // A match is acted on only when two checks in a row agree on the same name for the same tile, so a one-off
    // tab/map desync can't name a room.
    class Confirm {
        private var lastName: String? = null
        private var lastTile = -1

        fun confirm(name: String?, tile: Int): Boolean {
            val ok = name != null && name == lastName && tile == lastTile
            lastName = name
            lastTile = tile
            return ok
        }

        fun reset() {
            lastName = null
            lastTile = -1
        }
    }
}
