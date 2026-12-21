package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.map.PuzzleFallback
import com.adm.utils.skyblock.dungeon.Puzzle
import com.google.gson.JsonParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// ADR 2026-12-19_14-13-29: tab listed Ice Fill, the Ice Fill room's core matched nothing, so it stayed nameless and the solver never ran.
class PuzzleFallbackTest {
    @Test
    fun theOnlyUnmatchedTabPuzzleNamesTheOnlyNamelessRoom() {
        val tab = listOf("Higher Or Lower", "Three Weirdos", "Water Board", "Ice Fill")
        val identified = listOf("Higher Blaze", "Three Weirdos", "Water Board")
        assertEquals("Ice Fill", PuzzleFallback.match(tab, identified, namelessRooms = 1, mapPuzzleRooms = 4))
    }

    @Test
    fun ambiguousOrBlazeCasesAreLeftAlone() {
        // two unmatched tab names for one nameless room
        assertNull(PuzzleFallback.match(listOf("Ice Fill", "Boulder"), emptyList(), 1, 2))
        // two nameless rooms
        assertNull(PuzzleFallback.match(listOf("Ice Fill", "Boulder"), emptyList(), 2, 2))
        // nothing nameless
        assertNull(PuzzleFallback.match(listOf("Ice Fill"), emptyList(), 0, 1))
        // blaze: higher or lower can't be told from the tab
        assertNull(PuzzleFallback.match(listOf("Higher Or Lower", "Ice Fill"), listOf("Ice Fill"), 1, 2))
        // undiscovered tab entry is no candidate
        assertNull(PuzzleFallback.match(listOf("???", "Ice Fill"), listOf("Ice Fill"), 1, 1))
        // duplicate tab name still one candidate
        assertEquals("Ice Fill", PuzzleFallback.match(listOf("Ice Fill", "Ice Fill", "???"), emptyList(), 1, 1))
    }

    @Test
    fun tabAheadOfTheMapNamesNothing() {
        // Neon 4 review: room A (core unknown) is on the map, still ??? in the tab; Boulder is already named in the tab
        // but its room is not painted yet. Map holds 1 puzzle room, tab names 1, but A is not Boulder: the counts agree,
        // so this case is left to the two-check confirmation and the revoke tripwire. Here the map is one room short.
        assertNull(PuzzleFallback.match(listOf("Boulder", "Ice Fill"), emptyList(), 1, 1))
    }

    @Test
    fun closedPuzzlesLoadedByWorldScanDoNotBlockTheMatch() {
        // Neon 4 second pass: the other puzzles' chunks are loaded and identified while still closed; the tab names
        // only the opened Ice Fill, so they must not count against the tab, or nothing would ever be named.
        val rooms = listOf(
            PuzzleFallback.MapPuzzle(null, seen = true),
            PuzzleFallback.MapPuzzle("Water Board", seen = false),
            PuzzleFallback.MapPuzzle("Three Weirdos", seen = false),
            PuzzleFallback.MapPuzzle("Boulder", seen = false),
        )
        assertEquals("Ice Fill", PuzzleFallback.resolve(listOf("Ice Fill"), rooms))
    }

    @Test
    fun aClosedButIdentifiedPuzzleIsNeverGivenAway() {
        // Boulder is identified (closed) and already named in the tab, the nameless opened room is still ??? there:
        // Boulder is ruled out because a room already has it, so nothing is named.
        val rooms = listOf(PuzzleFallback.MapPuzzle(null, seen = true), PuzzleFallback.MapPuzzle("Boulder", seen = false))
        assertNull(PuzzleFallback.resolve(listOf("Boulder", "???"), rooms))
    }

    @Test
    fun aMatchCountsOnlyOnTwoAgreeingChecks() {
        val c = PuzzleFallback.Confirm()
        assertFalse(c.confirm("Ice Fill", 7))
        assertTrue(c.confirm("Ice Fill", 7))
        assertFalse(c.confirm("Boulder", 7))
        assertFalse(c.confirm("Boulder", 8))
        assertFalse(c.confirm(null, 8))
        assertFalse(c.confirm(null, 8))
        c.reset()
        assertFalse(c.confirm("Boulder", 8))
    }

    @Test
    fun everyPuzzleRoomMatchesATabName() {
        val rooms = JsonParser.parseString(File("src/resources/assets/engineerclient/rooms.json").readText()).asJsonArray
        val roomNames = rooms.map { it.asJsonObject }.filter { it["type"].asString == "PUZZLE" }.map { it["name"].asString }
        val tabNames = Puzzle.entries.filter { it != Puzzle.UNKNOWN }.map { it.displayName }.toSet()
        for (name in roomNames) assertTrue(PuzzleFallback.tabName(name) in tabNames, "rooms.json puzzle '$name' has no tab name")
        for (tab in tabNames) assertTrue(roomNames.any { PuzzleFallback.tabName(it) == tab }, "tab puzzle '$tab' has no room in rooms.json")
        assertEquals(roomNames.size, roomNames.toSet().size, "duplicate puzzle names in rooms.json")
    }
}
