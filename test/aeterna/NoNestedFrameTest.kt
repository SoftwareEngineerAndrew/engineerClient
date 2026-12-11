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
        assertTrue(FrameNesting.toJson().contains("nestedFrames"))
    }
}
