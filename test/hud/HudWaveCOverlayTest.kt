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
}
