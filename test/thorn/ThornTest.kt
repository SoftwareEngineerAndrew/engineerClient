package com.engineerclient.thorn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThornTest {
    private fun kill(n: Int, from: Int = 100) { for (i in 0 until n) Thorn.died(Thorn.COW, from + i) }

    @Test fun deathsCountBeforeTheirLamp() {
        Thorn.reset(true)
        kill(29)
        assertEquals(29, Thorn.lit)
        Thorn.died(Thorn.WOLF, 200)
        assertTrue(Thorn.spawning)
        assertEquals(201, Thorn.spawnStart)
        Thorn.lamp(30, 201)
        Thorn.expire(300)
        assertTrue(Thorn.spawning)
        assertEquals(201, Thorn.spawnStart)
    }

    @Test fun killsWhileHoldingAreOverkill() {
        Thorn.reset(true)
        kill(30)
        Thorn.lamp(30, 130)
        kill(3, 131)
        assertEquals(3, Thorn.overkillTotal)
        Thorn.bearAppeared(); Thorn.bowDropped()
        assertEquals(0, Thorn.lit)
        assertFalse(Thorn.holding)
    }

    @Test fun unconfirmedSpawnIsUndone() {
        Thorn.reset(true)
        kill(30)
        assertTrue(Thorn.holding)
        Thorn.expire(131)
        assertTrue(Thorn.holding)
        Thorn.expire(140)
        assertFalse(Thorn.holding)
        assertEquals(0, Thorn.lit)
    }

    @Test fun lampsFillInDeathsOutOfRange() {
        Thorn.reset(false)
        kill(10)
        Thorn.lamp(12, 120)
        assertEquals(12, Thorn.lit)
        Thorn.lamp(Thorn.lamps, 121)
        assertTrue(Thorn.spawning)
        assertEquals(121, Thorn.spawnStart)
    }

    @Test fun damageNumbers() {
        assertEquals(7814098.0, HitDamage.parse("7,814,098"))
        assertEquals(22974806.0, HitDamage.parse("✧22,974,806✧"))
        assertEquals(8909088.0, HitDamage.parse("✯8,909,088✯"))
        assertTrue(HitDamage.parse("Spirit Bow").isNaN())
        assertTrue(HitDamage.parse("").isNaN())
    }

    private fun bear() { kill(30); Thorn.bearAppeared(); Thorn.bowDropped() }

    @Test fun lastBearIsNotHeld() {
        Thorn.reset(true)
        repeat(4) { bear() }
        kill(30)
        assertTrue(Thorn.voids)
        Thorn.bearAppeared(); Thorn.bowDropped()
        // bear 6 starts before the tag shows bow 5's hit
        Thorn.health = 441_000.0
        kill(30)
        assertFalse(Thorn.voids)
        // a miss line for bow 5: bear 7 is the last
        Thorn.missed()
        assertTrue(Thorn.voids)
    }

    @Test fun tagOutranksAWrongMissLine() {
        Thorn.reset(false)
        repeat(3) { bear() }
        Thorn.missed()
        kill(Thorn.lamps)
        assertTrue(Thorn.voids)
        Thorn.health = 66_000.0
        assertFalse(Thorn.voids)
    }
}
