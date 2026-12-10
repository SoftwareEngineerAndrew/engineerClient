package com.engineerclient.gui

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue

// Every Performance-category module is listed in the Performance panel (inventory "Suspicious" #16: the 7 engine modules fell
// through Placement.of's category fallback into Skyblock), and the fallback itself routes the category there.
class GuiPanelsPlacementTest {
    @Test fun everyPerformanceModuleIsInThePerformancePanel() {
        val panels = Files.readString(Path.of("src/gui/GuiPanels.kt"))
        val perfList = Regex(""""Performance" to listOf\(([^)]*)\)""").find(panels)!!.groupValues[1]
        val listed = Regex(""""([^"]+)"""").findAll(perfList).map { it.groupValues[1] }.toSet()
        val modules = Files.walk(Path.of("src")).use { s -> s.filter { it.toString().endsWith(".kt") }.toList() }.mapNotNull { f ->
            val src = Files.readString(f)
            // the Module(...) header: its name, then (before the body) the Performance category, in any argument order
            val m = Regex(""": Module\(\s*name = "([^"]+)",[^{]*?category = Category\.custom\("Performance"""").find(src) ?: return@mapNotNull null
            m.groupValues[1]
        }
        assertTrue(modules.size >= 12 && "Chunk Culling" in modules, "found $modules")
        for (name in modules) assertTrue(name in listed, "\"$name\" (Performance category) is not in the Performance panel list")
        assertTrue(""""Performance" -> return byName[module.name] ?: "Performance"""" in panels)
    }
}
