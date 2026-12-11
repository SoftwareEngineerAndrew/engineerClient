package com.adm.features.impl.dungeon

import com.engineerclient.dungeon.RelicTiming
import com.engineerclient.dungeon.TermStart
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class TimerPrecisionTest {

    @Test
    fun `blood camp classifies initial and later wave speeds without ambiguity`() {
        val k1Init = BloodCampTiming.classifyFirstMove(0.20, firstWaveHint = false)
        assertTrue(k1Init.initial)
        assertEquals(0.2, k1Init.speed)
        assertEquals(80, k1Init.flightTicks)
        assertFalse(k1Init.needsConfirm)

        val k2Init = BloodCampTiming.classifyFirstMove(0.40, firstWaveHint = false)
        assertTrue(k2Init.initial)
        assertEquals(80, k2Init.flightTicks)
        assertFalse(k2Init.needsConfirm)

        val k1Later = BloodCampTiming.classifyFirstMove(0.30, firstWaveHint = true)
        assertFalse(k1Later.initial)
        assertEquals(0.3, k1Later.speed)
        assertEquals(40, k1Later.flightTicks)
        assertFalse(k1Later.needsConfirm)

        val k3Later = BloodCampTiming.classifyFirstMove(0.90, firstWaveHint = true)
        assertFalse(k3Later.initial)
        assertEquals(0.3, k3Later.speed)
        assertEquals(40, k3Later.flightTicks)
        assertFalse(k3Later.needsConfirm)
    }

    @Test
    fun `blood camp tie-breaks 0_6 d1 and refines on second packet rate`() {
        // Packet 1 at d1=0.6 while chat says firstWave=false: tentatively later (k=2 -> T = n1 - 2)
        val n1 = 1000
        val tentative = BloodCampTiming.classifyFirstMove(0.60, firstWaveHint = false)
        assertTrue(tentative.needsConfirm)
        assertFalse(tentative.initial)
        assertEquals(998, BloodCampTiming.throwTick(n1, 0.60, tentative.speed, 3))

        // Suppose 3 ticks later it only moved 0.60 blocks (rate 0.2 b/t): initial wave! Recomputes k=3 -> T=997.
        val refinedInit = BloodCampTiming.classifyStepRate(0.60, 3, tentative.initial)
        assertTrue(refinedInit.initial)
        assertEquals(0.2, refinedInit.speed)
        assertEquals(80, refinedInit.flightTicks)
        assertFalse(refinedInit.needsConfirm)
        assertEquals(997, BloodCampTiming.throwTick(n1, 0.60, refinedInit.speed, refinedInit.flightTicks))

        // Whereas if it moved 0.90 blocks in 3 ticks (rate 0.3 b/t): later wave confirmed (k=2 -> T=998).
        val refinedLater = BloodCampTiming.classifyStepRate(0.90, 3, true)
        assertFalse(refinedLater.initial)
        assertEquals(0.3, refinedLater.speed)
        assertEquals(40, refinedLater.flightTicks)
        assertEquals(998, BloodCampTiming.throwTick(n1, 0.60, refinedLater.speed, refinedLater.flightTicks))
    }

    @Test
    fun `blood camp landing reach matches exact station geometry`() {
        assertEquals(16.0, BloodCampTiming.landingDistance(initial = true), 1e-9)
        assertEquals(12.0, BloodCampTiming.landingDistance(initial = false), 1e-9)
        assertEquals(418, BloodCampTiming.WATCHER_MOVE_TICKS)
        assertEquals(410, BloodCampTiming.MOVE_ALERT_TICKS)
    }

    @Test
    fun `relic spawn timing counts down to S+60 with no ping subtraction`() {
        assertEquals(60, RelicTiming.THROES_TO_RELICS)
        val spawnTick = RelicTiming.computeSpawnTick(500)
        assertEquals(560, spawnTick)
        assertEquals(0, RelicTiming.spawnTicksRemaining(-1, 500))
        assertEquals(60, RelicTiming.spawnTicksRemaining(spawnTick, 500))
        assertEquals(1, RelicTiming.spawnTicksRemaining(spawnTick, 559))
        assertEquals(0, RelicTiming.spawnTicksRemaining(spawnTick, 560))
        assertEquals(0, RelicTiming.spawnTicksRemaining(spawnTick, 565))

        assertEquals(-1, RelicTiming.elapsedServerTicks(-1, 600))
        assertEquals(0, RelicTiming.elapsedServerTicks(600, 599))
        assertEquals(42, RelicTiming.elapsedServerTicks(600, 642))
    }

    @Test
    fun `blood camp and relics no longer advance timers on Netty TickEvent_Server`() {
        val bc = Files.readString(Path.of("src/adm/features/impl/dungeon/BloodCamp.kt"))
        assertFalse("TickEvent.Server>" in bc, "BloodCamp must drive timers on TickEvent.ServerClient, not Netty")
        assertFalse("serverMs" in bc, "BloodCamp must use ServerUtils.clientServerTick rather than mutable serverMs")

        val relics = Files.readString(Path.of("src/dungeon/Relics.kt"))
        assertFalse("TickEvent.Server>" in relics, "Relics must use TickEvent.ServerClient, not Netty")
        assertFalse("F7Boss.ticks" in relics, "Relics must use clientServerTick rather than Netty F7Boss.ticks")
        assertFalse("pingTicks" in relics, "Relics Spawn HUD must not subtract pingTicks")
        assertTrue("on<TickEvent.ServerClient>" in relics)
    }

    @Test
    fun `term start ends one ping before the stands turn on, 61 ticks after the hurt`() {
        val open = TermStart.openAt(1000)
        assertEquals(1061, open)
        assertEquals(61, TermStart.left(open, 1000, 0))
        assertEquals(1, TermStart.left(open, 1060, 0))
        assertNull(TermStart.left(open, 1061, 0))
        assertEquals(58, TermStart.left(open, 1000, 3))
        assertEquals(1, TermStart.left(open, 1057, 3))
        assertNull(TermStart.left(open, 1058, 3))
        assertNull(TermStart.left(null, 1000, 0))
    }
}
