package com.engineerclient.hud

import com.mojang.blaze3d.platform.InputConstants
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

    private val a = Any()
    private val b = Any()

    @Test fun rightClickOnItsHudCloses() = assertEquals(PhasePanel.Action.Close, PhasePanel.action(a, false, a, right = true))
    @Test fun rightClickOnPanelCloses() = assertEquals(PhasePanel.Action.Close, PhasePanel.action(a, true, null, right = true))
    @Test fun rightClickOnAnotherHudMoves() = assertEquals(PhasePanel.Action.Open, PhasePanel.action(a, false, b, right = true))
    @Test fun rightClickOnHudOpens() = assertEquals(PhasePanel.Action.Open, PhasePanel.action(null, false, a, right = true))
    @Test fun rightClickOnNothing() = assertEquals(PhasePanel.Action.Close, PhasePanel.action(a, false, null, right = true))
    @Test fun leftClickOnPanel() = assertEquals(PhasePanel.Action.Panel, PhasePanel.action(a, true, null, right = false))
    @Test fun leftClickOutsideOnlyCloses() = assertEquals(PhasePanel.Action.Close, PhasePanel.action(a, false, b, right = false))
    @Test fun leftClickWithoutPanel() = assertEquals(PhasePanel.Action.Pass, PhasePanel.action(null, false, b, right = false))
    @Test fun followsItsHud() {
        val p = PhasePanel({ it.length * 6 }, { 0 }, {})
        p.place(10, 20, 30, 400, 300)
        assertEquals(10 + 30 + 2, p.x)
        assertEquals(20, p.y)
        p.place(390, 290, 10, 400, 300)
        assertTrue(p.x + p.width <= 400 && p.x < 390)
        assertTrue(p.y + p.height <= 300)
    }

    @Test fun tabCloses() = assertTrue(PhasePanel.closesOn(InputConstants.KEY_TAB, ctrl = false))
    @Test fun ctrlTCloses() = assertTrue(PhasePanel.closesOn(InputConstants.KEY_T, ctrl = true))
    @Test fun plainTStays() = assertFalse(PhasePanel.closesOn(InputConstants.KEY_T, ctrl = false))
    @Test fun arrowsStay() = assertFalse(PhasePanel.closesOn(InputConstants.KEY_LEFT, ctrl = false))
}
