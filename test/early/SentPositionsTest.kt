package com.engineerclient.early

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SentPositionsTest {
    private val sent = SentPositions(4)

    @Test fun arrivingIsTheFirstPositionInRange() {
        sent.add(100, 10.0, 0.0, 0.0)
        sent.add(150, 6.0, 0.0, 0.0)
        sent.add(200, 4.0, 0.0, 0.0)
        sent.add(250, 3.0, 0.0, 0.0)
        assertEquals(200L, sent.firstWithin(0, 0, 0, 5))
        assertNull(sent.firstWithin(0, 0, 0, 2))
    }

    @Test fun onlyTheNewestAreKept() {
        sent.add(100, 1.0, 0.0, 0.0)
        repeat(4) { sent.add(200L + it, 9.0, 0.0, 0.0) }
        assertNull(sent.firstWithin(0, 0, 0, 5))
    }

    @Test fun whereTheServerHasYou() {
        val out = DoubleArray(3)
        assertFalse(sent.at(100, out))
        sent.add(100, 1.0, 2.0, 3.0)
        sent.add(150, 4.0, 5.0, 6.0)
        assertTrue(sent.at(149, out))
        assertEquals(1.0, out[0])
        assertTrue(sent.at(150, out))
        assertEquals(6.0, out[2])
    }
}
