package com.engineerclient.hud

import io.github.aeterna.gui.HudVersions
import io.github.aeterna.gui.HudWaveStats
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Overlay activity is event-driven: hashes are evaluated once per gui tick and on HudVersions.markOverlayDirty(), never
// per caller per frame (beginMainHudFrame + composite decision + strata + draw used to call every hash 2-3x a frame).
class HudWaveCOverlayTest {
    @Test fun overlayHashesRunOncePerTickAndOnDirtyMarks() {
        val saved = HudWaveStats.eventOverlays
        HudWaveStats.eventOverlays = true
        try {
            var evaluations = 0
            var active = false
            EngineerHudCache.overlay("wave c probe", { evaluations++; if (active) 1L else 0L }) {}

            val base = 1_000_000
            EngineerHudCache.overlayActiveAt(base)
            val afterFirst = evaluations
            repeat(10) { EngineerHudCache.overlayActiveAt(base) }
            assertEquals(afterFirst, evaluations, "same tick, no dirty mark: cached")

            active = true
            assertFalse(EngineerHudCache.overlayActiveAt(base), "state flipped mid-tick without a mark: still the tick's answer")
            HudVersions.markOverlayDirty()
            assertTrue(EngineerHudCache.overlayActiveAt(base), "dirty mark re-evaluates immediately (LeapMenu packet path)")
            val afterMark = evaluations
            assertEquals(afterFirst + 1, afterMark)

            active = false
            assertFalse(EngineerHudCache.overlayActiveAt(base + 1), "next tick re-evaluates")
            assertEquals(afterMark + 1, evaluations)
        } finally {
            HudWaveStats.eventOverlays = saved
        }
    }

    // latency audit #7: an overlay a packet turns on (room alert, relic leap, EE highlight, recore) shows in the frame that packet
    // is handled, with no owner mark, not at the next gui tick
    @Test fun aHandledPacketReEvaluatesOverlayActivityMidTick() {
        val saved = HudWaveStats.eventOverlays
        HudWaveStats.eventOverlays = true
        try {
            var active = false
            var evaluations = 0
            EngineerHudCache.overlay("packet probe", { evaluations++; if (active) 1L else 0L }) {}
            val base = 2_000_000
            EngineerHudCache.overlayActiveAt(base)
            val before = evaluations
            val rechecks = HudWaveStats.C[HudWaveStats.OVERLAY_PACKET_RECHECKS]
            active = true
            HudVersions.packetHandled()
            assertTrue(EngineerHudCache.overlayActiveAt(base), "the packet's frame sees it")
            assertEquals(before + 1, evaluations)
            assertEquals(rechecks + 1, HudWaveStats.C[HudWaveStats.OVERLAY_PACKET_RECHECKS])
            repeat(5) { EngineerHudCache.overlayActiveAt(base) }
            assertEquals(before + 1, evaluations, "no new packet: cached")
            // overlays stay registered (static list): leave this one inactive for the other tests
            active = false
            HudVersions.markOverlayDirty()
            assertFalse(EngineerHudCache.overlayActiveAt(base))
        } finally {
            HudWaveStats.eventOverlays = saved
        }
    }

    // latency audit #3: a server-tick value redraws in the frame the client thread handles that tick, not at the next client tick
    @Test fun serverTickKeyMovesWithTheClientThreadServerTick() {
        com.adm.utils.ServerUtils.onClientTick(41)
        val a = EngineerHudCache.serverTickWhile(true)
        assertEquals(a, EngineerHudCache.serverTickWhile(true), "same server tick, same key")
        com.adm.utils.ServerUtils.onClientTick(42)
        val b = EngineerHudCache.serverTickWhile(true)
        assertTrue(a != b && a != 0L && b != 0L)
        assertEquals(0L, EngineerHudCache.serverTickWhile(false))
        assertTrue(EngineerHudCache.anyTickWhile(true) != 0L)
    }

    // the HUDs whose shown value moves on server ticks never key on the client tick again
    @Test fun serverTickHudsDoNotKeyOnTheClientTick() {
        val files = listOf(
            "src/dungeon/TickTimers.kt", "src/adm/features/impl/boss/LividSolver.kt", "src/adm/features/impl/dungeon/BloodCamp.kt",
            "src/adm/features/impl/skyblock/Ragnarock.kt", "src/adm/features/impl/m4/StunTimer.kt", "src/adm/features/impl/m4/Rabbits.kt",
            "src/adm/features/impl/boss/WitherDragons.kt", "src/adm/features/impl/boss/StormLastBreath.kt",
        )
        for (f in files) {
            val src = java.nio.file.Files.readString(java.nio.file.Path.of(f))
            assertFalse(Regex("""withStateHash \{[^\n]*EngineerHudCache\.(tickWhile|tickToken)\(""").containsMatchIn(src), "$f keys a server-tick HUD on the client tick")
        }
        val relics = java.nio.file.Files.readString(java.nio.file.Path.of("src/dungeon/Relics.kt"))
        assertTrue("withStateHash { EngineerHudCache.serverTickWhile(spawnIn > 0) }" in relics)
        val quiz = java.nio.file.Files.readString(java.nio.file.Path.of("src/adm/features/impl/dungeon/puzzlesolvers/PuzzleSolvers.kt"))
        assertTrue("EngineerHudCache.serverTickWhile(quizSolver" in quiz)
    }
}
