package io.github.aeterna

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// Q00b: slow frames come from the render thread's exact per-frame ring, not from gaps between frame starts the sampler saw
class FrameWatchRingTest {
    @Test
    fun ringKeepsEveryFrameInOrderAndCountsOverflow() {
        val r = FrameWatch.FrameRing(1024)
        for (f in 1L..1024L) r.publish(f, f * 1000, 400_000L + f, 1, 2, 3, 4, 5, 0, 0)
        r.publish(1025, 0, 9, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(1024L, r.written)
        assertEquals(1L, r.dropped, "full ring drops and counts, never overwrites an unread frame")
        for (k in 0 until 1024) {
            val i = k and r.mask
            assertEquals(k + 1L, r.index[i]); assertEquals(400_001L + k, r.length[i])
        }
        r.read = 1024
        r.publish(1026, 0, 7, 0, 0, 0, 0, 0, 0, 0)
        assertEquals(1026L, r.index[0])
        assertThrows(IllegalArgumentException::class.java) { FrameWatch.FrameRing(1000) }
    }

    @Test
    fun samplerUsesTheRingNotFrameStartGaps() {
        val fw = Files.readString(Path.of("src/aeterna/FrameWatch.java"))
        assertTrue("start - watching" !in fw, "v3 measured merged frames")
        val run = fw.substringAfter("private static void run(int id")
        assertTrue(run.indexOf("prev.join()") in 0 until run.indexOf("ring = rg;"), "a ring is made only after the previous sampler exited")
        val newFrame = fw.substringAfter("public static void newFrame()").substringBefore("\n   }\n")
        assertTrue(newFrame.indexOf("frameStart = now;") in 0 until newFrame.indexOf("frameIndex++;"), "start before index")
        assertTrue("rg.publish(frameIndex, prevStart, now - prevStart" in newFrame)
        assertTrue("smp.frame != index" in run && "frameIndex == curIndex" in run, "samples are matched to their own frame")
        val json = com.google.gson.JsonParser.parseString(Tunables.toJson()).asJsonObject
        assertEquals(Tunables.fwFrameRing, json["fwFrameRing"].asInt)
        assertTrue("ring" in Tunables.describeFrameWatch())
        assertTrue("Tunables.fwFrameRing = tFwFrameRing" in Files.readString(Path.of("src/performance/AeternaModule.kt")))
    }
}
