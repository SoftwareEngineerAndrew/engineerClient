package com.engineerclient.misc

import net.minecraft.core.BlockPos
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
        // Walking player within 0.5 blocks of a centered blink landing: real teleport, NOT a sync.
        assertFalse(Zpew.isMovementSync(doubleArrayOf(10.5, 69.0, 20.5), doubleArrayOf(10.1, 69.0, 20.2)))
        // Sprinting lagback 3.5 blocks behind (uncentered): real movement sync, even though > 1.0 block away.
        assertTrue(Zpew.isMovementSync(doubleArrayOf(10.32, 69.0, 20.18), doubleArrayOf(13.82, 69.0, 20.18)))
        // Exact same-spot packet even when standing on a .5 center: no-op sync.
        assertTrue(Zpew.isMovementSync(doubleArrayOf(10.5, 69.0, 20.5), doubleArrayOf(10.5, 69.0, 20.5)))
        // Far jump beyond NEAR_SYNC (6.0): not a sync.
        assertFalse(Zpew.isMovementSync(doubleArrayOf(10.32, 69.0, 20.18), doubleArrayOf(18.0, 69.0, 20.18)))
    }

    @Test
    fun inServerReachRejectsPreTeleportBlocksOutOfRangeFromChainedPosition() {
        // In-reach block from chained server position
        assertTrue(Zpew.inServerReach(0.5, 69.0, 0.5, 1.62, BlockPos(3, 70, 0)))
        // 7.58m block near old body while camera/server already moved to TP1
        assertFalse(Zpew.inServerReach(0.5, 69.0, 0.5, 1.62, BlockPos(8, 70, 0)))
    }

    @Test
    fun queueExpiryWaitsForServerTicksDuringTpsStallUpToHardCap() {
        val queue = ZpewQueue<String> { from, _ -> doubleArrayOf(from[0], from[1], from[2] + 10.0) }
        val now0 = 1_000_000L
        // Cannot inject explicit timestamp into Waiting, so call click() and test using relative now
        val before = System.currentTimeMillis()
        queue.click("blink", tick = 50L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 100L)

        // Wall time exceeded limit (250ms >= 180ms), but serverTicks only advanced by 1 (< 2): must NOT expire.
        assertFalse(queue.expire(tick = 51L, wall = 106L, now = before + 250L, limitMs = 180L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() != null)

        // ServerTicks advanced by 2 (>= 2) AND wall time exceeded: now expires cleanly.
        assertTrue(queue.expire(tick = 52L, wall = 107L, now = before + 250L, limitMs = 180L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() == null)

        // Hard cap expires even if server ticks are completely frozen.
        val before2 = System.currentTimeMillis()
        queue.click("blink2", tick = 60L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 110L)
        assertTrue(queue.expire(tick = 60L, wall = 130L, now = before2 + 1050L, limitMs = 180L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() == null)

        // High-ping limitMs (> hardLimitMs) must not be cut short by default hardLimitMs = 1000L.
        val before3 = System.currentTimeMillis()
        queue.click("blink3", tick = 70L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 140L)
        assertFalse(queue.expire(tick = 70L, wall = 150L, now = before3 + 1100L, limitMs = 1200L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() != null)
        assertTrue(queue.expire(tick = 70L, wall = 155L, now = before3 + 1250L, limitMs = 1200L, hardLimitMs = 1000L))
        assertTrue(queue.oldestCounting() == null)
    }

    @Test
    fun witherImpactHybridCooldownAcceptsNormalTwoTickClicksAndBlocksCatchUpBursts() {
        // 2 client ticks + 98 ms normal timer jitter: allowed (fixes 98-99 ms phase-flip).
        assertTrue(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1098L, lastMs = 1000L))
        // Exact 85 ms boundary with 2 ticks: allowed.
        assertTrue(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1085L, lastMs = 1000L))
        // Below 85 ms floor even with 2 ticks: blocked.
        assertFalse(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1084L, lastMs = 1000L))
        // Only 1 client tick even at 95 ms: blocked.
        assertFalse(Zpew.canRecastWitherImpact(ticks = 11L, lastTick = 10L, nowMs = 1095L, lastMs = 1000L))
        // 2 catch-up ticks in 1 ms during a client hitch: blocked.
        assertFalse(Zpew.canRecastWitherImpact(ticks = 12L, lastTick = 10L, nowMs = 1001L, lastMs = 1000L))
    }
}
