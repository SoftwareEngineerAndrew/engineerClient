package com.engineerclient.performance

import java.nio.file.Files
import java.nio.file.Path
import java.util.function.LongSupplier
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// Driver audit item 5: debug HUDs read their 1 s windows through named handles, never through bare indices that drift from the
// counter they meant.
class EngineCountersHandlesTest {
    @Test fun handlesReadTheirOwnColumnAndUnknownNamesFailLoudly() {
        var a = 0L
        var b = 100L
        val c = EngineCounters("a" to LongSupplier { a }, "b" to LongSupplier { b })
        val ia = c.col("a")
        val ib = c.col("b")
        c.window()
        a = 5L; b = 130L
        c.window()
        assertEquals(5L, c.rate(ia))
        assertEquals(30L, c.rate(ib))
        c.snapshotStart()
        a = 7L
        assertEquals(2L, c.delta(ia))
        assertFailsWith<IllegalStateException> { c.col("missing") }
    }

    // every col("...") in a file names a column that file's EngineCounters declares, and no HUD indexes a window by number
    @Test fun everyHandleNameIsDeclaredAndNoMagicIndicesRemain() {
        val files = listOf("src/performance/EntityEngine.kt", "src/performance/ItemNameTagEngine.kt", "src/performance/TickEngine.kt")
        for (f in files) {
            val src = Files.readString(Path.of(f))
            val declared = Regex("\"(\\w+)\" to LongSupplier").findAll(src).map { it.groupValues[1] }.toSet()
            val used = Regex("\\.col\\(\"(\\w+)\"\\)").findAll(src).map { it.groupValues[1] }.toList()
            assertTrue(declared.isNotEmpty() && used.isNotEmpty(), f)
            for (u in used) assertTrue(u in declared, "$f: col(\"$u\") is not a declared column")
            assertTrue(!Regex("\\brate\\[\\d+]").containsMatchIn(src), "$f indexes a window by number")
            assertTrue("counters.index(" !in src, "$f looks a column up per build (silent -1 on a typo)")
        }
    }
}
