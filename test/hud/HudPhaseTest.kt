package com.engineerclient.hud

import com.engineerclient.splits.SplitTracker
import com.google.gson.JsonArray
import com.google.gson.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HudPhaseTest {
    private fun p(split: String?, section: Int? = null, inDungeon: Boolean = true, inBoss: Boolean = false, f7: Boolean = true, m7: Boolean = false, sim: Boolean = false) =
        HudPhaseRules.possible(split, section, inDungeon, inBoss, f7, m7, sim)

    @Test fun outsideIsNothing() = assertEquals(0, p(null, inDungeon = false))
    @Test fun preRunIsClear() = assertEquals(HudPhase.Clear.bit, p(null))
    @Test fun portalIsBlood() = assertEquals(HudPhase.Blood.bit, p(SplitTracker.PORTAL))
    @Test fun sectionWins() = assertEquals(HudPhase.S2.bit, p(SplitTracker.TERMS, section = 2, inBoss = true))
    @Test fun goldorBeatsStaleSection() = assertEquals(HudPhase.Goldor.bit, p(SplitTracker.GOLDOR, section = 4, inBoss = true))
    @Test fun rejoinSectionIsWholeP3() = assertEquals(HudPhaseRules.P3, p(null, section = 1, inBoss = true))
    @Test fun rejoinAfterStormLine() = assertEquals(HudPhaseRules.P3, p(SplitTracker.STORM, section = 1, inBoss = true))
    @Test fun simSection() = assertEquals(HudPhase.S3.bit, p(null, section = 3, inDungeon = false, sim = true))
    @Test fun otherFloorBoss() = assertEquals(HudPhase.Other.bit, p(SplitTracker.PORTAL, inBoss = true, f7 = false))
    @Test fun afterEndKeepsLastPhase() = assertEquals(HudPhase.Necron.bit, p(SplitTracker.NECRON, inBoss = true))
    @Test fun noPhaseHidesRuled() = assertFalse(HudPhaseRules.shows(HudPhaseRules.CLEAR, 0))
    @Test fun alwaysNeverReadsPhase() = assertTrue(HudPhaseRules.visible(0) { error("read") })

    @Test fun unknownSectionShowsOnlyWholeP3() {
        val now = p(SplitTracker.TERMS, inBoss = true)
        assertTrue(HudPhaseRules.shows(HudPhaseRules.P3, now))
        assertFalse(HudPhaseRules.shows(HudPhase.S2.bit, now))
    }

    @Test fun bossBeforeMaxorLine() {
        val now = p(SplitTracker.PORTAL, inBoss = true)
        assertTrue(HudPhaseRules.shows(HudPhaseRules.BOSS, now))
        assertFalse(HudPhaseRules.shows(HudPhase.Maxor.bit, now))
        assertEquals(0, now and HudPhase.Dragons.bit)
        assertNotEquals(0, p(SplitTracker.PORTAL, inBoss = true, m7 = true) and HudPhase.Dragons.bit)
    }

    @Test fun emptyIsAlways() {
        assertNull(HudPhaseRules.write(0))
        assertEquals(0, HudPhaseRules.read(null))
    }

    @Test fun roundTrip() {
        val r = HudPhase.S2.bit or HudPhase.Goldor.bit
        assertEquals(r, HudPhaseRules.read(HudPhaseRules.write(r)))
    }

    @Test fun badJsonIsIgnored() {
        assertEquals(0, HudPhaseRules.read(JsonPrimitive("x")))
        assertEquals(HudPhase.Storm.bit, HudPhaseRules.read(JsonArray().apply { add("Storm"); add("Nope"); add(3) }))
    }

    @Test fun alwaysTakesTheOldPath() {
        for (possible in 0 until (1 shl HudPhase.entries.size)) assertEquals(HudPhaseRules.ALWAYS_PATH, HudPhaseRules.gate(HudPhaseRules.ALWAYS, possible))
    }

    @Test fun gateShownAndHidden() {
        assertEquals(HudPhaseRules.SHOWN, HudPhaseRules.gate(HudPhaseRules.P3, HudPhase.S2.bit))
        assertEquals(HudPhaseRules.HIDDEN, HudPhaseRules.gate(HudPhaseRules.P3, HudPhase.Maxor.bit))
    }

    @Test fun withinMatchesPanel() {
        assertTrue(HudPhaseRules.within(HudPhaseRules.CLEAR, HudPhaseRules.CLEAR))
        assertTrue(HudPhaseRules.within(HudPhase.Clear.bit, HudPhaseRules.CLEAR))
        assertFalse(HudPhaseRules.within(HudPhaseRules.ALWAYS, HudPhaseRules.CLEAR))
        assertFalse(HudPhaseRules.within(HudPhaseRules.CLEAR or HudPhase.Maxor.bit, HudPhaseRules.CLEAR))
        assertTrue(HudPhaseRules.within(HudPhaseRules.P3, HudPhaseRules.BOSS))
        assertFalse(HudPhaseRules.within(HudPhaseRules.CLEAR, HudPhaseRules.BOSS))
    }
}
