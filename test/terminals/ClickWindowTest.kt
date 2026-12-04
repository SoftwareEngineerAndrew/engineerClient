package com.engineerclient.terminals

import kotlin.test.Test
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
    }

    @Test fun refusedClicksStopCounting() {
        repeat(5) { window.sent(100) }
        assertTrue(window.full(102))
        assertFalse(window.full(103))
    }
}
