package com.engineerclient.culling

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

// EntityVisState precomputes TileRule.span per entity per tick; keepsSpan on that span must decide exactly what the
// per-frame keepsBlock did, for every column in and around the dungeon grid and any visible-tile mask.
class CullSpanTest {
    @Test
    fun keepsSpanMatchesKeepsBlockEverywhere() {
        val rng = Random(1234)
        val saved = CullState.visibleTiles
        try {
            repeat(40) {
                val mask = rng.nextLong() and ((1L shl 36) - 1)
                CullState.visibleTiles = mask
                for (bx in -230..20 step 3) {
                    for (bz in -230..20 step 5) {
                        val expected = CullState.keepsBlock(bx, bz)
                        val actual = CullState.keepsSpan(mask, TileRule.span(bx), TileRule.span(bz))
                        assertEquals(expected, actual, "mask=$mask bx=$bx bz=$bz")
                    }
                }
            }
        } finally {
            CullState.visibleTiles = saved
        }
    }
}
