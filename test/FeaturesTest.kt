package adm

import adm.features.admmeta.HudSettings
import adm.features.admmeta.ImportFeature
import adm.features.admmeta.Themes
import adm.features.animations.Animations
import adm.features.bloodcamp.BloodCamp
import adm.features.clutter.Clutter
import adm.features.damage.DamageInfo
import adm.features.devices.Devices
import adm.features.etherwarp.Etherwarp
import adm.features.performance.Performance
import adm.features.puzzles.Puzzles
import adm.features.screens.Screens
import adm.features.secrets.Secrets
import adm.features.splits.Grades
import adm.features.waypoints.Waypoints
import adm.kit.HudEngine
import adm.kit.menu.ColumnsMenu
import com.mojang.blaze3d.platform.InputConstants
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FeaturesTest {
    @Test
    fun waypointsParseChatCoords() {
        val pt = Waypoints.parseChatCoords("§aParty > Player1: x: 42, y: 112, z: -85")
        assertNotNull(pt)
        assertEquals(42.0, pt.x)
        assertEquals(112.0, pt.y)
        assertEquals(-85.0, pt.z)
    }

    @Test
    fun damageInfoParsesTagsAndComputesRollingDps() {
        DamageInfo.reset()
        assertEquals(12_345L, DamageInfo.parseDamageTag("§c12,345"))
        assertEquals(4_500_000L, DamageInfo.parseDamageTag("§6✧4.5M✧"))
        assertEquals(2_000_000_000L, DamageInfo.parseDamageTag("2B"))
        DamageInfo.recordHit(5_000_000L, 1_000L)
        DamageInfo.recordHit(10_000_000L, 3_000L)
        assertEquals(3_000_000L, DamageInfo.dps(4_000L))
        assertEquals(10_000_000L, DamageInfo.peakDamage)
    }

    @Test
    fun secretsActionBarDetectsIncrements() {
        Secrets.reset()
        assertFalse(Secrets.readActionBar("1/4 Secrets"))
        assertTrue(Secrets.readActionBar("2/4 Secrets"))
        assertFalse(Secrets.readActionBar("2/4 Secrets"))
    }

    @Test
    fun puzzleSolversHandleQuizWeirdosTicTacToeAndBlaze() {
        assertEquals("The Catacombs", Puzzles.solveQuiz("What is the name of the Dungeon?", listOf("The Catacombs", "The End")))
        assertTrue(Puzzles.solveWeirdos("NPC", "The reward is not in my chest!"))
        assertFalse(Puzzles.solveWeirdos("NPC", "One of them is lying."))
        assertEquals(4_500_000L, Puzzles.parseBlazeHp("Blaze 4.5M/5M"))

        // Winning move for X on row 0
        val winBoard = charArrayOf(
            'X', 'X', ' ',
            'O', 'O', ' ',
            ' ', ' ', ' ',
        )
        assertEquals(2, Puzzles.solveTicTacToe(winBoard, 'X'))

        // Blocking move for X against O on row 1
        val blockBoard = charArrayOf(
            'X', ' ', ' ',
            'O', 'O', ' ',
            ' ', ' ', 'X',
        )
        assertEquals(5, Puzzles.solveTicTacToe(blockBoard, 'X'))
    }

    @Test
    fun devicesArrowAlignAndEtherwarpAndThemes() {
        // Simple 1-step horizontal path from cell 0 (facing down=2) to cell 1 (target) -> needs 6 clockwise clicks to face right=0
        val grid = IntArray(25) { -1 }
        grid[0] = 2
        grid[1] = 0
        val clicks = Devices.solveArrowAlign(grid, 0, 1)
        assertEquals(mapOf(0 to 6), clicks)

        assertTrue(Etherwarp.isValidLanding(solidBelow = true, feetAir = true, headAir = true))
        assertFalse(Etherwarp.isValidLanding(solidBelow = false, feetAir = true, headAir = true))
        assertFalse(Etherwarp.isValidLanding(solidBelow = true, feetAir = false, headAir = true))

        val accents = listOf("midnight", "slate", "emerald", "crimson", "amber").map { Themes.palette(it).accent }
        assertEquals(5, accents.toSet().size)

        // Etherwarp opacity helper keeps RGB and replaces alpha
        assertEquals(0x7F00FF00, Etherwarp.applyOpacity(0xFF00FF00.toInt(), 50.0))
        assertEquals(0xFF00FF00.toInt(), Etherwarp.applyOpacity(0x0000FF00, 100.0))
        assertEquals(0x0000FF00, Etherwarp.applyOpacity(0xFF00FF00.toInt(), 0.0))

        // Legacy RGBA hex conversion (#RRGGBBAA -> 0xAARRGGBB)
        assertEquals(0xFF00FF00.toInt(), ImportFeature.parseRgbaHex("#00FF00FF"))
        assertEquals(0xD8FF5555.toInt(), ImportFeature.parseRgbaHex("#FF5555D8"))
        assertEquals(0xFF123456.toInt(), ImportFeature.parseRgbaHex("#123456"))

        // Global text shadow defaults to false
        assertFalse(HudSettings.shadowEnabled())
    }

    @Test
    fun legacyConfigImporterLoadsEtherwarpAndShadow() {
        val dir = java.nio.file.Files.createTempDirectory("ec-legacy-import")
        try {
            val admDir = dir.resolve("adm")
            val addonsDir = admDir.resolve("addons")
            java.nio.file.Files.createDirectories(addonsDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "Etherwarp",
                    "enabled": true,
                    "settings": {
                      "Show Guess": true,
                      "Show when failed": false,
                      "Box Style": "FILLED_OUTLINE",
                      "Success Color": "#00FF00FF",
                      "Fail Color": "#FF5555D8",
                      "Fill Opacity": 50,
                      "Outline Opacity": 100,
                      "Outline Thickness": 3.0,
                      "Full Block": false
                    }
                  }
                ]
                """.trimIndent(),
            )
            java.nio.file.Files.writeString(
                addonsDir.resolve("engineerclient.json"),
                """
                [
                  {
                    "name": "Visibility",
                    "enabled": true,
                    "settings": {
                      "Scoreboard Text Shadow": false
                    }
                  }
                ]
                """.trimIndent(),
            )
            val count = ImportFeature.importLegacyConfig(dir)
            assertTrue(count >= 10, "Expected >=10 imported settings, got $count")
            assertEquals(0xFF00FF00.toInt(), Etherwarp.successColor.value)
            assertEquals(0xD8FF5555.toInt(), Etherwarp.failColor.value)
            assertEquals(50.0, Etherwarp.fillOpacity.value)
            assertEquals(3.0, Etherwarp.outlineThickness.value)
            assertFalse(HudSettings.globalShadow.value)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun legacyConfigImporterMigratesHudPositionsAndCombineTimers() {
        val dir = java.nio.file.Files.createTempDirectory("ec-legacy-huds")
        try {
            val admDir = dir.resolve("adm")
            val addonsDir = admDir.resolve("addons")
            java.nio.file.Files.createDirectories(addonsDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "Dungeon Map",
                    "enabled": true,
                    "settings": {
                      "Dungeon Map": { "x": 108, "y": 2, "scale": 2.2, "enabled": true, "placed": true }
                    }
                  },
                  {
                    "name": "Secrets",
                    "enabled": true,
                    "settings": {
                      "Secret Counter": { "x": 448, "y": 395, "scale": 3.98, "enabled": true, "placed": true }
                    }
                  },
                  {
                    "name": "Blood Camp",
                    "enabled": true,
                    "settings": {
                      "Move HUD": { "x": 795, "y": 455, "scale": 1.4, "enabled": false, "placed": true }
                    }
                  }
                ]
                """.trimIndent(),
            )
            java.nio.file.Files.writeString(
                addonsDir.resolve("engineerclient.json"),
                """
                [
                  {
                    "name": "Clear Info",
                    "enabled": true,
                    "settings": {
                      "Map Info HUD": { "x": 118, "y": 279, "scale": 2.1, "enabled": true, "placed": true }
                    }
                  },
                  {
                    "name": "Tick Timers",
                    "enabled": true,
                    "settings": {
                      "Combine Timers": true,
                      "Storm HUD": { "x": 400, "y": 230, "scale": 2.0, "enabled": true, "placed": false },
                      "Combined Timer": { "x": 420, "y": 412, "scale": 4.0, "enabled": true, "placed": true }
                    }
                  }
                ]
                """.trimIndent(),
            )

            ImportFeature.importLegacyConfig(dir)

            val mapHud = HudEngine.byKey("map.map")!!
            assertEquals(108, mapHud.ox)
            assertEquals(2, mapHud.oy)
            assertEquals(2.2f, mapHud.scale)
            assertFalse(mapHud.anchored)

            val scoreHud = HudEngine.byKey("clearinfo.score")!!
            assertEquals(118, scoreHud.ox)
            assertEquals(279, scoreHud.oy)
            assertEquals(2.1f, scoreHud.scale)

            val secretHud = HudEngine.byKey("secrets.secrets")!!
            assertEquals(448, secretHud.ox)
            assertEquals(395, secretHud.oy)
            assertEquals(3.98f, secretHud.scale)

            val bloodHud = HudEngine.byKey("bloodcamp.watcher")!!
            assertEquals(795, bloodHud.ox)
            assertEquals(455, bloodHud.oy)
            assertEquals(1.4f, bloodHud.scale)
            assertFalse(BloodCamp.moveHud)

            val stormTick = HudEngine.byKey("serverticks.storm")!!
            assertEquals(420, stormTick.ox)
            assertEquals(412, stormTick.oy)
            assertEquals(4.0f, stormTick.scale)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun searchBarBackspaceAndDeleteWorkWithMc26KeyCodes() {
        ColumnsMenu.setQueryForTest("etherwarp")
        assertTrue(ColumnsMenu.key(InputConstants.KEY_BACKSPACE, false))
        assertEquals("etherwar", ColumnsMenu.queryForTest())
        assertTrue(ColumnsMenu.key(InputConstants.KEY_DELETE, false))
        assertEquals("etherwa", ColumnsMenu.queryForTest())
        assertTrue(ColumnsMenu.key(InputConstants.KEY_BACKSPACE, true))
        assertEquals("", ColumnsMenu.queryForTest())
    }

    @Test
    fun legacyConfigImporterLoadsAnimationsVisibilityAndPerformance() {
        val dir = java.nio.file.Files.createTempDirectory("ec-legacy-anims")
        try {
            val addonsDir = dir.resolve("adm/addons")
            java.nio.file.Files.createDirectories(addonsDir)
            java.nio.file.Files.writeString(
                addonsDir.resolve("engineerclient.json"),
                """
                [
                  {
                    "name": "Item Animations",
                    "enabled": true,
                    "settings": {
                      "X Offset": 0.04,
                      "Item Size": -1.53,
                      "No Hand Sway": true,
                      "Old Blocking": true
                    }
                  },
                  {
                    "name": "Visibility",
                    "enabled": true,
                    "settings": {
                      "No Text Shadow": true,
                      "Clean Menus": false
                    }
                  },
                  {
                    "name": "Performance",
                    "enabled": true,
                    "settings": {
                      "Direction": "HORIZONTAL",
                      "Show Ping": false,
                      "Name Color": "#3296DCFF"
                    }
                  }
                ]
                """.trimIndent(),
            )
            ImportFeature.importLegacyConfig(dir)
            assertEquals(0.04, Animations.xOffset.value)
            assertEquals(-1.53, Animations.size.value)
            assertTrue(Animations.noHandSway)
            assertTrue(Animations.oldBlocking)
            assertTrue(Clutter.noTextShadowSetting)
            assertFalse(Screens.cleanMenus)
            assertTrue(Performance.horizontal)
            assertFalse(Performance.showPing)
            assertEquals(0xFF3296DC.toInt(), Performance.nameColor.value)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun resetStateAndParseGrades() {
        Puzzles.reset()
        assertEquals("", Puzzles.statusText)

        Waypoints.clear()
        Waypoints.add("manual", 10.0, 64.0, 20.0)
        val chatPt = Waypoints.parseChatCoords("§aParty > Player1: x: 42, y: 112, z: -85")
        assertNotNull(chatPt)
        assertTrue(chatPt.fromChat)
        Waypoints.clearChatWaypoints()
        assertEquals(1, Waypoints.all().size)
        assertEquals("manual", Waypoints.all()[0].name)

        assertEquals(83.45, Grades.parse("1:23.45"))
        assertEquals(45.2, Grades.parse("45.2s"))
    }
}
