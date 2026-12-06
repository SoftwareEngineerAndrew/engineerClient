package com.engineerclient.waterboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReplanTest {
    // A 1000ms job outran a 6t lead: new plans arrived with their first flips already due (swap loop at low Reaction Time).
    @Test fun newFlipsStartAfterReactionPlusPlanningTime() {
        assertEquals(6 + 20, Replan.ahead(6, 1000, untouched = false))
        assertEquals(11 + 7, Replan.ahead(11, 350, untouched = false))
    }

    @Test fun heldPrePressPlanIgnoresPlanningTime() = assertEquals(6, Replan.ahead(6, 2500, untouched = true))

    @Test fun solvingPlanIsKeptEvenWhenAFasterOneIsFound() {
        assertTrue(Replan.keep(Plan(listOf(Flip(10, 0)), solvedAt = 300, cost = 300.0)))
    }

    @Test fun brokenOrEmptyPlanIsReplaced() {
        assertFalse(Replan.keep(Plan(listOf(Flip(10, 0)), solvedAt = WaterSim.NONE, cost = 1e9)))
        assertFalse(Replan.keep(null))
    }
}
