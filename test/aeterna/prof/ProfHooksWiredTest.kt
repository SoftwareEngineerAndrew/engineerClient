package io.github.aeterna.prof

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.test.Test
import kotlin.test.assertTrue

// Report M2: a profiler hook nobody calls makes its dump field a constant 0 that reads like a measurement. Every public entry
// point of AeternaProfiler must be referenced from somewhere else in the mod (or from inside the profiler itself).
class ProfHooksWiredTest {
    @Test fun everyProfilerEntryPointHasACaller() {
        val profiler = Path.of("src/aeterna/prof/AeternaProfiler.java")
        val src = Files.readString(profiler)
        val names = Regex("""public static \w+(?:<[^>]*>)? (\w+)\(""").findAll(src).map { it.groupValues[1] }.toSortedSet()
        val others = Files.walk(Path.of("src")).use { s ->
            s.filter { Files.isRegularFile(it) && (it.extension == "java" || it.extension == "kt") && !it.endsWith("AeternaProfiler.java") }
                .map { Files.readString(it) }.toList()
        }
        val dead = names.filter { n ->
            val word = Regex("""\b$n\b""")
            word.findAll(src).count() <= 1 && others.none { word.containsMatchIn(it) }
        }
        assertTrue(dead.isEmpty(), "profiler entry points with no caller (dead dump fields): $dead")
        assertTrue("gpuPassNs" !in Files.readString(Path.of("src/aeterna/prof/ProfCounters.java")), "never-written gpuPassNs is gone")
        val gr = Files.readString(Path.of("src/aeterna/mixin/GameRendererMixin.java"))
        assertTrue("GuiRenderer;render()V" in gr && "recordGuiRenderNs" in gr, "guiRender is measured around GuiRenderer.render")
    }
}
