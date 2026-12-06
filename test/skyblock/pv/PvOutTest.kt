package com.engineerclient.skyblock.pv

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class PvOutTest {
    @Test fun roundCulledLikeRect() {
        val o = Out(scroll = 100, h = 50, accent = -1)
        o.round(0, 0, 10, 10, -1); o.round(0, 120, 10, 10, -1)
        assertEquals(listOf(20), o.ops.filterIsInstance<Op.Round>().map { it.y })
    }

    @Test fun barFillFollowsAccentAndClamps() {
        val o = Out(0, 100, accent = 0xFF3296DC.toInt())
        o.bar(0, 0, 100, 1.7)
        val (track, fill) = o.ops.filterIsInstance<Op.Round>()
        assertEquals(100, track.w); assertEquals(100, fill.w); assertEquals(0xFF3296DC.toInt(), fill.color)
    }

    @Test fun pillWidthFromFont() {
        val o = Out(0, 100, -1) { 20 }
        assertEquals(30, o.pill(0, 0, "Mango", on = false))
    }

    @Test fun fitTextTrims() {
        val o = Out(0, 100, -1) { it.length * 6 }
        o.fitText(0, 0, "1,234,567,890", 30, -1, 1f)
        assertTrue(o.ops.filterIsInstance<Op.Text>().single().s.string.length <= 5)
    }
}
