package com.engineerclient.dungeon

import com.engineerclient.dungeon.WitherDeaths.Boss
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BossDeadTest {
    @Test fun eachBossOnceOnItsKillSignal() {
        val d = WitherDeaths()
        assertNull(d.line(F7Boss.MAXOR_START))
        assertNull(d.health(boss = true, hp = 988.9f))
        assertEquals(Boss.MAXOR, d.health(boss = true, hp = 0f))
        assertNull(d.health(boss = true, hp = 0f))
        assertNull(d.line(F7Boss.STORM_START))
        assertEquals(Boss.STORM, d.stormDeathSound())
        // corpse keeps playing the same sound every ~10t
        assertNull(d.stormDeathSound())
        assertNull(d.line(F7Boss.GOLDOR_START))
        assertEquals(Boss.GOLDOR, d.line(F7Boss.GOLDOR_DEAD))
        assertNull(d.line(F7Boss.GOLDOR_DEAD))
    }

    @Test fun witherbornDeathIsNotMaxor() {
        val d = WitherDeaths()
        d.line(F7Boss.MAXOR_START)
        assertNull(d.health(boss = false, hp = 0f))
        assertEquals(Boss.MAXOR, d.health(boss = true, hp = 0f))
    }

    @Test fun signalsOutsideTheirPhaseAreIgnored() {
        val d = WitherDeaths()
        assertNull(d.health(boss = true, hp = 0f))
        assertNull(d.stormDeathSound())
        d.line(F7Boss.MAXOR_START)
        assertNull(d.stormDeathSound())
        d.line(F7Boss.STORM_START)
        // Storm's body hits 0 health at the end of his fall
        assertNull(d.health(boss = true, hp = 0f))
        assertNull(d.line(F7Boss.GOLDOR_DEAD))
        d.reset()
        d.line(F7Boss.GOLDOR_START)
        d.reset()
        assertNull(d.line(F7Boss.GOLDOR_DEAD))
    }
}
