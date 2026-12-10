package com.engineerclient.misc

import net.minecraft.core.BlockPos
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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
    fun useMoveLookAllowsTpTickAndSkipsWhenMovedFromCamera() {
        assertTrue(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = 90f, movedFromCamera = false))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = 90f, movedFromCamera = true))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = null, moveYaw = 90f, movedFromCamera = false))
        assertFalse(Zpew.useMoveLook(effectiveBlockClick = false, moveYaw = Float.NaN, movedFromCamera = false))
    }

    @Test
    fun refusalDetectionIncludesManaOverlayOnly() {
        assertTrue(Zpew.isRefusalMessage("NOT ENOUGH MANA!", overlay = true))
        assertFalse(Zpew.isRefusalMessage("NOT ENOUGH MANA!", overlay = false))
        assertTrue(Zpew.isRefusalMessage("You cannot use abilities in this room!", overlay = false))
    }

    @Test
    fun nonCountingNullClickDoesNotHijackCameraBlockedOrRefuseButStillMatches() {
        val queue = ZpewQueue<Double> { from, dist ->
            if (dist == 0.0) null else doubleArrayOf(from[0] + dist, from[1], from[2])
        }
        // Null-predicted click queued with counts = false leaves camera null
        queue.click(0.0, tick = 10L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = false, wall = 10L)
        assertNull(queue.camera)
        assertNull(queue.oldestCounting())

        // Subsequent valid click sets camera without chaining on the null click
        queue.click(10.0, tick = 11L, player = doubleArrayOf(0.5, 69.0, 0.5), counts = true, wall = 11L)
        assertArrayEquals(doubleArrayOf(10.5, 69.0, 0.5), queue.camera!!, 1e-6)

        // Blocked / refuse affect the counting click, not the leading non-counting null click
        queue.blocked(12L)
        assertTrue(queue.settleBlocked(15L))
        assertNull(queue.camera)
        assertEquals(1, queue.size) // non-counting null entry remains without blocking camera
    }

    @Test
    fun teleportLawBlockSolidityAndShapesMatchVerifiedHypixelRules() {
        // B2: Skulls/heads are solid with floor and wall hitboxes
        assertTrue(TeleportLaw.isSolid("player_head"))
        assertTrue(TeleportLaw.isSolid("wither_skeleton_skull"))
        assertTrue(TeleportLaw.isSolid("player_wall_head"))
        assertArrayEquals(doubleArrayOf(0.25, 0.0, 0.25, 0.75, 0.5, 0.75), TeleportLaw.shapes("player_head") { null }.single(), 1e-6)
        assertArrayEquals(doubleArrayOf(0.25, 0.25, 0.5, 0.75, 0.75, 1.0), TeleportLaw.shapes("player_wall_head") { if (it == "facing") "north" else null }.single(), 1e-6)

        // B3: Signs, banners, pressure plates, cobweb, moving_piston are non-solid in blink checks
        for (id in listOf("oak_sign", "oak_hanging_sign", "white_banner", "stone_pressure_plate", "cobweb", "moving_piston")) {
            assertFalse(TeleportLaw.isSolid(id), "expected non-solid: $id")
            assertTrue(TeleportLaw.shapes(id) { null }.isEmpty())
        }

        // B4: Modern collisionless plants are non-solid, while walls/fence gates stay solid
        for (id in listOf("wither_rose", "leaf_litter", "bush", "short_dry_grass", "seagrass", "spore_blossom")) {
            assertFalse(TeleportLaw.isSolid(id), "expected non-solid plant: $id")
        }
        assertTrue(TeleportLaw.isSolid("cobblestone_wall"))
        assertTrue(TeleportLaw.isSolid("oak_fence_gate"))
    }

    @Test
    fun etherwarpOriginCellAndSkullPassthroughWorkAsExpected() {
        val world = object : TeleportLaw.Cells {
            override fun id(x: Int, y: Int, z: Int): String = when {
                x == 0 && y == 70 && z == 0 -> "white_carpet"
                x == 0 && y == 70 && z == 5 -> "player_head"
                x == 0 && y == 70 && z == 8 -> "stone"
                else -> "air"
            }
            override fun top(x: Int, y: Int, z: Int): Double = when {
                x == 0 && y == 70 && z == 0 -> 0.0625
                x == 0 && y == 70 && z == 5 -> 0.5
                x == 0 && y == 70 && z == 8 -> 1.0
                else -> 0.0
            }
        }
        // E1: Eye starts inside (0, 70, 0) carpet -> lands on top of origin cell (0.5, 71.05, 0.5)
        val originLanding = TeleportLaw.etherwarp(0.5, 69.0, 0.5, yaw = 0f, pitch = 0f, distance = 57.0, w = world)
        assertArrayEquals(doubleArrayOf(0.5, 71.05, 0.5), originLanding!!, 1e-6)

        // Skulls never stop etherwarp ray, so ray passes through (0, 70, 5) head to (0, 70, 8) stone
        val passHead = TeleportLaw.etherwarp(0.5, 69.0, 1.5, yaw = 0f, pitch = 1f, distance = 57.0, w = world, eye = 1.27)
        assertArrayEquals(doubleArrayOf(0.5, 71.05, 8.5), passHead!!, 1e-6)
    }

    @Test
    fun blinkStopsOnSkullsAndPassesThroughSignsAndModernPlants() {
        val world = object : TeleportLaw.Cells {
            override fun id(x: Int, y: Int, z: Int): String = when {
                y == 68 -> "stone"
                x == 0 && y == 69 && z == 2 -> "oak_sign"
                x == 0 && y == 69 && z == 3 -> "wither_rose"
                x == 0 && y == 70 && z == 5 -> "player_head"
                else -> "air"
            }
            override fun top(x: Int, y: Int, z: Int): Double = when {
                y == 68 -> 1.0
                x == 0 && y == 70 && z == 5 -> 0.5
                else -> 0.0
            }
            override fun boxes(x: Int, y: Int, z: Int): List<DoubleArray> =
                if (x == 0 && y == 70 && z == 5) TeleportLaw.shapes("player_head") { null }
                else super.boxes(x, y, z)
        }
        // Walks cleanly through sign at z=2 and wither_rose at z=3, stops before solid skull at (0, 70, 5) -> lands at z=4
        val land = TeleportLaw.blink(0.5, 69.0, 0.5, yaw = 0f, pitch = 0f, sneaking = false, distance = 10, w = world)
        assertArrayEquals(doubleArrayOf(0.5, 69.0, 4.5), land!!, 1e-6)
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
