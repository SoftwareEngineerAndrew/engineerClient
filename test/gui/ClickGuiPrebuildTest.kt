package com.engineerclient.gui

import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// N02: the Click GUI's views are built after game load, and that build touches neither the window nor the world
class ClickGuiPrebuildTest {
    @Test
    fun prebuildRunsAtLoadAndNeedsNoWindowOrWorld() {
        val gui = Files.readString(Path.of("src/gui/AdmClickGui.kt"))
        val body = gui.substringAfter("fun prebuild() {").substringBefore("\n    }\n")
        for (banned in listOf("window", "vw", "vh", "mc.level", "mc.player", "scale")) assertTrue(banned !in body, "prebuild reads $banned")
        assertTrue("AdmClickGui.prebuild()" in Files.readString(Path.of("src/performance/ColdStart.kt")))
        val panels = Files.readString(Path.of("src/gui/GuiPanels.kt")) + Files.readString(Path.of("src/gui/SettingViews.kt"))
        for (banned in listOf("mc.level", "mc.player", "mc.window")) assertTrue(banned !in panels, "views read $banned")
    }
}
