package com.engineerclient.misc

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ZpewMovingTest {

    @Test
    fun centeredTeleportLandingMatchesPositiveAndNegativeBlinksAndEtherwarps() {
        assertTrue(ZpewQueue.isCenteredTeleportLanding(10.5, 69.0, 20.5))
        assertTrue(ZpewQueue.isCenteredTeleportLanding(-100.5, 69.05, -20.5))
        assertTrue(ZpewQueue.isCenteredTeleportLanding(-0.5, -1.0, 0.5))
        assertFalse(ZpewQueue.isCenteredTeleportLanding(10.31, 69.0, 20.5))
        assertFalse(ZpewQueue.isCenteredTeleportLanding(10.5, 69.25, 20.5))
        assertFalse(ZpewQueue.isCenteredTeleportLanding(10.5, 69.0, 20.89))
    }

    @Test
    fun isMovementSyncSeparatesMovingCenteredLandingsFromLagbacks() {
        // walking, within 0.5 of centred blink landing -> real tp, not sync
        assertFalse(Zpew.isMovementSync(doubleArrayOf(10.5, 69.0, 20.5), doubleArrayOf(10.1, 69.0, 20.2)))
        // sprint lagback 3.5 behind (uncentred) -> sync despite >1 block
        assertTrue(Zpew.isMovementSync(doubleArrayOf(10.32, 69.0, 20.18), doubleArrayOf(13.82, 69.0, 20.18)))
        // exact same-spot packet, even on .5 centre -> no-op sync
        assertTrue(Zpew.isMovementSync(doubleArrayOf(10.5, 69.0, 20.5), doubleArrayOf(10.5, 69.0, 20.5)))
        // beyond NEAR_SYNC (6.0) -> not sync
        assertFalse(Zpew.isMovementSync(doubleArrayOf(10.32, 69.0, 20.18), doubleArrayOf(18.0, 69.0, 20.18)))
    }

    @Test
    fun inServerReachRejectsPreTeleportBlocksOutOfRangeFromChainedPosition() {
        // in reach from chained server pos
        assertTrue(Zpew.inServerReach(0.5, 69.0, 0.5, 1.62, BlockPos(3, 70, 0)))
        // 7.58m block near old body, camera/server already at TP1
        assertFalse(Zpew.inServerReach(0.5, 69.0, 0.5, 1.62, BlockPos(8, 70, 0)))
    }

    @Test
    fun queueExpiryWaitsForServerTicksDuringTpsStallUpToHardCap() {
        val queue = ZpewQueue<String> { from, _ -> doubleArrayOf(from[0], from[1], from[2] + 10.0) }
        val now0 = 1_000_000L
        val before = System.currentTimeMillis()
        queue.click("blink", tick = 50L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 100L)

        // wall limit exceeded (250>=180ms) but only 2 server ticks -> must not expire (requires >=3)
        assertFalse(queue.expire(tick = 52L, wall = 106L, now = before + 250L, limitMs = 180L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() != null)

        // 3 server ticks + wall exceeded -> expires
        assertTrue(queue.expire(tick = 53L, wall = 107L, now = before + 250L, limitMs = 180L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() == null)

        // hard cap expires even w/ frozen server ticks
        val before2 = System.currentTimeMillis()
        queue.click("blink2", tick = 60L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 110L)
        assertTrue(queue.expire(tick = 60L, wall = 130L, now = before2 + 1050L, limitMs = 180L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() == null)

        // high-ping limitMs > hardLimitMs not cut short by default 1000ms hard limit
        val before3 = System.currentTimeMillis()
        queue.click("blink3", tick = 70L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 140L)
        assertFalse(queue.expire(tick = 70L, wall = 150L, now = before3 + 1100L, limitMs = 1200L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() != null)
        assertTrue(queue.expire(tick = 70L, wall = 155L, now = before3 + 1250L, limitMs = 1200L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() == null)
    }

    @Test
    fun witherImpactHybridCooldownAcceptsNormalTwoTickClicksAndBlocksCatchUpBursts() {
        // 2 client ticks + 98ms normal timer jitter -> allowed (98-99ms phase flip)
        assertTrue(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1098L, lastMs = 1000L))
        // exact 85ms floor w/ 2 ticks -> allowed
        assertTrue(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1085L, lastMs = 1000L))
        // <85ms floor even w/ 2 ticks -> blocked
        assertFalse(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1084L, lastMs = 1000L))
        // only 1 client tick at 95ms -> blocked
        assertFalse(Zpew.canRecastWitherImpact(ticks = 11L, lastTick = 10L, nowMs = 1095L, lastMs = 1000L))
        // 2 catch-up ticks in 1ms (client hitch) -> blocked
        assertFalse(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1001L, lastMs = 1000L))
    }

    @Test
    fun tileIndexUsesExactTileWithoutBleedingAcrossDoorways() {
        // -103.816 (L58 in Rails): floor=-104, +200=96 -> tile 3 (not tile 2)
        assertEquals(3, Zpew.tileIndex(-103.816))
        // -39.099 (L11): floor=-40, +200=160 -> tile 5 (not tile 4)
        assertEquals(5, Zpew.tileIndex(-39.099))
        // -168.63 (L70 doorway): floor=-169, +200=31 -> tile 0 only (does not bleed into tile 1)
        assertEquals(0, Zpew.tileIndex(-168.63))
    }

    @Test
    fun settleBlockedWaitsThreeClientTicksBeforeDropping() {
        val queue = ZpewQueue<Double> { from, dist -> doubleArrayOf(from[0] + dist, from[1], from[2]) }
        queue.click(10.0, tick = 10L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 10L)
        queue.blocked(11L)
        assertFalse(queue.settleBlocked(12L))
        assertFalse(queue.settleBlocked(13L))
        assertTrue(queue.settleBlocked(14L))
        assertTrue(queue.isEmpty)
    }

    @Test
    fun useMoveLookSkipsStaleMoveRotOnTpTickOrMovedFromCamera() {
        assertTrue(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = 90f, onTpTick = false, movedFromCamera = false))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = 90f, onTpTick = true, movedFromCamera = false))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = 90f, onTpTick = false, movedFromCamera = true))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = null, moveYaw = 90f, onTpTick = false, movedFromCamera = false))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = Float.NaN, onTpTick = false, movedFromCamera = false))
    }

    @Test
    fun expiredClickLateTpConsumesOnlyItselfAndKeepsInFlightClick() {
        val queue = ZpewQueue<Double> { from, dist -> doubleArrayOf(from[0] + dist, from[1], from[2]) }
        val before = System.currentTimeMillis()
        queue.click(10.0, tick = 10L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 10L)
        queue.click(10.0, tick = 12L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 12L)
        // Expire only the first click
        assertTrue(queue.expire(tick = 13L, wall = 13L, now = before + 200L, limitMs = 150L, hardLimitMs = 1000L))
        // First click's TP arrives late at 10.5 — must consume only click 1, leaving click 2 in flight
        assertTrue(queue.teleport(doubleArrayOf(10.5, 69.0, 0.5), tick = 14L))
        assertEquals(0, queue.lastMatch)
        assertEquals(1, queue.size)
        assertTrue(queue.oldestCounting() != null)
        // Second click's TP arrives at 20.5
        assertTrue(queue.teleport(doubleArrayOf(20.5, 69.0, 0.5), tick = 15L))
        assertEquals(0, queue.lastMatch)
        assertTrue(queue.isEmpty)
    }
}
