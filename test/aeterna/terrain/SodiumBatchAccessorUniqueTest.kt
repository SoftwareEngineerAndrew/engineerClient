package io.github.aeterna.terrain

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// Friend's 1210 log: "Method overwrite conflict for aeterna$commands ... SodiumBatchCommandsAccessor ... previously written by
// SodiumIndirectBatchMixin. Skipping method." Exactly one mixin defines each method on Sodium's batch classes.
class SodiumBatchAccessorUniqueTest {
    @Test
    fun commandsGetterDefinedOnce() {
        val defs = Files.walk(Path.of("src/aeterna/mixin")).use { s ->
            s.filter { it.toString().endsWith(".java") }.filter { p ->
                val t = Files.readString(p)
                ("VKIndirectDrawBatch" in t) && Regex("\\blong\\s+aeterna\\\$commands\\(\\)\\s*[;{]").containsMatchIn(t)
            }.map { it.fileName.toString() }.toList()
        }
        assertEquals(listOf("SodiumBatchCommandsAccessor.java"), defs)
    }
}
