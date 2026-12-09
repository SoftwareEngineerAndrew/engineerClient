package com.engineerclient.cleargallery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RoomHeatTest {
    // count: secrets the room shows each tick
    private fun HeatRecorder.stay(room: String?, ticks: Int, count: (Int) -> Int?, x: Double = 0.0) {
        for (t in 0 until ticks) tick(room, count(t), x, 0.0)
    }

    @Test fun timeAddsUpOverVisits() {
        val r = HeatRecorder()
        r.stay("A", 100, { 0 })
        r.stay("B", 40, { 0 })
        r.stay("A", 60, { 0 })
        val a = r.result().first { it.name == "A" }
        assertEquals(160, a.ticks)
        assertEquals(2, a.visits)
    }

    @Test fun lastTwoRunsFromYourThirdToLastSecretToYourLast() {
        val r = HeatRecorder()
        // 5 found (of more, rest skipped): at room ticks 10, 20, 50, 70, 130
        val at = intArrayOf(10, 20, 50, 70, 130)
        r.stay("A", 200, { t -> at.count { it <= t } })
        val a = r.result().single()
        assertEquals(5, a.found)
        assertEquals(130 - 50, a.lastTwoTicks)
        assertTrue(a.path.isNotEmpty())
        assertEquals((80 / HeatRecorder.SAMPLE) + 1, a.path.size)
    }

    @Test fun timeAwayFromTheRoomDoesNotCount() {
        val r = HeatRecorder()
        r.stay("A", 30, { t -> if (t >= 10) 3 else 2 })   // baseline 2 -> one find
        r.stay("A", 0, { 0 })
        r.stay("B", 500, { 0 })
        // back: two more finds, 20 room ticks apart
        r.stay("A", 40, { t -> if (t >= 20) 5 else if (t >= 0) 4 else 3 })
        val a = r.result().first { it.name == "A" }
        // finds at room ticks 10, 30, 50 -> 40, the 500 ticks in B not included
        assertEquals(40, a.lastTwoTicks)
    }

    @Test fun twoOrFewerFoundHasNoWindow() {
        val r = HeatRecorder()
        r.stay("A", 100, { t -> if (t > 50) 2 else if (t > 20) 1 else 0 })
        val a = r.result().single()
        assertNull(a.lastTwoTicks)
        assertTrue(a.path.isEmpty())
    }

    @Test fun secretsTheRoomAlreadyHadAreNotYours() {
        val r = HeatRecorder()
        r.stay("A", 50, { t -> if (t > 30) 4 else 3 })
        val a = r.result().single()
        assertEquals(4, a.found)
        assertNull(a.lastTwoTicks)
    }

    private fun clear(size: Int, vararg heat: RoomHeat) = Clear("r$size${heat.size}", "F7", 0, 0, false,
        List(size) { "P$it" }, emptyList(), emptyList(), emptyList(), null, 0, null, heat.toList())

    @Test fun averagesUseOtherSoloClearsOnly() {
        val mine = clear(1, RoomHeat("A", 300, 1, 0, null, emptyList()))
        val others = listOf(
            mine,
            clear(1, RoomHeat("A", 100, 1, 0, null, emptyList())),
            clear(1, RoomHeat("A", 200, 1, 0, null, emptyList())),
            clear(2, RoomHeat("A", 9_000, 1, 0, null, emptyList())),
        )
        assertEquals(150.0, HeatScale.averages(others, mine)["A"])
        assertEquals(HeatScale.Band.SLOW, HeatScale.band(300, 150.0))
        assertEquals(HeatScale.Band.FAST, HeatScale.band(100, 150.0))
        assertEquals(HeatScale.Band.NORMAL, HeatScale.band(160, 150.0))
        assertEquals(HeatScale.Band.NEW, HeatScale.band(160, null))
    }

    @Test fun lingeringIsHottest() {
        val path = listOf(HeatPoint(0, 0), HeatPoint(0, 1), HeatPoint(1, 0), HeatPoint(40, 40))
        val d = HeatScale.dwell(path)
        assertEquals(1f, d[0])
        assertTrue(d[3] < d[0])
    }

    @Test fun heatSurvivesTheFile() {
        val c = clear(1, RoomHeat("Hallway", 412, 2, 5, 80, listOf(HeatPoint(-301, 22), HeatPoint(-300, 23))),
            RoomHeat("Cage", 60, 1, 1, null, emptyList()))
        assertEquals(c, ClearFile.read(ClearFile.write(c)))
    }

    @Test fun clearsWithoutHeatStillRead() {
        val c = clear(2)
        val read = ClearFile.read(ClearFile.write(c))!!
        assertTrue(read.heat.isEmpty())
        assertEquals(c, read)
    }
}
