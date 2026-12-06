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
        assertEquals(Boss.STORM, d.deathSound())
        // corpse keeps playing the same sound every ~10t
        assertNull(d.deathSound())
        assertNull(d.line(F7Boss.GOLDOR_START))
        assertNull(d.line(F7Boss.CORE_OPEN))
        assertNull(d.goldorBar(0.02f))
        assertEquals(Boss.GOLDOR, d.goldorBar(0.01f))
        assertNull(d.goldorBar(0f))
        assertNull(d.line(F7Boss.GOLDOR_DEAD))
        for (start in F7Boss.NECRON_START) {
            assertNull(d.line(start))
            assertEquals(Boss.NECRON, d.deathSound())
            // throes repeat the sound until the TNT burst
            assertNull(d.deathSound())
        }
    }

    @Test fun goldorLineBeatsTheBarWhenNotQueued() {
        val d = WitherDeaths()
        d.line(F7Boss.CORE_OPEN)
        assertEquals(Boss.GOLDOR, d.line(F7Boss.GOLDOR_DEAD))
        assertNull(d.goldorBar(0f))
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
        assertNull(d.deathSound())
        d.line(F7Boss.MAXOR_START)
        assertNull(d.deathSound())
        d.line(F7Boss.STORM_START)
        // Storm's body hits 0 health at the end of his fall
        assertNull(d.health(boss = true, hp = 0f))
        assertNull(d.goldorBar(0f))
        // P3 bar can empty before core opens
        d.line(F7Boss.GOLDOR_START)
        assertNull(d.goldorBar(0f))
        d.line(F7Boss.CORE_OPEN)
        assertNull(d.deathSound())
        d.reset()
        assertNull(d.goldorBar(0f))
    }
}
