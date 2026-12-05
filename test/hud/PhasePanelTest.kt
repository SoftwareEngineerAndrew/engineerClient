package com.engineerclient.hud

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PhasePanelTest {
    private var rule = 0
    private val panel = PhasePanel({ it.length * 6 }, { rule }, { rule = it }).apply { x = 100; y = 50 }

    private fun at(i: Int) = panel.cell(i).let { (cx, cy) -> cx + 2 to cy + 2 }

    @Test fun presetFills() {
        val (x, y) = at(2)
        assertTrue(panel.click(x, y))
        assertEquals(HudPhaseRules.BOSS, rule)
    }

    @Test fun boxFlips() {
        val (x, y) = at(PhasePanel.PRESET_CELLS + HudPhase.S2.ordinal)
        panel.click(x, y)
        assertEquals(HudPhase.S2.bit, rule)
        panel.click(x, y)
        assertEquals(HudPhaseRules.ALWAYS, rule)
    }

    @Test fun alwaysClears() {
        rule = HudPhaseRules.P3
        val (x, y) = at(0)
        panel.click(x, y)
        assertEquals(HudPhaseRules.ALWAYS, rule)
    }

    @Test fun outsideIsNotTaken() {
        assertFalse(panel.click(panel.x - 5, panel.y))
        assertFalse(panel.click(panel.x + panel.width + 1, panel.y + 1))
        assertEquals(0, rule)
    }

    @Test fun insideGapIsTaken() = assertTrue(panel.click(panel.x + 1, panel.y + 1))
}
