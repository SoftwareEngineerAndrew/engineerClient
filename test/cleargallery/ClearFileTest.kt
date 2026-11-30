package com.engineerclient.cleargallery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClearFileTest {
    private val clear = Clear(
        recording = "2026-11-30_12-00-00_F7.jsonl.gz", floor = "F7", startMs = 1_700_000_000_000, timeMs = 192_000, paul = true,
        players = listOf("Me", "Mate"), skipped = listOf("Quiz", "Trap"),
        rooms = listOf(
            SavedRoom("Hallway", "NORMAL", "TwoByOne", "NORTH", "GREEN", listOf(listOf(0, 0), listOf(1, 0)), 1051405699),
            SavedRoom("", "ENTRANCE", "OneByOne", "", "WHITE", listOf(listOf(2, 0)), null),
        ),
        doors = listOf(SavedDoor(2, 0, "Vertical", "Normal", -1)),
        lobby = "m12AB", gameTime = 123_456, viewer = "abc123",
    )

    @Test fun roundTrip() = assertEquals(clear, ClearFile.read(ClearFile.write(clear)))

    @Test fun missingViewer() {
        val c = clear.copy(viewer = null, lobby = null)
        assertEquals(c, ClearFile.read(ClearFile.write(c)))
    }

    @Test fun malformedIsNull() {
        assertNull(ClearFile.read("{"))
        assertNull(ClearFile.read("[]"))
        assertNull(ClearFile.read("{\"v\":1}"))
    }

    @Test fun versioned() {
        val text = ClearFile.write(clear)
        assertTrue("\"v\":1" in text)
        assertNull(ClearFile.read(text.replace("\"v\":1", "\"v\":2")))
    }

    @Test fun badTilesIsNull() {
        val text = ClearFile.write(clear).replace("[[2,0]]", "[[2]]")
        assertTrue("[[2]]" in text)
        assertNull(ClearFile.read(text))
    }

    @Test fun size() = assertEquals(2, clear.size)
}
