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
        assertTrue("FrameWatch.start();" in prof.substringAfter("public static int start(").substringBefore("private static int frameWatchSession"))
        assertTrue("FrameWatch.start" !in prof.substringAfter("public static int startAuto(").substringBefore("private static int startSession("), "never in A/B runs")
        // audit 4: the summary is written while the frame watch still runs; only the session this prof started is stopped
        val finish = prof.substringAfter("private static void finishSession(").substringBefore("\n   }")
        assertTrue(finish.indexOf("writeFiles(") in 0 until finish.indexOf("FrameWatch.stop(frameWatchSession)"), finish)
        // a restarted sampler joins the previous one before it consumes the GPU ring or opens a file
        val run = fw.substringAfter("private static void run(int id").substringBefore("Path path = dir.resolve(name);")
        assertTrue(run.indexOf("prev.join()") in 0 until run.indexOf("gpuRead = gpuWritten;"), run)
        assertTrue("Files.exists(dir.resolve(name))" in run, "same-second sessions never truncate the previous file")
        val mod = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        assertTrue("Tunables.describeFrameWatch()" in mod && "Tunables.fwSlowUs = tFwSlowUs" in mod)
    }
}
