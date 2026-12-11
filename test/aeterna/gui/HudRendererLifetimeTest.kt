package io.github.aeterna.gui

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// P62: a persistent bypass frees the HUD images, never the capture renderer; only destroy() closes it
class HudRendererLifetimeTest {
    @Test
    fun persistentBypassKeepsTheRenderer() {
        val s = Files.readString(Path.of("src/aeterna/gui/RetainedHudCache.java"))
        val free = s.substringAfter("static void freeTargets() {").substringBefore("\n   }\n")
        assertTrue("captureRenderer.close()" !in free, "freeTargets keeps the renderer")
        val destroy = s.substringAfter("public static void destroy() {").substringBefore("\n   }\n")
        assertTrue("freeTargets();" in destroy && "captureRenderer.close()" in destroy)
        val bypass = s.substringAfter("if (persistent && (anyTargetAllocated()").substringBefore("activeThisFrame = false;")
        assertTrue("freeTargets();" in bypass && "destroy();" !in bypass, bypass)
        val alloc = s.substringAfter("private static boolean anyTargetAllocated() {").substringBefore("\n   }\n")
        assertTrue("captureRenderer" !in alloc.substringBefore("//"), "a kept renderer must not re-trigger the free branch every frame")
        assertEquals(HudWaveStats.COUNT, HudWaveStats.NAMES.size)
        assertEquals("captureRendererCloses", HudWaveStats.NAMES[HudWaveStats.CAPTURE_RENDERER_CLOSES])
    }
}
