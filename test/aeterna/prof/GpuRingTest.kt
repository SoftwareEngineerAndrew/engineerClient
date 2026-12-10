package io.github.aeterna.prof

import io.github.aeterna.Tunables
import java.nio.file.Files
import java.nio.file.Path
import java.util.OptionalLong
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Profiler audit "GPU ring under-reports": one slot per frame on the render thread, partial frames never averaged, dropped
// passes counted, the slot count a tunable on screen.
class GpuRingTest {
    @Test fun aFrameWithAMissingOrWrappedTimestampIsNotComplete() {
        val ok = arrayOf(OptionalLong.of(1), OptionalLong.of(5), OptionalLong.of(6), OptionalLong.of(6))
        assertTrue(GpuTimestampRing.complete(ok, 2))
        assertFalse(GpuTimestampRing.complete(arrayOf(OptionalLong.of(1), OptionalLong.empty()), 1))
        assertFalse(GpuTimestampRing.complete(arrayOf(OptionalLong.of(9), OptionalLong.of(4)), 1))
        assertTrue(GpuTimestampRing.complete(arrayOf(OptionalLong.of(1), OptionalLong.of(2), OptionalLong.empty()), 1), "only the frame's own pairs count")
    }

    @Test fun rotationIsPerFrameOnTheRenderThread() {
        val prof = Files.readString(Path.of("src/aeterna/prof/AeternaProfiler.java"))
        val submit = prof.substring(prof.indexOf("public static void onSubmit()"), prof.indexOf("private static void harvestGpu()"))
        assertFalse("rotateAndHarvest" in submit, "a submit (any thread, several per frame) must not rotate the ring")
        assertTrue(Regex("""harvestGpu\(\);\s*GPU_RING\.beginFrame\(frameIndex\);""").containsMatchIn(prof), "harvest at the frame boundary, before the new slot opens")
        assertTrue("\\\"gpuRing\\\": {" in prof && "pairsDropped" in prof && "partialFrames" in prof)
        val ring = Files.readString(Path.of("src/aeterna/prof/GpuTimestampRing.java"))
        assertFalse("MAX_PAIRS_PER_FRAME" in ring, "the slot count is Tunables.profGpuMaxPairs")
        assertTrue("partialFrames++" in ring && "pairsDropped++" in ring)
        assertTrue("gpu pass slots" in Tunables.describeProf(), "the guessed slot count is on the Profiler HUD")
        assertTrue("\"profGpuMaxPairs\"" in Tunables.toJson())
    }
}
