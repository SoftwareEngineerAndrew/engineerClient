package com.engineerclient.dungeon

import com.google.gson.JsonParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class IceFillRoutesTest {
    private val json = JsonParser.parseString(File("src/resources/assets/engineerclient/puzzles/ice-fill-floors.json").readText()).asJsonObject
    private val exits = intArrayOf(10, 17, 26)

    private fun cells(route: com.google.gson.JsonArray): List<Pair<Int, Int>> {
        val pts = route.map { it.asJsonObject.let { o -> o["x"].asInt to o["z"].asInt } }
        val out = arrayListOf(pts[0])
        for ((a, b) in pts.zipWithNext()) {
            assertTrue(a.first == b.first || a.second == b.second, "diagonal $a $b")
            var c = a
            while (c != b) {
                c = (c.first + Integer.signum(b.first - c.first)) to (c.second + Integer.signum(b.second - c.second))
                out += c
            }
        }
        return out
    }

    @Test fun warpRoutesCoverTheSameBoards() {
        for (f in 0..2) {
            val easy = json["easy"].asJsonArray[f].asJsonArray
            val warp = json["warp"].asJsonArray[f].asJsonArray
            assertEquals(easy.size(), warp.size())
            for (b in 0 until easy.size()) {
                val w = cells(warp[b].asJsonArray)
                assertEquals(w.size, w.toSet().size, "floor $f board $b visits a cell twice")
                assertEquals(cells(easy[b].asJsonArray).toSet(), w.toSet(), "floor $f board $b")
                assertEquals(15 to exits[f], w.last())
                assertTrue(warp[b].asJsonArray.all { it.asJsonObject["y"].asInt == 70 + f })
            }
        }
    }
}
