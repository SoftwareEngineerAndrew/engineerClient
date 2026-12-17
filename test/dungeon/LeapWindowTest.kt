package com.adm.features.impl.dungeon

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class LeapWindowTest {
    @Test
    fun perSlotSyncWaitsForFullWindowBeforeEnablingSend() {
        var now = 1_000_000_000L
        val tracker = LeapWindowTracker { 5L }
        tracker.sync(id = 7, size = 36)

        // Slots 0..15 arrive (including head at slot 11): not ready yet.
        for (s in 0..15) {
            assertFalse(tracker.onSlot(7, s, now))
            now += 1_000_000L
        }
        assertFalse(tracker.isWindowReady)
        assertFalse(tracker.canSend(now))
        assertEquals(-1L, tracker.remainingDelayMs(now))

        // Remaining slots 16..34 arrive: still waiting for slot 35.
        for (s in 16..34) {
            assertFalse(tracker.onSlot(7, s, now))
            now += 1_000_000L
        }
        assertFalse(tracker.isWindowReady)

        // Final slot 35 completes the 36-slot window.
        assertTrue(tracker.onSlot(7, 35, now))
        assertTrue(tracker.isWindowReady)
        assertEquals(5L, tracker.delayMs)
        assertFalse(tracker.canSend(now))
        assertEquals(5L, tracker.remainingDelayMs(now))
    }

    @Test
    fun rolledDelayGatesSendUntilElapsed() {
        val t0 = 10_000_000_000L
        val tracker = LeapWindowTracker { 7L }
        tracker.sync(id = 12, size = 36)
        assertTrue(tracker.onContents(12, t0))

        assertEquals(7L, tracker.remainingDelayMs(t0))
        assertFalse(tracker.canSend(t0))
        assertEquals(1L, tracker.remainingDelayMs(t0 + 6_000_000L))
        assertFalse(tracker.canSend(t0 + 6_000_000L))

        assertEquals(0L, tracker.remainingDelayMs(t0 + 7_000_000L))
        assertTrue(tracker.canSend(t0 + 7_000_000L))
    }

    @Test
    fun zeroMsRollIsReadyImmediately() {
        val t0 = 5_000_000_000L
        val tracker = LeapWindowTracker { 0L }
        tracker.sync(id = 3, size = 36)
        assertTrue(tracker.onContents(3, t0))
        assertEquals(0L, tracker.delayMs)
        assertEquals(0L, tracker.remainingDelayMs(t0))
        assertTrue(tracker.canSend(t0))
    }

    @Test
    fun syncWithNewContainerIdAndResetClearState() {
        val t0 = 2_000_000_000L
        val tracker = LeapWindowTracker { 4L }
        tracker.sync(id = 1, size = 36)
        assertTrue(tracker.onContents(1, t0))
        assertTrue(tracker.isWindowReady)

        // New containerId resets readiness and previously received slots.
        tracker.sync(id = 2, size = 36)
        assertFalse(tracker.isWindowReady)
        assertFalse(tracker.canSend(t0 + 10_000_000L))
        assertFalse(tracker.onContents(1, t0 + 10_000_000L))

        assertTrue(tracker.onContents(2, t0 + 10_000_000L))
        tracker.reset()
        assertFalse(tracker.isWindowReady)
        assertEquals(-1, tracker.containerId)
    }

    @Test
    fun quietFallbackTriggersOnlyAfter100msAndWithTargetHead() {
        val t0 = 3_000_000_000L
        val tracker = LeapWindowTracker { 3L }
        tracker.sync(id = 9, size = 36)
        for (s in 0..15) tracker.onSlot(9, s, t0)

        assertFalse(tracker.onQuietCheck(t0 + 50_000_000L, hasTargetHead = true))
        assertFalse(tracker.onQuietCheck(t0 + 100_000_000L, hasTargetHead = false))
        assertTrue(tracker.onQuietCheck(t0 + 100_000_000L, hasTargetHead = true))
        assertTrue(tracker.isWindowReady)
        assertEquals(3L, tracker.delayMs)
        assertFalse(tracker.canSend(t0 + 100_000_000L))
        assertTrue(tracker.canSend(t0 + 103_000_000L))
    }

    @Test
    fun defaultRandomDelayStaysWithinZeroToTenMs() {
        val tracker = LeapWindowTracker()
        repeat(200) { i ->
            tracker.sync(id = i + 1, size = 36)
            assertTrue(tracker.onContents(i + 1, 1_000_000_000L))
            assertTrue(tracker.delayMs in 0L..10L, "delayMs=${tracker.delayMs}")
        }
    }
}
