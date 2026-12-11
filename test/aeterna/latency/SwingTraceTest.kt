package io.github.aeterna.latency

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Diagnostic for the first-person swing freeze report: every stage of a click is traced, and the hand's per-frame value is the
// one the renderer actually uses (after EC Item Animations)
class SwingTraceTest {
    @Test
    fun everyStageIsHooked() {
        val json = Files.readString(Path.of("src/resources/aeterna.mixins.json"))
        for (m in listOf("SwingTraceMixin", "SwingTraceInputMixin", "SwingTraceAttackMixin")) assertTrue("\"$m\"" in json, m)
        val hand = Files.readString(Path.of("src/mixin/HeldItemRenderMixin.java"))
        val frame = hand.substringAfter("private float ec\$frame(").substringBefore("\n    }")
        assertTrue(frame.indexOf("ItemAnimations.beginFrame") in 0 until frame.indexOf("SwingTrace.frame(swing, shown"), frame)
        val trace = Files.readString(Path.of("src/aeterna/latency/SwingTrace.java"))
        assertTrue("SwingClock.tickNs()" in trace, "the no-motion bound is one client tick, not a guessed frame count")
    }
}
