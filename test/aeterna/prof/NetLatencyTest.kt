package io.github.aeterna.prof

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Latency audit L3 (first leg) + L4: the packet queue wait and the client tick's phase against the server tick.
class NetLatencyTest {
    @AfterTest fun reset() = NetLatency.resetSession()

    @Test fun queueWaitBucketsAreLog2MicrosAndQuantilesAreUpperEdges() {
        NetLatency.resetSession()
        NetLatency.queueWait(500L)            // < 1 us -> bucket 0
        NetLatency.queueWait(3_000L)          // 3 us -> [2, 4) -> bucket 2
        NetLatency.queueWait(700_000L)        // 700 us -> [512, 1024) -> bucket 10
        NetLatency.queueWait(-5L)             // clock step: counted as 0
        assertEquals(2L, NetLatency.WAIT[0]); assertEquals(1L, NetLatency.WAIT[2]); assertEquals(1L, NetLatency.WAIT[10])
        assertEquals(4L, NetLatency.waitN)
        assertEquals(4L, NetLatency.waitQuantileUs(0.75), "3rd of 4 samples sits in [2,4) us")
        assertEquals(1024L, NetLatency.waitQuantileUs(1.0))
        NetLatency.queueWait(10_000_000_000L) // 10 s -> last bucket, reported as the max
        assertEquals(10_000_000L, NetLatency.waitQuantileUs(1.0))
    }

    @Test fun tickPhaseUsesOneMsBinsOverOneTickPlusALateBin() {
        NetLatency.resetSession()
        NetLatency.tickPhase(0L)
        NetLatency.tickPhase(24_500_000L)     // 24.5 ms -> bin 24
        NetLatency.tickPhase(49_999_999L)     // bin 49
        NetLatency.tickPhase(130_000_000L)    // a whole tick late -> overflow
        assertEquals(51, NetLatency.PHASE_BINS)
        assertEquals(1L, NetLatency.PHASE[24]); assertEquals(1L, NetLatency.PHASE[49]); assertEquals(1L, NetLatency.PHASE[50])
        assertEquals(25L, NetLatency.phaseQuantileMs(0.5))
        assertEquals(130L, NetLatency.phaseQuantileMs(1.0), "the late bin reports the max")
        val json = NetLatency.json()
        assertTrue("\"lateTicks\": 1" in json && "\"queueWait\": {\"n\": 0" in json, json)
        assertTrue(NetLatency.hudLine().startsWith("Lat queue "))
        NetLatency.resetSession()
        assertEquals(-1L, NetLatency.phaseQuantileMs(0.5))
    }

    // the marker queued behind each server tick's ping stamps its netty arrival; the client tick start samples the phase;
    // the prof resets and writes the section
    @Test fun wiredIntoTheMarkerTheTickAndTheProf() {
        val server = Files.readString(Path.of("src/adm/utils/ServerUtils.kt"))
        assertTrue("NetLatency.queueWait(System.nanoTime() - arrivedNanos)" in server)
        assertTrue("queueClientTick(count + 1, now)" in server && "lastTickNanos = now" in server)
        assertTrue("START_CLIENT_TICK.register { com.adm.utils.ServerUtils.sampleTickPhase() }" in Files.readString(Path.of("src/EngineerClient.kt")))
        val prof = Files.readString(Path.of("src/aeterna/prof/AeternaProfiler.java"))
        assertTrue("NetLatency.resetSession();" in prof && "\\\"netLatency\\\": \").append(NetLatency.json())" in prof)
        assertTrue("\\\"netLatency.queueWait\\\":" in prof && "\\\"netLatency.tickPhase\\\":" in prof)
    }
}
