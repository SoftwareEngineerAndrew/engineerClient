package com.engineerclient.terminals

import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.terminals.roles.MelodyStack.Found
import com.engineerclient.terminals.roles.RoleSets
import com.engineerclient.terminals.roles.StackTracker
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StackTrackerTest {
    private val heal = RoleSets.PF.role(DungeonClass.HEALER, 2)
    private val doneSet = HashSet<Int>()
    private val done = StackTracker.Done { it in doneSet }
    private val t = StackTracker()

    private fun tick(found: Found?, mine: com.engineerclient.terminals.roles.SectionRole? = heal, repeat: Int = 0, sec: Int = 2) =
        t.tick(sec, if (t.needsFind(sec)) found else null, mine, done, repeat)

    @Test fun firesOnce() {
        assertEquals("3", tick(Found(5, true)))
        repeat(50) { assertNull(tick(Found(5, true))) }
    }

    @Test fun onceEvenIfMelodyMoves() {
        assertEquals("3", tick(Found(5, false)))
        assertNull(tick(Found(4, true)))
    }

    @Test fun repeats() {
        assertEquals("3", tick(Found(5, true), repeat = 4))
        val fired = (1..8).count { tick(null, repeat = 4) != null }
        assertEquals(2, fired)
    }

    @Test fun stopsWhenTargetDone() {
        tick(Found(5, true), repeat = 1)
        doneSet += 3
        repeat(5) { assertNull(tick(null, repeat = 1)) }
        assertFalse(t.up)
    }

    @Test fun stopsWhenMelodyDone() {
        tick(Found(5, true), repeat = 1)
        doneSet += 5
        assertNull(tick(null, repeat = 1))
        assertFalse(t.up)
    }

    @Test fun waitsForClass() {
        assertNull(tick(Found(5, true), mine = null))
        assertEquals("3", tick(null))
    }

    @Test fun noRuleKeepsLooking() {
        assertNull(tick(Found(3, false)))
        assertTrue(t.needsFind(2))
        assertEquals("rl", tick(Found(4, true)))
    }

    @Test fun strongStopsLooking() {
        tick(Found(1, true))
        assertFalse(t.needsFind(2))
    }

    @Test fun newSectionAlertsAgain() {
        assertEquals("3", tick(Found(5, true)))
        assertTrue(t.needsFind(3))
        assertEquals("bl", tick(Found(4, true), mine = RoleSets.PF.role(DungeonClass.TANK, 3), sec = 3))
    }

    @Test fun offP3Resets() {
        tick(Found(5, true))
        assertNull(tick(null, sec = 0))
        assertEquals("3", tick(Found(5, true)))
    }

    @Test fun doneMelodyIgnored() {
        doneSet += 5
        assertNull(tick(Found(5, true)))
    }
}
