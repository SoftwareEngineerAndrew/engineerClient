package com.engineerclient

import com.adm.utils.PingSamples
import kotlin.test.Test
import kotlin.test.assertEquals

class PingSamplesTest {
    private val now = 72_000_000L
    private val pings = PingSamples()

    private fun add(vararg ms: Int) = ms.forEach { pings.add(now, now - it) }

    @Test fun otherModsClocksAreNotPings() {
        add(80, 90)
        pings.add(now, now * 1_000_000)
        pings.add(now, 1_796_359_000_000)
        pings.add(now, 0)
        assertEquals(90, pings.newest)
        assertEquals(85, pings.average)
        assertEquals(80, pings.lowest)
    }

    @Test fun hoveringOverATickCountsAsTheLowerOne() {
        add(105, 95, 104, 101, 103)
        assertEquals(95, pings.lowest)
        assertEquals(2, pings.lowestTicks)
    }

    @Test fun ticksRoundUp() {
        add(100)
        assertEquals(2, pings.lowestTicks)
        val over = PingSamples().also { it.add(now, now - 101) }
        assertEquals(3, over.lowestTicks)
    }

    @Test fun oldPingsAreForgotten() {
        add(40)
        repeat(40) { add(120) }
        assertEquals(120, pings.lowest)
        assertEquals(120, pings.average)
    }

    @Test fun nothingYet() {
        assertEquals(0, pings.average)
        assertEquals(0, pings.lowestTicks)
    }
}
