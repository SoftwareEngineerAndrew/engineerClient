package io.github.aeterna

import io.github.aeterna.latency.FrameNesting
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.readText

// N01: Minecraft.setScreenAndShow renders a whole frame inside the caller (a key handler: inside pollEvents). EC screens open
// with Gui.setScreen; nothing in src may call setScreenAndShow, and FrameNesting counts any nested renderFrame at runtime.
class NoNestedFrameTest {
    @Test
    fun noSourceOpensAScreenWithAForcedFrame() {
        val hits = Files.walk(Path.of("src")).use { s ->
            s.filter { it.extension == "kt" || it.extension == "java" }.filter { "setScreenAndShow(" in it.readText() }.map { it.toString() }.toList()
        }
        assertEquals(emptyList<String>(), hits)
    }

    @Test
    fun nestedFramesAreCounted() {
        val before = FrameNesting.nestedFrames
        FrameNesting.enter()
        FrameNesting.enter()
        FrameNesting.exit()
        FrameNesting.exit()
        FrameNesting.enter()
        FrameNesting.exit()
        assertEquals(before + 1, FrameNesting.nestedFrames)
        assertEquals(listOf("nestedFrames"), FrameNesting.COUNTERS.toList())
        assertEquals(FrameNesting.nestedFrames, FrameNesting.counters()[0])
    }

    // cp19 dumps: counters registered without a session snapshot made each later dump carry every earlier session's totals
    @Test
    fun counterSectionsReportTheSessionAndTheTotal() {
        val json = io.github.aeterna.prof.ProfSections::class.java.getDeclaredMethod("counterJson", Array<String>::class.java,
            LongArray::class.java, LongArray::class.java, String::class.java).apply { isAccessible = true }
            .invoke(null, arrayOf("a", "b"), longArrayOf(10, 3), longArrayOf(4, 3), "\"enabled\": true") as String
        assertEquals("{\"enabled\": true, \"session\": {\"a\": 6, \"b\": 0}, \"total\": {\"a\": 10, \"b\": 3}}", json)
        val src = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        for (k in listOf("mouseLateLatch", "sameTickCamera", "frameNesting")) assertTrue("registerCounters(\"$k\"" in src, k)
    }
}
