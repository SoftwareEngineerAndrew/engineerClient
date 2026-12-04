package com.engineerclient.terminals

import com.engineerclient.terminals.sim.MelodySim
import com.engineerclient.terminals.sim.NumbersSim
import com.engineerclient.terminals.sim.RubixSim
import com.engineerclient.terminals.sim.SelectAllSim
import com.engineerclient.terminals.sim.StartsWithSim
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.hypot
import kotlin.random.Random

class SimWorstRngTest {

    @Test
    fun rubixWorstColorIndicesAlwaysRequiresMaximumTenClicks() {
        val rng = Random(42)
        repeat(10) {
            val indices = RubixSim.worstColorIndices(rng)
            assertEquals(9, indices.size)
            assertTrue(indices.all { it in 0..4 })
            val minClicks = (0..4).minOf { target ->
                indices.sumOf { cur ->
                    val fwd = (target - cur + 5) % 5
                    minOf(fwd, 5 - fwd)
                }
            }
            assertEquals(10, minClicks)
        }
    }

    @Test
    fun numbersWorstOrderProducesHighTravelPathForAllMirrors() {
        for (fx in listOf(false, true)) {
            for (fy in listOf(false, true)) {
                val board = NumbersSim.worstOrder(flipX = fx, flipY = fy)
                assertEquals((1..10).toSet(), board.toSet())
                val pos = HashMap<Int, Pair<Int, Int>>()
                for (i in board.indices) pos[board[i]] = (i / 5) to (i % 5)
                var dist = 0.0
                for (n in 1..9) {
                    val (r1, c1) = pos.getValue(n)
                    val (r2, c2) = pos.getValue(n + 1)
                    dist += hypot((c2 - c1).toDouble(), (r2 - r1).toDouble())
                }
                assertTrue(dist > 23.0, "Expected high travel distance for flipX=$fx flipY=$fy, got $dist")
            }
        }
    }

    @Test
    fun melodyWorstTargetMaximizesBounceStepsAndNeverRepeatsCurrentColumn() {
        for (at in 1..5) {
            for (dir in listOf(-1, 1)) {
                val target = MelodySim.worstTarget(at, dir)
                assertTrue(target in 1..5)
                assertNotEquals(at, target)
            }
        }
        assertEquals(5, MelodySim.worstTarget(at = 1, heading = 1))
        assertEquals(1, MelodySim.worstTarget(at = 5, heading = -1))
        // From col 2 moving right (+1): 2->3->4->5->4->3->2->1 takes 7 steps (longest possible)!
        assertEquals(1, MelodySim.worstTarget(at = 2, heading = 1))
    }

    @Test
    fun selectAllAndStartsWithUseRealisticHypixelWorstCaseCounts() {
        val selectSlots = SelectAllSim.worstSelectSlots()
        assertEquals(6, selectSlots.size)
        assertTrue(selectSlots.all { it / 9 in 1..4 && it % 9 in 1..7 })

        val startsSlots = StartsWithSim.worstStartsSlots()
        assertEquals(12, startsSlots.size)
        assertTrue(startsSlots.all { it / 9 in 1..3 && it % 9 in 1..7 })
    }
}
