package io.github.aeterna.prof

import com.adm.clickgui.settings.impl.BooleanSetting
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

// T3 screening (D104): groups are dropdown sections, nested coding survives grouping, and the chain advances round 1 -> 2 -> 1.
class AbScreenTest {
    private fun single(i: Int, key: String, vararg anc: Int, slow: Boolean = false) =
        AbFactors.Factor("m/s$i", key, "M", key.substringAfter('/'), arrayOf(BooleanSetting(key, true, "d")), true, true, slow, anc, true)

    @Test
    fun groupsMergeASectionAndKeepParentGroupsAsAncestors() {
        // A > a1, a2 ; B > b1 (child of a1) ; C > c1 (child of b1): C nests under B and, transitively, A
        val fs = listOf(single(0, "M/a1"), single(1, "M/a2", slow = true), single(2, "M/b1", 0), single(3, "M/c1", 2, 0))
        val sec = mapOf("M/a1" to "M > A", "M/a2" to "M > A", "M/b1" to "M > B", "M/c1" to "M > C")
        val r = AbFactors.group(fs, sec, ArrayList())
        assertTrue(r.stale().isEmpty(), r.stale().toString())
        val g = r.factors()
        assertEquals(listOf("M/<A>", "M/<B>", "M/<C>"), g.map { it.key() })
        assertEquals(2, g[0].s().size)
        assertTrue(g[0].slow(), "a group with a slow member is slow")
        assertArrayEquals(intArrayOf(), g[0].ancestors())
        assertArrayEquals(intArrayOf(0), g[1].ancestors())
        assertEquals(setOf(0, 1), g[2].ancestors().toSet())
    }

    @Test
    fun aParentCycleAcrossSectionsRefusesToRun() {
        val fs = listOf(single(0, "M/a1", 1), single(1, "M/b1", 0))
        val r = AbFactors.group(fs, mapOf("M/a1" to "M > A", "M/b1" to "M > B"), ArrayList())
        assertTrue(r.factors().isEmpty())
        assertTrue(r.stale().single().contains("its own ancestor"))
    }

    @Test
    fun groupKeysRoundTripSections() {
        assertEquals("Render Engine/<HUD Engine>", AbFactors.groupKey(AbFactors.section("Render Engine", "HUD Engine")))
        assertEquals("Entity Engine/<main>", AbFactors.groupKey(AbFactors.section("Entity Engine", null)))
    }

    @Test
    fun chainAdvancesOnlyWhenARoundOneGroupMoved() {
        val dir = Files.createTempDirectory("abscreen")
        assertEquals(1, AbScreen.next(dir).round())
        val fs = arrayOf(single(0, "M/<A>"), single(1, "M/<B>"))
        val effects = listOf(AbAnalysis.Effect(0, -40.0, 5.0, 8.0, -5.0), AbAnalysis.Effect(1, 3.0, 5.0, 8.0, 0.4))
        AbScreen.record(dir, 1, "x.ab.json", fs, effects, 12)
        val n = AbScreen.next(dir)
        assertEquals(2, n.round())
        assertEquals(setOf("M/<A>"), n.groups())
        AbScreen.record(dir, 2, "y.ab.json", fs, effects, 12)
        assertEquals(1, AbScreen.next(dir).round(), "after round 2 the chain starts over")
        AbScreen.record(dir, 1, "z.ab.json", fs, listOf(AbAnalysis.Effect(1, 3.0, 5.0, 8.0, 0.4)), 12)
        assertEquals(1, AbScreen.next(dir).round(), "nothing moved: done, starts over")
        Files.writeString(dir.resolve(AbScreen.FILE), "{broken")
        assertEquals(1, AbScreen.next(dir).round(), "unreadable state restarts at round 1")
    }

    // Screening groups by declaration order (a setting belongs to the last DropdownSetting declared before it); the GUI lists
    // settings in the same order. So every Performance setting whose visibility names a dropdown must be declared under it.
    @Test
    fun everyPerformanceSettingIsDeclaredUnderTheDropdownItDependsOn() {
        val files = File("src").walkTopDown().filter { it.extension == "kt" && it.readText().contains("Category.custom(\"Performance\"") }.toList()
        assertTrue(files.size >= 10, "found ${files.size} Performance modules")
        val decl = Regex("""^\s*(?:private |internal |public )?(?:val|var) (\w+) by (\w+)\(\s*"([^"]+)"""")
        val bad = ArrayList<String>()
        for (f in files) {
            var current: String? = null
            val parts = f.readText().split(Regex("""\n(?=\s*(?:private |internal |public )?(?:val|var) \w+ by )"""))
            for (p in parts) {
                val m = decl.find(p) ?: continue
                val (v, kind, name) = m.destructured
                if (kind == "DropdownSetting") { current = v; continue }
                if (kind == "HUD") continue // HUD widgets are not A/B factors and sit at the module's end
                val dep = Regex("""\.withDependency \{([^}]*)\}""").find(p.substringBefore("\n\n"))?.groupValues?.get(1) ?: ""
                val first = Regex("""\b(\w+Dropdown)\b""").find(dep)?.groupValues?.get(1)
                if (first != current) bad += "${f.name}: $name declared under $current, depends on $first"
            }
        }
        assertEquals(emptyList<String>(), bad)
    }
}
