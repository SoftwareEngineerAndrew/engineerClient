package com.engineerclient.skyblock.pv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LevelsTest {
    private val table = intArrayOf(50, 175, 375)

    @Test
    fun cumulativeBoundaries() {
        assertEquals(0, Levels.fromCumulative(0.0, table).level)
        val one = Levels.fromCumulative(50.0, table)
        assertEquals(1, one.level)
        assertEquals(0f, one.progress)
        val half = Levels.fromCumulative(112.5, table)
        assertEquals(1, half.level)
        assertEquals(0.5f, half.progress)
        val max = Levels.fromCumulative(375.0, table)
        assertEquals(3, max.level)
        assertTrue(max.maxed)
        assertFalse(half.maxed)
    }

    @Test
    fun petLegendaryMax() {
        assertEquals(100, Levels.pet(25_353_230.0, "LEGENDARY", "ENDER_DRAGON").level)
        assertEquals(99, Levels.pet(25_353_229.0, "LEGENDARY", "ENDER_DRAGON").level)
    }

    @Test
    fun petGoldenDragon200() {
        assertEquals(200, PvData.maxPetLevel["GOLDEN_DRAGON"])
        val lvl = Levels.pet(25_353_230.0 + 100 * 1_886_700.0, "LEGENDARY", "GOLDEN_DRAGON")
        assertEquals(200, lvl.level)
        assertTrue(lvl.maxed)
        assertEquals(100, Levels.pet(25_353_230.0 + 1_886_699.0, "LEGENDARY", "GOLDEN_DRAGON").level)
    }

    @Test
    fun slayerZombie9() {
        assertEquals(9, Levels.slayer(2_000_000, "zombie").level)
    }

    @Test
    fun petTexture() {
        assertTrue(PvData.petTexture("ENDER_DRAGON", "LEGENDARY") != null)
        assertEquals(null, PvData.petTexture("NOPE", "LEGENDARY"))
    }
}
