package com.engineerclient.cleargallery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ClearRulesTest {
    private val base = RunFacts(
        floor = 7, master = false, required = 1f,
        totalSecrets = 50, secrets = 50,
        totalRooms = 30, roomsDone = 28, bloodDone = false,
        deaths = 0, crypts = 5, mimic = true, prince = true, paul = false,
        puzzlesLeft = emptyList(), trapLeft = false,
        reachedBoss = false, players = 1, wholeRun = true,
    )

    private fun needed(f: RunFacts = base) = assertNotNull(ClearRules.needed(f))

    @Test fun fullClearCounts() {
        assertTrue(ClearRules.isClear(base))
        assertEquals(emptyList(), ClearRules.skipped(base))
    }

    @Test fun withinThree() {
        assertTrue(ClearRules.isClear(base.copy(secrets = needed() - 3)))
        assertFalse(ClearRules.isClear(base.copy(secrets = needed() - 4)))
    }

    @Test fun skippedPuzzlesCostNothing() {
        val f = base.copy(puzzlesLeft = listOf("Quiz", "Water Board"), roomsDone = 26, secrets = needed() - 3)
        assertTrue(ClearRules.isClear(f))
        assertEquals(needed(), needed(f))
        assertEquals(listOf("Quiz", "Water Board"), ClearRules.skipped(f).take(2))
    }

    @Test fun trapCostsNothing() {
        val f = base.copy(trapLeft = true, roomsDone = 27)
        assertTrue(ClearRules.isClear(f))
        assertEquals(needed(), needed(f))
        assertTrue("Trap" in ClearRules.skipped(f))
    }

    @Test fun bossNeverClear() = assertFalse(ClearRules.isClear(base.copy(reachedBoss = true)))

    @Test fun fourPlayers() = assertFalse(ClearRules.isClear(base.copy(players = 4)))

    @Test fun rejoined() = assertFalse(ClearRules.isClear(base.copy(wholeRun = false)))

    @Test fun noPlayersNeverClear() = assertFalse(ClearRules.isClear(base.copy(players = 0)))

    @Test fun unscanned() {
        assertFalse(ClearRules.isClear(base.copy(totalSecrets = 0, secrets = 0)))
        assertFalse(ClearRules.isClear(base.copy(totalRooms = 0, roomsDone = 0)))
    }

    @Test fun paulLowersNeeded() = assertTrue(needed(base.copy(paul = true)) < needed())

    @Test fun bonusAssumed() {
        val f = base.copy(crypts = 0, mimic = false, prince = false)
        assertEquals(needed(), needed(f))
        assertEquals(listOf("Crypts", "Mimic", "Prince"), ClearRules.skipped(f))
    }

    @Test fun noMimicBelowF6() {
        val f5 = base.copy(floor = 5, required = 0.7f, mimic = false)
        assertFalse("Mimic" in ClearRules.skipped(f5))
        assertEquals(needed(f5.copy(mimic = true)), needed(f5))
    }

    @Test fun secretsShort() {
        assertEquals("2 secrets", ClearRules.skipped(base.copy(secrets = needed() - 2)).last())
        assertEquals("1 secret", ClearRules.skipped(base.copy(secrets = needed() - 1)).last())
    }

    // roomsDone is the tab's completed rooms: blood and the boss room come on top, as the run would have them at the boss door.
    @Test fun fullRoomsGiveFullScore() = assertEquals(308, ClearRules.score(base, 50))

    @Test fun oneRoomLeftCosts() = assertTrue(ClearRules.score(base.copy(roomsDone = 27), 50) < 308)

    @Test fun deathsRaiseNeeded() = assertTrue(needed(base.copy(deaths = 3)) > needed())
}
