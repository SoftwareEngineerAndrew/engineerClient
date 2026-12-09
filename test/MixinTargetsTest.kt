package com.engineerclient

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class MixinTargetsTest {
    // Foo$2 / Foo$special$$inlined$on$1: Kotlin numbers lambda classes by position, so any edit to the file moves them
    // and the mixin silently stops applying (or crashes when required)
    private val numbered = Regex("targets\\s*=\\s*\\{?\\s*\"[^\"]*\\$(\\d|special\\$|_init_\\$)")

    @Test
    fun noNumberedLambdaTargets() {
        val bad = File("src").walkTopDown().filter { it.extension == "java" || it.extension == "kt" }
            .filter { numbered.containsMatchIn(it.readText()) }.map { it.path }.toList()
        assertEquals(emptyList(), bad, "hook a named function instead")
    }
}
