package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// N18: the frame watch's guessed thresholds are tunables (overlay + settings + summary), and prof sessions own the sampler
class FrameWatchTunablesTest {
    @Test
    fun thresholdsAreTunablesAndSessionsOwnTheSampler() {
        val fw = Files.readString(Path.of("src/aeterna/FrameWatch.java"))
        for (c in listOf("LOOK_AFTER_NANOS", "SLOW_NANOS", "POLL_NANOS", "1_000_000L;", "2_000_000L;", "250_000L;")) assertTrue(c !in fw, "hard-coded $c")
        val json = com.google.gson.JsonParser.parseString(Tunables.toJson()).asJsonObject
        assertEquals(Tunables.fwSlowUs, json["fwSlowUs"].asInt)
        assertEquals(Tunables.fwLookAfterUs, json["fwLookAfterUs"].asInt)
        assertEquals(Tunables.fwPollUs, json["fwPollUs"].asInt)
        val prof = Files.readString(Path.of("src/aeterna/prof/AeternaProfiler.java"))
        assertTrue("FrameWatch.start();" in prof.substringAfter("public static int start(").substringBefore("private static boolean frameWatchOwned"))
        assertTrue("FrameWatch.start" !in prof.substringAfter("public static int startAuto(").substringBefore("private static int startSession("), "never in A/B runs")
        assertTrue("FrameWatch.stop();" in prof.substringAfter("private static void finishSession(").substringBefore("writeFiles("))
        val mod = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        assertTrue("Tunables.describeFrameWatch()" in mod && "Tunables.fwSlowUs = tFwSlowUs" in mod)
    }
}
