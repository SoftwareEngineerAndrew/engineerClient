package com.engineerclient.terminals

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ClickWindowTest {
    private val window = ClickWindow()

    private fun take(tick: Int) { window.sent(tick - 2); window.pling(tick) }

    @Test fun fiveInTenTicks() {
        for (t in 100..104) { assertFalse(window.full(t - 2)); take(t) }
        assertTrue(window.full(105))
        assertTrue(window.full(107))
        assertFalse(window.full(108))
    }

    @Test fun aFrozenServerKeepsItsClicks() {
        repeat(5) { assertFalse(window.full(100)); window.sent(100) }
        assertTrue(window.full(100))
        assertTrue(window.nextRefillProgress(100, 0.99f) < 0.1f)
    }

    @Test fun refusedClicksStopCounting() {
        repeat(5) { window.sent(100) }
        assertTrue(window.full(102))
        assertFalse(window.full(103))
    }

    @Test fun smoothRefillProgressAdvancesAcrossTicksAndSubTicks() {
        assertEquals(1f, window.nextRefillProgress(100, 0f))
        take(100)
        assertEquals(0f, window.nextRefillProgress(98, 0f), 0.001f)
        assertEquals(0.55f, window.nextRefillProgress(103, 0.5f), 0.001f)
        assertEquals(0.99f, window.nextRefillProgress(107, 0.9f), 0.001f)
        assertEquals(1f, window.nextRefillProgress(108, 0f), 0.001f)
    }

    @Test fun blockedCueDecaysOverTime() {
        ClickLimit.noteBlocked(1_000_000_000L)
        assertEquals(1f, ClickLimit.blockedCueStrength(1_000_000_000L), 0.001f)
        assertEquals(0.5f, ClickLimit.blockedCueStrength(1_130_000_000L), 0.001f)
        assertEquals(0f, ClickLimit.blockedCueStrength(1_260_000_000L), 0.001f)
    }
}
