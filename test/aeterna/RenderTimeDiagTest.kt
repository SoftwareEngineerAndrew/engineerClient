package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// cp21 owner report: Render Time mobs still move at 20 Hz. These counters decide why on the next test.
class RenderTimeDiagTest {
    @Test
    fun lateBinsArePowersOfTwoMs() {
        val ms = 1_000_000L
        assertEquals(0, MobInterpolation.lateBin(500_000L))
        assertEquals(1, MobInterpolation.lateBin(1 * ms))
        assertEquals(2, MobInterpolation.lateBin(3 * ms))
        assertEquals(6, MobInterpolation.lateBin(50 * ms))
        assertEquals(8, MobInterpolation.lateBin(200 * ms))
        assertEquals(MobInterpolation.LATE_BINS - 1, MobInterpolation.lateBin(5_000 * ms))
    }

    @Test
    fun restartsLandInLateOrEarly() {
        val late = MobInterpolation.rtLateBins.clone()
        val early = MobInterpolation.rtEarlyBins.clone()
        MobInterpolation.recordGlideRestart(20_000_000L)
        MobInterpolation.recordGlideRestart(-5_000_000L)
        assertEquals(late[5] + 1, MobInterpolation.rtLateBins[5])
        assertEquals(early[3] + 1, MobInterpolation.rtEarlyBins[3])
    }

    @Test
    fun counterLayoutMatchesNames() {
        assertEquals(MobInterpolation.RT_COUNTERS.size, MobInterpolation.rtCounters().size)
        assertEquals(MobInterpolation.PEEK_NAMES.size, MobInterpolation.rtFrames.size)
    }

    @Test
    fun everyPeekReturnClassifiesTheFrameAndDropsClearTheGlideEnd() {
        val src = Files.readString(Path.of("src/aeterna/mixin/AbstractInterpolationHandlerMixin.java"))
        val peek = src.substringAfter("public boolean aeterna\$rtPeek(").substringBefore("public void aeterna\$rtCheckArrival")
        assertEquals(4, Regex("peekResult = ").findAll(peek).count(), "ineligible, idle, snapped, glide/parked")
        val tick = src.substringAfter("aeterna\$rtTickInterpolate(").substringBefore("long nowNs")
        assertEquals(Regex("rtHasApplied = false;").findAll(tick).count(), Regex("rtEndNs = 0L;").findAll(tick).count())
        assertTrue("registerCounters(\"renderTime\"" in Files.readString(Path.of("src/performance/AeternaModule.kt")))
    }
}
