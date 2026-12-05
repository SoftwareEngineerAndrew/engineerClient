package com.engineerclient.storm

import kotlin.test.Test
import kotlin.test.assertEquals

class StormStepFixTest {
    // check grid origin 999 -> crush 1 (s+659) at 1659, 33.00 on the timer
    private val start = 999

    @Test fun onTimeStaysPut() = assertEquals(0, StormCrush.stepFix(start + 600, start))
    @Test fun lineATickLateMovesStartBack() = assertEquals(-1, StormCrush.stepFix(start + 599, start))
    @Test fun lineATickEarlyMovesStartOn() = assertEquals(1, StormCrush.stepFix(start + 601, start))
    @Test fun twoOffIsAmbiguous() = assertEquals(0, StormCrush.stepFix(start + 602, start))

    @Test fun snappedStartPutsCrushOnTheCheck() {
        val late = start + 1
        val fixed = late + StormCrush.stepFix(start + 640, late)
        assertEquals(start + 660, fixed + 660)
        assertEquals(true, StormCrush.isCheck(start + 660 - fixed))
    }
}
