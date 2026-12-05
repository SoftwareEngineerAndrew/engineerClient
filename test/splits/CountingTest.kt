package com.engineerclient.splits

import com.engineerclient.dungeon.F7Boss
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A split's HUD is redrawn 60 times a second while it counts and left alone after, so it has to stop where the time does. */
class CountingTest {
    private val labels = listOf(SplitTracker.OPEN, SplitTracker.BLOOD, SplitTracker.STORM, SplitTracker.TERMS)

    @Test fun onlyTheRunningSplitCounts() {
        val t = SplitTracker()
        var tick = 0
        fun say(msg: String): List<String> {
            tick += 100
            t.onChat(msg, Stamp(tick * 50L, tick))
            for (l in labels) assertEquals(t.split(l)?.let { it.stop == null } == true, t.counting(l), "$l after $msg")
            return labels.filter(t::counting)
        }
        assertEquals(emptyList(), labels.filter(t::counting))
        assertEquals(listOf(SplitTracker.OPEN), say("[NPC] Mort: Here, I found this map when I first entered the dungeon."))
        assertEquals(listOf(SplitTracker.BLOOD), say("[BOSS] The Watcher: Oh.. hello?"))
        assertEquals(listOf(SplitTracker.STORM), say(F7Boss.STORM_START))
        assertEquals(listOf(SplitTracker.TERMS), say(F7Boss.GOLDOR_START))
        assertTrue(t.running)
        assertEquals(emptyList(), say("                             > EXTRA STATS <"))
        assertFalse(t.running)
    }

    @Test fun subSplitsStopWithTheirPhase() {
        val t = SubSplitTracker()
        t.onChat(F7Boss.STORM_START, Stamp(0, 0))
        assertTrue(t.counting(SplitTracker.STORM))
        t.onChat(F7Boss.GOLDOR_START, Stamp(40_000, 800))
        assertFalse(t.counting(SplitTracker.STORM))
        assertTrue(t.counting(SplitTracker.TERMS))
        t.onChat(F7Boss.CORE_OPEN, Stamp(70_000, 1400))
        assertFalse(t.counting(SplitTracker.TERMS))
        assertTrue(t.forSplit(SplitTracker.TERMS).all { it.stop != null })
    }

    @Test fun phaseLinesNeedNoMort() {
        assertEquals(SplitTracker.OPEN, SplitTracker.label(SplitTracker.phaseOf(SplitTracker.MORT)))
        assertEquals(SplitTracker.BLOOD, SplitTracker.label(SplitTracker.phaseOf("[BOSS] The Watcher: Oh.. hello?")))
        assertEquals(SplitTracker.PORTAL, SplitTracker.label(SplitTracker.phaseOf("[BOSS] The Watcher: You have proven yourself. You may pass.")))
        assertEquals(SplitTracker.TERMS, SplitTracker.label(SplitTracker.phaseOf(F7Boss.GOLDOR_START)))
        assertEquals(SplitTracker.GOLDOR, SplitTracker.label(SplitTracker.phaseOf(F7Boss.CORE_OPEN)))
        assertEquals(-1, SplitTracker.phaseOf("hello"))
        assertEquals(null, SplitTracker.label(-1))
    }
}
