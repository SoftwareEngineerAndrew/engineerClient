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
import adm.features.puzzles.CreeperBeams
import adm.features.puzzles.Puzzles
import adm.features.screens.Screens
import adm.features.secrets.Secrets
import adm.features.splits.Grades
import adm.features.waypoints.Waypoints
import adm.kit.HudEngine
import adm.kit.menu.ColumnsMenu
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.resources.Identifier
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

    @Test
    fun creeperBeamsRotationTransformsAllFourTurns() {
        val bx = -200
        val bz = -200
        assertTrue(intArrayOf(-185, 74, -185).contentEquals(CreeperBeams.toWorld(bx, bz, 0, 15, 74, 15)))
        assertTrue(intArrayOf(-195, 74, -185).contentEquals(CreeperBeams.toWorld(bx, bz, 1, 15, 74, 25)))
        assertTrue(intArrayOf(-185, 74, -195).contentEquals(CreeperBeams.toWorld(bx, bz, 2, 15, 74, 25)))
        assertTrue(intArrayOf(-175, 74, -185).contentEquals(CreeperBeams.toWorld(bx, bz, 3, 15, 74, 25)))
    }

    @Test
    fun creeperBeamsPlaysDistinctNoiseOnLastTarget() {
        val guardian = Identifier.withDefaultNamespace("entity.elder_guardian.hurt")
        val creeperHurt = Identifier.withDefaultNamespace("entity.creeper.hurt")
        val explode = Identifier.withDefaultNamespace("entity.generic.explode")
        val selectPitch = 88f / 63f
        val linkPitch = 2.0f

        CreeperBeams.reset()
        CreeperBeams.placeRoom(-200, -200, 0, cell = 0)
        assertTrue(CreeperBeams.active)
        assertEquals(0, CreeperBeams.validBeamsUp)

        fun eval(id: Identifier, pitch: Float, cx: Int, cy: Int, cz: Int, tick: Int, muteHurt: Boolean = false, muteExp: Boolean = false) =
            CreeperBeams.evaluateSound(id, pitch, -200 + cx, cy, -200 + cz, tick, muteHurt, muteExp)

        fun blk(cx: Int, cy: Int, cz: Int, pris: Boolean, tick: Int) =
            CreeperBeams.onBlockPosState(-200 + cx, cy, -200 + cz, pris, tick)

        // Mute toggles
        assertEquals(CreeperBeams.SoundAction.PASS, eval(creeperHurt, 1f, 15, 76, 15, 1, muteHurt = false))
        assertEquals(CreeperBeams.SoundAction.MUTE, eval(creeperHurt, 1f, 15, 76, 15, 1, muteHurt = true))
        assertEquals(CreeperBeams.SoundAction.PASS, eval(explode, 1f, 15, 76, 15, 1, muteExp = false))
        assertEquals(CreeperBeams.SoundAction.MUTE, eval(explode, 1f, 15, 76, 15, 1, muteExp = true))

        // Decoy pair (5,73,24)-(8,80,8) does not count toward valid beams
        assertFalse(blk(5, 73, 24, true, 5))
        assertFalse(blk(8, 80, 8, true, 5))
        assertEquals(0, CreeperBeams.validBeamsUp)
        assertFalse(blk(5, 73, 24, false, 10))
        assertFalse(blk(8, 80, 8, false, 10))

        // Duplicate same-tick SELECT is muted on the second packet
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, selectPitch, 15, 74, 15, 20))
        assertEquals(CreeperBeams.SoundAction.MUTE, eval(guardian, selectPitch, 15, 74, 15, 20))
        // Beam 1: (15,74,15)-(15,84,13)
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, linkPitch, 15, 84, 13, 30))
        assertFalse(blk(15, 74, 15, true, 30))
        assertFalse(blk(15, 84, 13, true, 31))
        assertEquals(1, CreeperBeams.validBeamsUp)

        // Beam 2: (3,76,18)-(26,78,12)
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, selectPitch, 3, 76, 18, 40))
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, linkPitch, 26, 78, 12, 50))
        assertFalse(blk(3, 76, 18, true, 50))
        assertFalse(blk(26, 78, 12, true, 50))
        assertEquals(2, CreeperBeams.validBeamsUp)

        // Beam 3: (6,74,5)-(25,76,23)
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, selectPitch, 6, 74, 5, 60))
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, linkPitch, 25, 76, 23, 70))
        assertFalse(blk(6, 74, 5, true, 70))
        assertFalse(blk(25, 76, 23, true, 70))
        assertEquals(3, CreeperBeams.validBeamsUp)

        // Wrong pair at 3/4 beams still plays normal hit and reverts cleanly
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, selectPitch, 2, 71, 13, 80))
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, linkPitch, 4, 72, 8, 90))
        assertFalse(blk(2, 71, 13, true, 90))
        assertFalse(blk(4, 72, 8, true, 90))
        assertEquals(3, CreeperBeams.validBeamsUp)
        assertFalse(CreeperBeams.finalPlayed)
        assertFalse(blk(2, 71, 13, false, 114))
        assertFalse(blk(4, 72, 8, false, 114))

        // Beam 4 (final target): (2,75,16)-(27,78,14) -> PLAY_LAST
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, eval(guardian, selectPitch, 2, 75, 16, 120))
        assertEquals(CreeperBeams.SoundAction.PLAY_LAST, eval(guardian, linkPitch, 27, 78, 14, 130))
        assertTrue(CreeperBeams.finalPlayed)
        // Subsequent block updates for beam 4 do not double-trigger
        assertFalse(blk(2, 75, 16, true, 130))
        assertFalse(blk(27, 78, 14, true, 131))
        assertEquals(4, CreeperBeams.validBeamsUp)

        // Reset clears all state
        CreeperBeams.reset()
        assertFalse(CreeperBeams.active)
        assertFalse(CreeperBeams.finalPlayed)
        assertEquals(0, CreeperBeams.validBeamsUp)
    }

    @Test
    fun creeperBeamsHandlesBlockBeforeSoundAndUnheardSelect() {
        val guardian = Identifier.withDefaultNamespace("entity.elder_guardian.hurt")
        val selectPitch = 88f / 63f
        val linkPitch = 2.0f

        fun setupThreeBeams() {
            CreeperBeams.reset()
            CreeperBeams.placeRoom(-200, -200, 0, cell = 0)
            CreeperBeams.onBlockPosState(-200 + 15, 74, -200 + 15, true, 10)
            CreeperBeams.onBlockPosState(-200 + 15, 84, -200 + 13, true, 10)
            CreeperBeams.onBlockPosState(-200 + 3, 76, -200 + 18, true, 20)
            CreeperBeams.onBlockPosState(-200 + 26, 78, -200 + 12, true, 20)
            CreeperBeams.onBlockPosState(-200 + 6, 74, -200 + 5, true, 30)
            CreeperBeams.onBlockPosState(-200 + 25, 76, -200 + 23, true, 30)
            assertEquals(3, CreeperBeams.validBeamsUp)
        }

        // Case 1: block update completes beam 4 before LINK packet arrives -> LINK is muted (no double ding)
        setupThreeBeams()
        assertEquals(CreeperBeams.SoundAction.PLAY_HIT, CreeperBeams.evaluateSound(guardian, selectPitch, -200 + 2, 75, -200 + 16, 40))
        assertFalse(CreeperBeams.onBlockPosState(-200 + 2, 75, -200 + 16, true, 50))
        assertTrue(CreeperBeams.onBlockPosState(-200 + 27, 78, -200 + 14, true, 50))
        assertTrue(CreeperBeams.finalPlayed)
        assertEquals(CreeperBeams.SoundAction.MUTE, CreeperBeams.evaluateSound(guardian, linkPitch, -200 + 27, 78, -200 + 14, 50))

        // Case 2: unheard SELECT, deferred LINK confirms beam 4 via block update
        setupThreeBeams()
        assertEquals(CreeperBeams.SoundAction.MUTE, CreeperBeams.evaluateSound(guardian, linkPitch, -200 + 27, 78, -200 + 14, 50))
        assertFalse(CreeperBeams.onBlockPosState(-200 + 2, 75, -200 + 16, true, 50))
        assertTrue(CreeperBeams.onBlockPosState(-200 + 27, 78, -200 + 14, true, 51))
        assertTrue(CreeperBeams.finalPlayed)

        // Case 3: unheard SELECT, deferred LINK flushes PLAY_HIT after 2 ticks when beam 4 does not form
        val flushed = ArrayList<CreeperBeams.SoundAction>()
        val prevLive = adm.line.Encoder.live
        val prevMode = adm.line.Core.mode
        try {
            adm.line.Encoder.live = false
            adm.line.Core.read(0, adm.line.SessionLocation("mini1", "SKYBLOCK", null, "dungeon", "Dungeon"))
            val beamsId = adm.line.Catalogue.number(adm.line.Catalogue.kind("Creeper Beams")!!)
            adm.line.Core.read(0, adm.line.RoomPlaced(0, beamsId, 0, 0))
            CreeperBeams.reset()
            CreeperBeams.placeRoom(-200, -200, 0, cell = 0)
            CreeperBeams.onBlockPosState(-200 + 15, 74, -200 + 15, true, 10)
            CreeperBeams.onBlockPosState(-200 + 15, 84, -200 + 13, true, 10)
            CreeperBeams.onBlockPosState(-200 + 3, 76, -200 + 18, true, 20)
            CreeperBeams.onBlockPosState(-200 + 26, 78, -200 + 12, true, 20)
            CreeperBeams.onBlockPosState(-200 + 6, 74, -200 + 5, true, 30)
            CreeperBeams.onBlockPosState(-200 + 25, 76, -200 + 23, true, 30)
            assertEquals(CreeperBeams.SoundAction.MUTE, CreeperBeams.evaluateSound(guardian, linkPitch, -200 + 27, 78, -200 + 14, 50))
            CreeperBeams.onTick(52) { flushed += it }
            assertTrue(flushed.isEmpty())
            CreeperBeams.onTick(53) { flushed += it }
            assertEquals(listOf(CreeperBeams.SoundAction.PLAY_HIT), flushed)
        } finally {
            adm.line.Encoder.live = prevLive
            if (prevMode == null) adm.line.Core.reset()
            CreeperBeams.reset()
        }
    }

    @Test
    fun tooltipCacheAndHudDefaultsRegression() {
        // TooltipCache must return null safely instead of throwing NPE on null texts/lines
        assertEquals(null, io.github.aeterna.gui.TooltipCache.components(null, java.util.Optional.empty()))

        // Bridge BetterPartyFinder.decorateTooltip must be non-null return type and never return null
        val m = adm.ec.features.impl.dungeon.BetterPartyFinder::class.java.methods
            .firstOrNull { it.name == "decorateTooltip" && it.parameterCount == 3 }
        assertNotNull(m)

        // EC Module.HUD / hudElement must default toggleable HUDs to disabled (matching 89c6a7e6)
        val mod = object : adm.ec.features.Module("TestHudDefaults") {
            val toggleHud = HUD("ToggleHUD", toggleable = true) { 0 to 0 }
            val alwaysHud = HUD("AlwaysHUD", toggleable = false) { 0 to 0 }
        }
        assertFalse(mod.toggleHud.value.enabled)
        assertTrue(mod.alwaysHud.value.enabled)
    }
}
