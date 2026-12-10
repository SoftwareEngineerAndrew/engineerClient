package io.github.aeterna

import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Owner decision (tech-debt flag "forced flags"): gpuRetained and immediateServerBlockUpdates were forced on at every settings sync,
// so their aeterna.properties keys were read and silently ignored. gpuRetained (always true) is gone with its unreachable off path;
// block updates are a real setting (Render Engine > Input & Feel > Instant Block Updates, default on, an A/B factor).
class DeadConfigKeysTest {
    @Test fun gpuRetainedIsGone() {
        val hits = File("src").walkTopDown().filter { it.extension == "java" || it.extension == "kt" }
            .filter { f -> f.readText().let { "gpuRetained" in it || "gpu_retained" in it } }.map { it.path }.toList()
        assertEquals(emptyList(), hits)
    }

    @Test fun blockUpdatesAreARealSetting() {
        val a = Files.readString(Path.of("src/aeterna/Aeterna.java"))
        assertTrue("immediate_server_block_updates" !in a, "the properties key was ignored: the setting owns it")
        val m = Files.readString(Path.of("src/performance/AeternaModule.kt"))
        assertTrue(Regex("""BooleanSetting\("Instant Block Updates", true""").containsMatchIn(m))
        assertTrue("Aeterna.immediateServerBlockUpdates = instantBlockUpdates" in m && "Aeterna.immediateServerBlockUpdates = true" !in m)
        assertTrue("\"Instant Block Updates\"" in Files.readString(Path.of("src/aeterna/prof/AbFactors.java")), "an A/B factor")
    }

    @Test fun forcedOnFlagsAndIgnoredPropertiesAreGone() {
        val deadTokens = listOf(
            "Aeterna.nameTagLayouts", "name_tag_layouts",
            "Aeterna.vertexReplay", "vertex_replay",
            "Aeterna.nameTagReplay", "name_tag_replay",
            "Aeterna.submitReplay", "submit_replay",
            "Aeterna.hologramFastPath", "hologram_fast_path",
            "Aeterna.retainSkullBlocks", "retain_skull_blocks",
            "Aeterna.guiTextCache", "gui_text_cache",
            "Aeterna.cacheWindowTitle", "cache_window_title",
        )
        val deadFields = listOf(
            "boolean nameTagLayouts", "boolean vertexReplay", "boolean nameTagReplay", "boolean submitReplay",
            "boolean hologramFastPath", "boolean retainSkullBlocks", "boolean guiTextCache", "boolean cacheWindowTitle",
        )
        val hits = File("src").walkTopDown().filter { it.extension == "java" || it.extension == "kt" }
            .filter { f ->
                val t = f.readText()
                deadTokens.any { it in t } || (f.name == "Aeterna.java" && deadFields.any { it in t })
            }.map { it.path }.toList()
        assertEquals(emptyList(), hits)
    }
}
