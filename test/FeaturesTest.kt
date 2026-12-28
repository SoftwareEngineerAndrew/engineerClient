package adm

import adm.ec.events.core.on
import adm.ec.events.core.onReceive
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

        // Global text shadow defaults to true
        assertTrue(HudSettings.shadowEnabled())
    }

    @Test
    fun legacyConfigImporterLoadsActiveCoreFeaturesAndShadow() {
        val prevShadow = HudSettings.globalShadow.value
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
                    "name": "Splits",
                    "enabled": true,
                    "settings": {
                      "Splits Display HUD": { "x": 14, "y": 28, "scale": 1.25, "enabled": true, "placed": true }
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
                      "Scoreboard Text Shadow": false,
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
            val count = ImportFeature.importLegacyConfig(dir)
            assertTrue(count >= 5, "Expected >=5 imported settings, got $count")
            // Legacy Visibility "Scoreboard Text Shadow" must NOT disable global HUD / Splits shadows.
            assertEquals(prevShadow, HudSettings.globalShadow.value)
            assertFalse(Screens.cleanMenus)
            assertTrue(Performance.horizontal)
            assertFalse(Performance.showPing)
            assertEquals(0xFF3296DC.toInt(), Performance.nameColor.value)
        } finally {
            HudSettings.globalShadow.value = prevShadow
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun legacyConfigImporterMigratesActiveCoreHudPositions() {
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
                    "name": "Splits",
                    "enabled": true,
                    "settings": {
                      "Splits Display HUD": { "x": 108, "y": 2, "scale": 2.2, "enabled": true, "placed": true }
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
                    "name": "Performance",
                    "enabled": true,
                    "settings": {
                      "Performance HUD": { "x": 118, "y": 279, "scale": 2.1, "enabled": true, "placed": true }
                    }
                  },
                  {
                    "name": "Tick Timers",
                    "enabled": true,
                    "settings": {
                      "Storm Death Time": { "x": 420, "y": 412, "scale": 4.0, "enabled": true, "placed": true }
                    }
                  }
                ]
                """.trimIndent(),
            )

            ImportFeature.importLegacyConfig(dir)

            val splitsHud = HudEngine.byKey("splits.main")!!
            assertEquals(108, splitsHud.ox)
            assertEquals(2, splitsHud.oy)
            assertEquals(2.2f, splitsHud.scale)
            assertFalse(splitsHud.anchored)

            val perfHud = HudEngine.byKey("performance.perf_hud")!!
            assertEquals(118, perfHud.ox)
            assertEquals(279, perfHud.oy)
            assertEquals(2.1f, perfHud.scale)

            val stormHud = HudEngine.byKey("storminfo.storm")!!
            assertEquals(420, stormHud.ox)
            assertEquals(412, stormHud.oy)
            assertEquals(4.0f, stormHud.scale)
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
    fun legacyConfigImporterLoadsActiveVisibilityAndPerformance() {
        val dir = java.nio.file.Files.createTempDirectory("ec-legacy-anims")
        try {
            val addonsDir = dir.resolve("adm/addons")
            java.nio.file.Files.createDirectories(addonsDir)
            java.nio.file.Files.writeString(
                addonsDir.resolve("engineerclient.json"),
                """
                [
                  {
                    "name": "Visibility",
                    "enabled": true,
                    "settings": {
                      "Clean Menus": false,
                      "Fullbright": false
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

    @Test
    fun hypixelPackUrlRejectsSpoofedHostsAndNonHttpSchemes() {
        assertTrue(adm.features.screens.HypixelPack.isHypixelPackUrl("https://hypixel.net/pack.zip"))
        assertTrue(adm.features.screens.HypixelPack.isHypixelPackUrl("http://resourcepacks.hypixel.net/sb.zip"))
        assertFalse(adm.features.screens.HypixelPack.isHypixelPackUrl("https://evil-hypixel.net/pack.zip"))
        assertFalse(adm.features.screens.HypixelPack.isHypixelPackUrl("https://evil.com/?u=hypixel.net"))
        assertFalse(adm.features.screens.HypixelPack.isHypixelPackUrl("file:///hypixel.net/pack.zip"))
        assertFalse(adm.features.screens.HypixelPack.isHypixelPackUrl("javascript://hypixel.net/pack.zip"))
        assertFalse(adm.features.screens.HypixelPack.isHypixelPackUrl(""))
        assertFalse(adm.features.screens.HypixelPack.isHypixelPackUrl(null))
    }

    @Test
    fun chatKeysMultiKeyAndSubscribeWhileMultiRule() {
        val owner = Any()
        var exactHits = 0
        var containsHits = 0
        adm.ec.events.core.EventBus.subscribeOwner(owner)
        try {
            owner.on<adm.ec.events.MessageEvent.Chat>(
                chat = adm.ec.events.core.ChatKeys.exact("Alpha", "Beta"),
            ) { exactHits++ }
            owner.on<adm.ec.events.MessageEvent.Chat>(
                chat = adm.ec.events.core.ChatKeys.contains("foo", "bar"),
            ) { containsHits++ }

            fun chat(s: String) = adm.ec.events.MessageEvent.Chat(net.minecraft.network.chat.Component.literal(s))
            adm.ec.events.core.EventBus.post(chat("Alpha"))
            adm.ec.events.core.EventBus.post(chat("Beta"))
            adm.ec.events.core.EventBus.post(chat("Alpha!"))
            adm.ec.events.core.EventBus.post(chat("xxfooxx"))
            adm.ec.events.core.EventBus.post(chat("ybar"))
            adm.ec.events.core.EventBus.post(chat("baz"))
            assertEquals(2, exactHits)
            assertEquals(2, containsHits)
        } finally {
            adm.ec.events.core.EventBus.unsubscribeOwner(owner)
        }

        val multiOwner = Any()
        var ruleA = false
        var ruleB = false
        var fired = 0
        multiOwner.on<adm.ec.events.TickEvent.Server> { fired++ }
        adm.ec.events.core.SubscribeWhile.add(multiOwner, {}, { ruleA })
        adm.ec.events.core.SubscribeWhile.add(multiOwner, {}, { ruleB })
        adm.ec.events.core.SubscribeWhile.changed()
        assertFalse(multiOwner in adm.ec.events.core.EventBus.activeSubscribers)
        adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
        assertEquals(0, fired)

        ruleB = true
        adm.ec.events.core.SubscribeWhile.changed()
        assertTrue(multiOwner in adm.ec.events.core.EventBus.activeSubscribers)
        adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
        assertEquals(1, fired)

        ruleA = true
        ruleB = false
        adm.ec.events.core.SubscribeWhile.changed()
        assertTrue(multiOwner in adm.ec.events.core.EventBus.activeSubscribers)
        adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
        assertEquals(2, fired)

        ruleA = false
        adm.ec.events.core.SubscribeWhile.changed()
        assertFalse(multiOwner in adm.ec.events.core.EventBus.activeSubscribers)
        adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
        assertEquals(2, fired)
        adm.ec.events.core.EventBus.removeOwner(multiOwner)
    }

    @Test
    fun packetEventPostGuardAndCancelFlow() {
        val owner = Any()
        var seen = false
        adm.ec.events.core.EventBus.subscribeOwner(owner)
        try {
            owner.on<adm.ec.events.PacketEvent.Send> {
                seen = true
                cancel()
            }
            assertTrue(adm.ec.events.core.PostGuard.wants(adm.ec.events.PacketEvent.Send::class.java))
            val cancelled = adm.ec.events.core.EventBus.postAndCatch(
                adm.ec.events.PacketEvent.Send(net.minecraft.network.protocol.common.ClientboundPingPacket(1)),
            )
            assertTrue(seen)
            assertTrue(cancelled)
        } finally {
            adm.ec.events.core.EventBus.unsubscribeOwner(owner)
        }
    }

    @Test
    fun coreServerTypeGatesLocationUtilsIsInSkyblock() {
        val prevLive = adm.line.Encoder.live
        try {
            adm.line.Encoder.live = false
            adm.line.Core.reset()
            assertFalse(adm.ec.skyblock.LocationUtils.isInSkyblock)

            adm.line.Core.read(0, adm.line.SessionLocation("mini1", "BEDWARS", null, "dungeon", "Dungeon"))
            assertEquals("BEDWARS", adm.line.Core.serverType)
            assertFalse(adm.ec.skyblock.LocationUtils.isInSkyblock)

            adm.line.Core.read(1, adm.line.SessionLocation("mini2", "SKYBLOCK", null, "dungeon", "Dungeon"))
            assertEquals("SKYBLOCK", adm.line.Core.serverType)
            assertTrue(adm.ec.skyblock.LocationUtils.isInSkyblock)

            adm.line.Core.reset()
            assertEquals(null, adm.line.Core.serverType)
            assertFalse(adm.ec.skyblock.LocationUtils.isInSkyblock)
        } finally {
            adm.line.Core.reset()
            adm.line.Encoder.live = prevLive
        }
    }

    @Test
    fun duplicateDefaultsAndEcOnHelper() {
        assertFalse(Performance.dungeonCulling)
        assertFalse(adm.features.earlyenters.EarlyEnters.enabled)
        assertTrue(Etherwarp.fullBlock)
        assertTrue(HudSettings.globalShadow.value)
        assertTrue(Clutter.noTextShadowSetting)

        val probeMod = object : adm.ec.features.Module("TestEcOnProbe") {}
        val probeFeat = object : adm.kit.Feature("test_ec_on_probe", true) {
            fun check(name: String): Boolean = ecOn(name)
        }
        adm.ec.features.ModuleManager.register(probeMod)
        assertFalse(probeFeat.check("testecOnprobe"))
        probeMod.setEnabled(true)
        assertTrue(probeFeat.check("testecOnprobe"))
        probeMod.setEnabled(false)
        assertFalse(probeFeat.check("testecOnprobe"))
    }

    @Test
    fun hudEnginePendingJsonPreservesLateRegisteredHudAndGuardsMalformedJson() {
        val key = "late_test_hud.widget"
        val root = com.google.gson.JsonParser.parseString(
            """{"_huds":{"$key":{"ox":123,"oy":45,"ax":0,"ay":0,"a":false,"s":1.75,"slot":""}}}""",
        ).asJsonObject
        HudEngine.loadFrom(root)

        val savedBefore = com.google.gson.JsonObject()
        HudEngine.saveTo(savedBefore)
        assertTrue(savedBefore.getAsJsonObject("_huds").has(key))

        val feat = object : adm.kit.Feature("late_test_hud", true) {}
        val elem = adm.kit.HudElement(
            feature = feat,
            id = "widget",
            label = "Late Widget",
            phase = adm.kit.HudPhase.BOTH,
            defaultX = 1,
            defaultY = 2,
            defaultScale = 1f,
            bossPhase = adm.kit.BossPhase.ALL,
            defaultSlot = null,
            enabledWhen = { true },
            stateHash = { 1L },
            bake = { _, _ -> 10 to 10 },
            live = { _, _ -> },
        )
        try {
            HudEngine.register(elem)
            assertEquals(123, elem.ox)
            assertEquals(45, elem.oy)
            assertEquals(1.75f, elem.scale)
            assertFalse(elem.anchored)

            // Malformed JSON primitives must not throw or corrupt existing placement
            val bad = com.google.gson.JsonParser.parseString(
                """{"ox":"bad","oy":null,"ax":[],"ay":{},"a":"yes","s":null,"slot":123}""",
            ).asJsonObject
            elem.fromJson(bad)
            assertEquals(123, elem.ox)
            assertEquals(45, elem.oy)
            assertEquals(1.75f, elem.scale)
        } finally {
            HudEngine.all.remove(elem)
        }
    }

    @Test
    fun listAndMapSettingsWithTypeTokenPreserveGenericTypes() {
        val intList = adm.ec.settings.impl.ListSetting(
            "LockedSlots",
            mutableListOf<Int>(),
            elementType = object : com.google.gson.reflect.TypeToken<MutableList<Int>>() {}.type,
        )
        intList.read(com.google.gson.JsonParser.parseString("[1, 2, 42]"))
        assertEquals(listOf(1, 2, 42), intList.value)
        assertTrue((intList.value[2] as Any) is Int)

        val nestedMap = adm.ec.settings.impl.MapSetting<String, MutableMap<Int, Int>>(
            "ProfileData",
            mutableMapOf(),
            mapType = object : com.google.gson.reflect.TypeToken<MutableMap<String, MutableMap<Int, Int>>>() {}.type,
        )
        nestedMap.read(com.google.gson.JsonParser.parseString("""{"default":{"36":9,"9":36}}"""))
        assertEquals(9, nestedMap.value["default"]?.get(36))
        assertEquals(36, nestedMap.value["default"]?.get(9))

        val floatMap = adm.ec.settings.impl.MapSetting<String, Float>(
            "Volumes",
            mutableMapOf(),
            mapType = object : com.google.gson.reflect.TypeToken<MutableMap<String, Float>>() {}.type,
        )
        floatMap.read(com.google.gson.JsonParser.parseString("""{"entity.player.hurt":0.5}"""))
        assertEquals(0.5f, floatMap.value["entity.player.hurt"])
    }

    @Test
    fun unifiedTabsHaveSevenTabsNoEcPrefixAndAllModules() {
        val m1 = object : adm.ec.features.Module("Puzzle Solvers", adm.ec.features.Category.DUNGEON) {}
        val m2 = object : adm.ec.features.Module("Wither Dragons", adm.ec.features.Category.BOSS) {}
        val m3 = object : adm.ec.features.Module("M4 Highlight", adm.ec.features.Category.DUNGEON) {}
        val m4 = object : adm.ec.features.Module("Render Engine", adm.ec.features.Category.PERFORMANCE) {}
        val m5 = object : adm.ec.features.Module("Visibility", adm.ec.features.Category.RENDER) {}
        val m6 = object : adm.ec.features.Module("UnlistedCustomMod", adm.ec.features.Category.SKYBLOCK) {}
        adm.ec.features.ModuleManager.register(m1, m2, m3, m4, m5, m6)

        val baseTabs = adm.kit.menu.Layout.read(
            adm.Adm::class.java.getResource("/features.txt")!!.readText(),
            adm.Adm.features,
        )
        val tabs = adm.ec.features.ModuleManager.buildUnifiedTabs(baseTabs)
        assertEquals(listOf("Dungeon", "Boss", "M4", "Player", "Visuals", "Engine", "Client"), tabs.map { it.name })
        assertTrue(tabs.none { it.name.startsWith("EC:") })
        val allIds = tabs.flatMap { it.entries }.mapNotNull { it.feature?.id }
        assertEquals(allIds.size, allIds.toSet().size, "Duplicate entries found in unified tabs")
        assertTrue(tabs.first { it.name == "Dungeon" }.entries.any { it.name == "Puzzle Solvers" })
        assertTrue(tabs.first { it.name == "Boss" }.entries.any { it.name == "Wither Dragons" })
        assertTrue(tabs.first { it.name == "M4" }.entries.any { it.name == "M4 Highlight" })
        assertTrue(tabs.first { it.name == "Engine" }.entries.any { it.name == "Render Engine" })
        assertTrue(tabs.first { it.name == "Visuals" }.entries.any { it.name == "Visibility" })
        assertTrue(tabs.first { it.name == "Player" }.entries.any { it.name == "UnlistedCustomMod" })
    }

    @Test
    fun ecLegacyConfigMigrationMapsAliasesColorsAndHuds() {
        val puzzleMod = object : adm.ec.features.Module("Puzzle Solvers", adm.ec.features.Category.DUNGEON) {
            val blaze = registerSetting(adm.ec.settings.impl.BooleanSetting("Blaze Solver", true))
        }
        val keybindsMod = object : adm.ec.features.Module("MenuKeybinds", adm.ec.features.Category.SKYBLOCK) {
            val wd = registerSetting(adm.ec.settings.impl.BooleanSetting("Wardrobe Keybinds", false))
        }
        val chatMod = object : adm.ec.features.Module("ChatCommands", adm.ec.features.Category.COMMANDS) {
            val coords = registerSetting(adm.ec.settings.impl.BooleanSetting("Coords", true))
        }
        val ewMod = object : adm.ec.features.Module("Etherwarp", adm.ec.features.Category.RENDER) {
            init {
                registerSetting(adm.ec.settings.impl.ColorSetting("Success Color", adm.ec.utils.Colors.WHITE, allowAlpha = true))
                registerSetting(adm.ec.settings.impl.ColorSetting("Fail Color", adm.ec.utils.Colors.WHITE, allowAlpha = true))
            }
        }
        val ccMod = object : adm.ec.features.Module("Chunk Culling", adm.ec.features.Category.PERFORMANCE) {
            val hud = HUD("Culling HUD", toggleable = true) { 0 to 0 }
        }
        // Use fresh names if prior test already registered Puzzle Solvers
        val targetPuzzles = adm.ec.features.ModuleManager.getModuleByName("Puzzle Solvers") ?: puzzleMod
        adm.ec.features.ModuleManager.register(puzzleMod, keybindsMod, chatMod, ewMod, ccMod)
        val targetChat = adm.ec.features.ModuleManager.getModuleByName("ChatCommands") ?: chatMod
        val coordsSetting = targetChat.settings.first { it.name == "Coords" } as adm.ec.settings.impl.BooleanSetting
        val targetMenuKeybinds = adm.ec.features.ModuleManager.getModuleByName("MenuKeybinds") ?: keybindsMod
        val wdSetting = targetMenuKeybinds.settings.first { it.name == "Wardrobe Keybinds" } as adm.ec.settings.impl.BooleanSetting
        val sc = (adm.ec.features.ModuleManager.getModuleByName("Etherwarp") ?: ewMod)
            .settings.first { it.name == "Success Color" } as adm.ec.settings.impl.ColorSetting
        val fc = (adm.ec.features.ModuleManager.getModuleByName("Etherwarp") ?: ewMod)
            .settings.first { it.name == "Fail Color" } as adm.ec.settings.impl.ColorSetting

        val dir = java.nio.file.Files.createTempDirectory("ec-migration-test")
        try {
            val admDir = dir.resolve("adm")
            val addonsDir = admDir.resolve("addons")
            java.nio.file.Files.createDirectories(addonsDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "LD WD Pet Keybinds",
                    "enabled": true,
                    "settings": {
                      "Wardrobe Keybinds": true
                    }
                  },
                  {
                    "name": "Chat Commands",
                    "enabled": true,
                    "settings": {
                      "Coords (coords)": false
                    }
                  },
                  {
                    "name": "Etherwarp",
                    "enabled": true,
                    "settings": {
                      "Success Color": "#00FF00FF",
                      "Fail Color": "#FF5555D8"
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
                    "name": "Chunk Culling",
                    "enabled": true,
                    "settings": {
                      "Culling HUD": { "x": 123, "y": 45, "scale": 1.5, "enabled": true }
                    }
                  }
                ]
                """.trimIndent(),
            )
            val count = adm.ec.features.ModuleManager.importLegacyConfig(dir)
            assertTrue(count >= 5, "Expected >=5 migrated EC settings, got $count")
            assertTrue(wdSetting.value)
            assertFalse(coordsSetting.value)
            assertEquals(0xFF00FF00.toInt(), sc.value.rgba)
            assertEquals(if (fc.allowAlpha) 0xD8FF5555.toInt() else 0xFFFF5555.toInt(), fc.value.rgba)
            assertEquals(123, ccMod.hud.value.x)
            assertEquals(45, ccMod.hud.value.y)
            assertEquals(1.5f, ccMod.hud.value.scale)
            assertTrue(ccMod.hud.value.enabled)
            assertNotNull(targetPuzzles)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun etherwarpCustomSoundSettingsAndMigration() {
        val ew = adm.ec.features.player.Etherwarp
        val settingNames = ew.settings.map { it.name }.toSet()
        assertTrue("Etherwarp Sound" in settingNames)
        assertTrue("Etherwarp Sound Volume" in settingNames)
        assertTrue("Etherwarp Sound Pitch" in settingNames)
        assertTrue("Play Etherwarp Sound" in settingNames)

        val prevSound = ew.etherwarpSound
        val prevVol = ew.etherwarpSoundVolume
        val prevPitch = ew.etherwarpSoundPitch
        val prevCustom = ew.customSounds
        val prevEnabled = ew.enabled

        adm.ec.features.ModuleManager.register(ew)
        val dir = java.nio.file.Files.createTempDirectory("ec-ew-sound-test")
        try {
            val admDir = dir.resolve("adm")
            java.nio.file.Files.createDirectories(admDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "Etherwarp",
                    "enabled": true,
                    "settings": {
                      "Custom Sounds": true,
                      "Etherwarp Sound": "block.note_block.bit",
                      "Etherwarp Sound Volume": 0.65,
                      "Etherwarp Sound Pitch": 1.35
                    }
                  }
                ]
                """.trimIndent(),
            )
            val count = adm.ec.features.ModuleManager.importLegacyConfig(dir)
            assertTrue(count >= 4, "Expected >=4 migrated Etherwarp sound settings, got $count")
            assertTrue(ew.customSoundsEnabled())
            val triple = ew.customSoundSettings()
            assertEquals("block.note_block.bit", triple.first)
            assertEquals(0.65f, triple.second, 0.01f)
            assertEquals(1.35f, triple.third, 0.01f)
        } finally {
            ew.settings.firstOrNull { it.name == "Custom Sounds" }?.let { (it as adm.ec.settings.impl.BooleanSetting).value = prevCustom }
            ew.settings.firstOrNull { it.name == "Etherwarp Sound" }?.let { (it as adm.ec.settings.impl.StringSetting).value = prevSound }
            ew.settings.firstOrNull { it.name == "Etherwarp Sound Volume" }?.let { (it as adm.ec.settings.impl.NumberSetting<*>).setFromDouble(prevVol) }
            ew.settings.firstOrNull { it.name == "Etherwarp Sound Pitch" }?.let { (it as adm.ec.settings.impl.NumberSetting<*>).setFromDouble(prevPitch) }
            ew.setEnabled(prevEnabled)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun serverUtilsPingRollingAverageAndReset() {
        adm.ec.utils.ServerUtils.reset()
        try {
            assertEquals(0, adm.ec.utils.ServerUtils.currentPing)
            assertEquals(0f, adm.ec.utils.ServerUtils.averagePing)
            adm.ec.utils.ServerUtils.onPing(-5)
            assertEquals(0, adm.ec.utils.ServerUtils.currentPing)

            adm.ec.utils.ServerUtils.onPing(40)
            adm.ec.utils.ServerUtils.onPing(60)
            adm.ec.utils.ServerUtils.onPing(20)
            assertEquals(20, adm.ec.utils.ServerUtils.currentPing)
            assertEquals(20L, adm.ec.utils.ServerUtils.ping)
            assertEquals(20L, adm.ec.utils.ServerUtils.lowestPing)
            assertEquals(40f, adm.ec.utils.ServerUtils.averagePing, 0.01f)

            adm.ec.utils.ServerUtils.reset()
            assertEquals(0, adm.ec.utils.ServerUtils.currentPing)
            assertEquals(0L, adm.ec.utils.ServerUtils.lowestPing)
            assertEquals(0f, adm.ec.utils.ServerUtils.averagePing)
        } finally {
            adm.ec.utils.ServerUtils.reset()
        }
    }

    @Test
    fun menuKeybindsDetectionResolutionAndMigration() {
        val mk = adm.ec.features.player.MenuKeybinds
        val prevWd = mk.wardrobeKeybinds
        val prevLd = mk.loadoutKeybinds
        val prevPet = mk.petKeybinds
        val prevHotbar = mk.useHotbarBinds
        val prevEnabled = mk.enabled
        val kbNames = (1..12).map { "Loadout $it" } + (1..9).map { "Pet $it" } + (1..9).map { "Wardrobe $it" }
        val prevKeys = kbNames.associateWith { n ->
            (mk.settings.first { it.name == n } as adm.ec.settings.impl.KeybindSetting).value
        }

        adm.ec.features.ModuleManager.register(mk)
        val dir = java.nio.file.Files.createTempDirectory("ec-menukeybinds-test")
        try {
            val admDir = dir.resolve("adm")
            java.nio.file.Files.createDirectories(admDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "LD WD Pet Keybinds",
                    "enabled": true,
                    "settings": {
                      "Wardrobe Keybinds": true,
                      "Loadout Keybinds": true,
                      "Pet Keybinds": true,
                      "Use Hotbar Binds": false,
                      "Loadout 5": "key.keyboard.r",
                      "Loadout 12": "key.keyboard.equal",
                      "Pet 3": "key.keyboard.3"
                    }
                  }
                ]
                """.trimIndent(),
            )
            val count = adm.ec.features.ModuleManager.importLegacyConfig(dir)
            assertTrue(count >= 6, "Expected >=6 migrated MenuKeybinds settings, got $count")

            assertEquals(adm.ec.features.player.MenuKeybinds.MenuKind.WARDROBE, mk.detectMenu("armor sets"))
            assertEquals(adm.ec.features.player.MenuKeybinds.MenuKind.WARDROBE, mk.detectMenu("(1/2) equipment sets"))
            assertEquals(adm.ec.features.player.MenuKeybinds.MenuKind.LOADOUT, mk.detectMenu("(1/2) loadouts"))
            assertEquals(adm.ec.features.player.MenuKeybinds.MenuKind.PET, mk.detectMenu("(1/3) pets"))

            val kbType = com.mojang.blaze3d.platform.InputConstants.Type.KEYBOARD
            val mouseType = com.mojang.blaze3d.platform.InputConstants.Type.MOUSE
            assertEquals(4, mk.resolveTargetIndex(adm.ec.features.player.MenuKeybinds.MenuKind.LOADOUT, kbType, com.mojang.blaze3d.platform.InputConstants.KEY_R))
            assertEquals(11, mk.resolveTargetIndex(adm.ec.features.player.MenuKeybinds.MenuKind.LOADOUT, kbType, com.mojang.blaze3d.platform.InputConstants.KEY_EQUALS))
            assertEquals(2, mk.resolveTargetIndex(adm.ec.features.player.MenuKeybinds.MenuKind.PET, kbType, com.mojang.blaze3d.platform.InputConstants.KEY_3))
            // With Use Hotbar Binds disabled, unbound key returns null
            assertEquals(null, mk.resolveTargetIndex(adm.ec.features.player.MenuKeybinds.MenuKind.LOADOUT, kbType, com.mojang.blaze3d.platform.InputConstants.KEY_7))

            // Mouse bind matches MOUSE only, never KEYBOARD
            (mk.settings.first { it.name == "Loadout 1" } as adm.ec.settings.impl.KeybindSetting).value = mouseType.getOrCreate(3)
            assertEquals(0, mk.resolveTargetIndex(adm.ec.features.player.MenuKeybinds.MenuKind.LOADOUT, mouseType, 3))
            assertEquals(null, mk.resolveTargetIndex(adm.ec.features.player.MenuKeybinds.MenuKind.LOADOUT, kbType, 3))
        } finally {
            (mk.settings.first { it.name == "Wardrobe Keybinds" } as adm.ec.settings.impl.BooleanSetting).value = prevWd
            (mk.settings.first { it.name == "Loadout Keybinds" } as adm.ec.settings.impl.BooleanSetting).value = prevLd
            (mk.settings.first { it.name == "Pet Keybinds" } as adm.ec.settings.impl.BooleanSetting).value = prevPet
            (mk.settings.first { it.name == "Use Hotbar Binds" } as adm.ec.settings.impl.BooleanSetting).value = prevHotbar
            prevKeys.forEach { (n, k) -> (mk.settings.first { it.name == n } as adm.ec.settings.impl.KeybindSetting).value = k }
            mk.setEnabled(prevEnabled)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun playerDisplayHideMaskActionBarAndMigration() {
        val pd = adm.ec.features.player.PlayerDisplay
        val prevEnabled = pd.enabled
        val boolKeys = listOf("Hide Armor", "Hide Hearts", "Hide Food", "Hide XP Level", "Hide Hotbar", "Hide Health", "Hide Mana", "Hide Overflow Mana", "Hide Defense", "Hide Vitality")
        val prevBools = boolKeys.associateWith { n -> (pd.settings.first { it.name == n } as adm.ec.settings.impl.BooleanSetting).value }

        // Verify bit positions match io.github.aeterna.gui.HudKeys
        assertEquals(1, adm.ec.features.player.PlayerDisplay.MASK_ARMOR)
        assertEquals(2, adm.ec.features.player.PlayerDisplay.MASK_HEARTS)
        assertEquals(4, adm.ec.features.player.PlayerDisplay.MASK_FOOD)
        assertEquals(8, adm.ec.features.player.PlayerDisplay.MASK_XP)
        assertEquals(16, adm.ec.features.player.PlayerDisplay.MASK_HOTBAR)

        adm.ec.features.ModuleManager.register(pd)
        val dir = java.nio.file.Files.createTempDirectory("ec-pd-test")
        try {
            val admDir = dir.resolve("adm")
            java.nio.file.Files.createDirectories(admDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "Player Display",
                    "enabled": true,
                    "settings": {
                      "Hide Armor": true,
                      "Hide Food": true,
                      "Hide Defense": true
                    }
                  }
                ]
                """.trimIndent(),
            )
            val count = adm.ec.features.ModuleManager.importLegacyConfig(dir)
            assertTrue(count >= 3, "Expected >=3 migrated PlayerDisplay settings, got $count")
            assertEquals(
                adm.ec.features.player.PlayerDisplay.MASK_ARMOR or adm.ec.features.player.PlayerDisplay.MASK_FOOD,
                pd.vanillaHideMask(),
            )

            val filtered = pd.filterActionBarPlain("2,450/2,450❤     1,340❈ Defense     1,820/2,000✎ Mana")
            assertFalse(filtered.contains("Defense"), "Expected Defense stripped, got: $filtered")
            assertTrue(filtered.contains("2,450/2,450❤"))
            assertTrue(filtered.contains("1,820/2,000✎ Mana"))
        } finally {
            prevBools.forEach { (n, v) -> (pd.settings.first { it.name == n } as adm.ec.settings.impl.BooleanSetting).value = v }
            pd.setEnabled(prevEnabled)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun eventBusExactPacketDispatchPriorityMergeAndCancel() {
        val owner = Any()
        val order = ArrayList<String>()
        val pingPkt = net.minecraft.network.protocol.common.ClientboundPingPacket(7)
        val pongPkt = net.minecraft.network.protocol.ping.ClientboundPongResponsePacket(123L)
        try {
            // Superclass HIGHEST listener runs before exact NORMAL listener
            owner.onReceive<net.minecraft.network.protocol.Packet<*>>(priority = adm.ec.events.core.EventPriority.HIGHEST) {
                order += "super-high"
            }
            owner.onReceive<net.minecraft.network.protocol.common.ClientboundPingPacket>(priority = adm.ec.events.core.EventPriority.NORMAL) { ev ->
                order += "exact-normal"
                ev.cancel()
            }
            owner.onReceive<net.minecraft.network.protocol.common.ClientboundPingPacket>(priority = adm.ec.events.core.EventPriority.LOW) {
                order += "exact-low"
            }
            assertTrue(adm.ec.events.core.EventBus.wantsReceivePacket(pingPkt))
            val cancelled = adm.ec.events.core.EventBus.postPacketReceive(pingPkt)
            assertTrue(cancelled)
            assertEquals(listOf("super-high", "exact-normal"), order)

            order.clear()
            adm.ec.events.core.EventBus.removeOwner(owner)
            owner.onReceive<net.minecraft.network.protocol.common.ClientboundPingPacket> { order += "ping-only" }
            assertTrue(adm.ec.events.core.EventBus.wantsReceivePacket(pingPkt))
            assertFalse(adm.ec.events.core.EventBus.wantsReceivePacket(pongPkt))
            assertFalse(adm.ec.events.core.EventBus.postPacketReceive(pongPkt))
            assertTrue(order.isEmpty())
        } finally {
            adm.ec.events.core.EventBus.removeOwner(owner)
        }
    }

    private object GateStateTestEvent : adm.ec.events.core.Event

    @Test
    fun gateStateFiltersListenersAndFiresOnOpened() {
        val owner = Any()
        val prevMask = adm.ec.events.core.GateState.computed
        var hits = 0
        var openedSeen = 0L
        try {
            adm.ec.events.core.GateState.setMaskForTest(0L)
            adm.ec.events.core.GateState.onOpened { openedSeen = openedSeen or it }
            owner.on<GateStateTestEvent>(gate = adm.ec.events.core.GateState.F7_P3) { hits++ }

            assertFalse(adm.ec.events.core.EventBus.hasListeners(GateStateTestEvent::class.java))
            adm.ec.events.core.EventBus.post(GateStateTestEvent)
            assertEquals(0, hits)

            adm.ec.events.core.GateState.setMaskForTest(adm.ec.events.core.GateState.DUNGEON or adm.ec.events.core.GateState.F7 or adm.ec.events.core.GateState.F7_P3)
            assertTrue((openedSeen and adm.ec.events.core.GateState.F7_P3) != 0L)
            adm.ec.events.core.EventBus.post(GateStateTestEvent)
            assertEquals(1, hits)

            adm.ec.events.core.GateState.setMaskForTest(0L)
            adm.ec.events.core.EventBus.post(GateStateTestEvent)
            assertEquals(1, hits)
        } finally {
            adm.ec.events.core.EventBus.removeOwner(owner)
            adm.ec.events.core.GateState.setMaskForTest(prevMask)
        }
    }

    @Test
    fun activeFreshgineerFeaturesContainNoShadowedDuplicates() {
        val ids = adm.Adm.features.map { it.id }.toSet()
        assertEquals(15, adm.Adm.features.size)
        for (shadowed in listOf("etherwarp", "clutter", "map", "puzzles", "devices", "animations", "secrets", "waypoints", "leapmenu", "party")) {
            assertFalse(shadowed in ids, "Shadowed Freshgineer feature '$shadowed' should not be active in Adm.features")
        }
        assertTrue("splits" in ids && "termsolver" in ids && "performance" in ids && "screens" in ids && "fastlaunch" in ids)
    }

    @Test
    fun ecHudSetsOwnerModuleAndManagedByRetainedCache() {
        val mod = object : adm.ec.features.Module("RetainedCacheProbe") {
            val h = HUD("Probe HUD", toggleable = true) { 0 to 0 }
        }
        assertTrue(mod.h.ownerModule === mod)
        val kit = HudEngine.byKey("ec_retainedcacheprobe.probe_hud")
        assertNotNull(kit)
        assertTrue(kit.managedByRetainedCache)
        assertEquals(null, kit.live)
        HudEngine.all.remove(kit)
    }

    @Test
    fun etherwarpOpacityPercentScaleAndLeavesRules() {
        val ew = adm.ec.features.player.Etherwarp
        val fillSetting = ew.settings.first { it.name == "Fill Opacity" } as adm.ec.settings.impl.NumberSetting<*>
        val lineSetting = ew.settings.first { it.name == "Outline Opacity" } as adm.ec.settings.impl.NumberSetting<*>
        assertEquals(0.0, fillSetting.min)
        assertEquals(100.0, fillSetting.max)
        assertEquals(0.0, lineSetting.min)
        assertEquals(100.0, lineSetting.max)

        assertEquals(0.0f, ew.opacityToAlpha(0.0), 0.001f)
        assertEquals(0.5f, ew.opacityToAlpha(50.0), 0.001f)
        assertEquals(1.0f, ew.opacityToAlpha(100.0), 0.001f)

        // Leaves are solid Etherwarp targets; decorative cover above them is passable headroom
        assertTrue(com.engineerclient.misc.TeleportLaw.isSolid("oak_leaves"))
        assertTrue(com.engineerclient.misc.TeleportLaw.isSolid("dark_oak_leaves"))
        assertFalse(com.engineerclient.misc.TeleportLaw.isSolid("moss_carpet"))
        assertFalse(com.engineerclient.misc.TeleportLaw.isSolid("snow"))
        assertFalse(com.engineerclient.misc.TeleportLaw.isSolid("vine"))
        assertFalse(com.engineerclient.misc.TeleportLaw.isSolid("leaf_litter"))
    }

    @Test
    fun performanceTopSlowSumsMatchesFullSort() {
        val rng = java.util.Random(42L)
        for (count in intArrayOf(1, 5, 50, 100, 1000, 5000)) {
            val values = LongArray(count) { rng.nextInt(50_000_000).toLong() + 1L }
            val sorted = values.copyOf()
            java.util.Arrays.sort(sorted)
            val slow1 = (count / 100).coerceAtLeast(1)
            val slow01 = (count / 1000).coerceAtLeast(1)
            var expected1 = 0L
            for (i in (count - slow1) until count) expected1 += sorted[i]
            var expected01 = 0L
            for (i in (count - slow01) until count) expected01 += sorted[i]
            val (actual1, actual01) = Performance.topSlowSums(values, count, slow1, slow01)
            assertEquals(expected1, actual1, "sum1 mismatch for count=$count")
            assertEquals(expected01, actual01, "sum01 mismatch for count=$count")
        }
    }

    @Test
    fun dungeonRoomCoordsRoundTripAcrossAllRotations() {
        val data = adm.ec.skyblock.RoomData(
            name = "TestRoom",
            type = adm.ec.skyblock.RoomType.NORMAL,
            shape = adm.ec.skyblock.RoomShape.SHAPE_1X2,
            secrets = 3,
        )
        val probeRel = net.minecraft.core.BlockPos(7, 72, 13)
        val probeVec = net.minecraft.world.phys.Vec3(7.5, 72.25, 13.75)
        for (rot in listOf(
            adm.ec.skyblock.RoomRotation.SOUTH,
            adm.ec.skyblock.RoomRotation.WEST,
            adm.ec.skyblock.RoomRotation.NORTH,
            adm.ec.skyblock.RoomRotation.EAST,
        )) {
            val room = adm.ec.skyblock.DungeonRoom("TestRoom", data, rotation = rot)
            room.gridTiles.add(adm.ec.utils.IVec2(1, 2))
            room.gridTiles.add(adm.ec.utils.IVec2(2, 2))
            val real = room.getRealCoords(probeRel)
            val back = room.getRelativeCoords(real)
            assertEquals(probeRel, back, "BlockPos round-trip failed for $rot")

            val realV = room.getRealCoords(probeVec)
            val backV = room.getRelativeCoords(realV)
            assertEquals(probeVec.x, backV.x, 1e-6, "Vec3 x round-trip failed for $rot")
            assertEquals(probeVec.y, backV.y, 1e-6, "Vec3 y round-trip failed for $rot")
            assertEquals(probeVec.z, backV.z, 1e-6, "Vec3 z round-trip failed for $rot")
        }
    }

    @Test
    fun slotBindsSupportsManyToOneInventoryToHotbar() {
        val sb = adm.ec.features.player.SlotBinds
        val links = mutableMapOf(36 to 9, 9 to 36) // legacy bidirectional link
        assertTrue(sb.normalizeLinks(links))
        assertEquals(mapOf(9 to 36), links)

        sb.toggleBind(links, 10, 36)
        sb.toggleBind(links, 36, 11)
        assertEquals(36, links[9])
        assertEquals(36, links[10])
        assertEquals(36, links[11])
        assertEquals(3, links.size)
        assertNotNull(sb.resolvePartner(links, 36))

        // Toggle off single inv->hotbar link without removing siblings
        sb.toggleBind(links, 10, 36)
        assertEquals(null, links[10])
        assertEquals(36, links[9])
        assertEquals(36, links[11])

        // Clearing hotbar slot removes all links pointing to it
        sb.toggleBind(links, 36, 36)
        assertTrue(links.isEmpty())
    }

    @Test
    fun keybindsCommandBindsRoundTripThroughSettings() {
        val kb = adm.features.keybinds.Keybinds
        val prev = kb.commandBinds.toList()
        val prevEnabled = kb.enabled
        try {
            kb.commandBinds.clear()
            kb.commandBinds.add(adm.features.keybinds.CommandBind("/p list", 71, false))
            kb.commandBinds.add(adm.features.keybinds.CommandBind("warp dungeon_hub", 4, true))
            val store = kb.settings.getValue("commandBinds")
            val encoded = store.write()
            kb.commandBinds.clear()
            assertTrue(kb.commandBinds.isEmpty())
            store.read(encoded)
            assertEquals(2, kb.commandBinds.size)
            assertEquals("/p list", kb.commandBinds[0].command)
            assertEquals(71, kb.commandBinds[0].code)
            assertFalse(kb.commandBinds[0].mouse)
            assertEquals("warp dungeon_hub", kb.commandBinds[1].command)
            assertEquals(4, kb.commandBinds[1].code)
            assertTrue(kb.commandBinds[1].mouse)
        } finally {
            kb.enabled = prevEnabled
            kb.commandBinds.clear()
            kb.commandBinds.addAll(prev)
        }
    }

    @Test
    fun boulderSolutionsResourceLoadsValidPatterns() {
        val stream = FeaturesTest::class.java.getResourceAsStream("/assets/engineerclient/puzzles/boulder-solutions.json")
        assertNotNull(stream, "boulder-solutions.json must be on classpath")
        val text = stream.bufferedReader().use { it.readText() }
        val json = com.google.gson.JsonParser.parseString(text).asJsonObject
        assertTrue(json.size() >= 8, "expected at least 8 boulder patterns, got ${json.size()}")
        for ((pattern, steps) in json.entrySet()) {
            assertTrue(pattern.length >= 6, "unexpected boulder pattern key '$pattern'")
            assertTrue(steps.isJsonArray && steps.asJsonArray.size() > 0, "empty solution for $pattern")
        }
    }

    @Test
    fun menuSearchFindsBuriedEcSubsettings() {
        val hadTickEnd = adm.ec.events.core.EventBus.hasListeners(adm.ec.events.TickEvent.End::class.java)
        val animMod = com.engineerclient.render.ItemAnimations
        val visMod = com.engineerclient.render.Visibility
        val animFeat = object : adm.kit.Feature("test_anim_search", true) {}
        val visFeat = object : adm.kit.Feature("test_vis_search", true) {}
        val prevAnim = adm.kit.menu.MenuHost.editors.put(animFeat.id, adm.ec.features.EcModuleEditor(animMod))
        val prevVis = adm.kit.menu.MenuHost.editors.put(visFeat.id, adm.ec.features.EcModuleEditor(visMod))
        try {
            val animEntry = adm.kit.menu.Layout.Entry(animMod.name, feature = animFeat)
            val visEntry = adm.kit.menu.Layout.Entry(visMod.name, feature = visFeat)
            val m1 = adm.kit.menu.MenuSearch.match(animEntry, "Sword Blocking")
            assertNotNull(m1, "MenuSearch must find 'Sword Blocking' inside ItemAnimations")
            assertTrue(m1.matchedSettings.any { it.contains("Sword Blocking", ignoreCase = true) })

            val m2 = adm.kit.menu.MenuSearch.match(visEntry, "Explosion")
            assertNotNull(m2, "MenuSearch must find explosion particle toggle inside Visibility")
            assertTrue(m2.matchedSettings.any { it.contains("Explosion", ignoreCase = true) })
        } finally {
            if (prevAnim != null) adm.kit.menu.MenuHost.editors[animFeat.id] = prevAnim else adm.kit.menu.MenuHost.editors.remove(animFeat.id)
            if (prevVis != null) adm.kit.menu.MenuHost.editors[visFeat.id] = prevVis else adm.kit.menu.MenuHost.editors.remove(visFeat.id)
            if (!hadTickEnd) adm.ec.events.core.EventBus.removeOwner(visMod)
        }
    }

    @Test
    fun coreFiresRunChangedWhenLeavingFinishedDungeon() {
        val prevLive = adm.line.Encoder.live
        adm.line.Encoder.live = false
        var calls = 0
        var active = true
        adm.line.Run.onChange { if (active) calls++ }
        try {
            adm.line.Core.reset()
            adm.line.Core.read(1, adm.line.SessionLocation("m1", "SKYBLOCK", "s1", "dungeon", "The Catacombs"))
            adm.line.Run.timeline += adm.line.Moment(10, 500L, "open")
            adm.line.Run.timeline += adm.line.Moment(100, 5000L, "end")
            assertTrue(adm.line.Run.over)
            assertTrue(adm.line.Run.here)

            val before = calls
            adm.line.Core.read(2, adm.line.SessionLocation("h1", "SKYBLOCK", "hub1", "hub", "Hub"))
            assertFalse(adm.line.Run.here)
            assertTrue(calls > before, "Core must fire Run.changed() when leaving a finished dungeon")
        } finally {
            active = false
            adm.line.Core.reset()
            adm.line.Encoder.live = prevLive
        }
    }

    @Test
    fun colorIsMutableViaSetFromAndDungeonClassIncludesSectionSign() {
        val c = adm.ec.utils.Color(0xFF112233.toInt())
        val other = adm.ec.utils.Color(0xCC445566.toInt())
        c.setFrom(other)
        assertEquals(0xCC445566.toInt(), c.rgba)
        assertEquals(0x44, c.red)
        assertEquals(0x55, c.green)
        assertEquals(0x66, c.blue)

        assertTrue(adm.ec.skyblock.DungeonClass.MAGE.colorCode.startsWith("§"))
        assertFalse(adm.ec.skyblock.DungeonClass.MAGE.colorCode.startsWith("§§"))
        assertEquals("§b", adm.ec.skyblock.DungeonClass.MAGE.colorCode)
    }

    @Test
    fun serverUtilsTickMarkerAdvancesAndRefillsClickLimit() {
        val su = adm.ec.utils.ServerUtils
        val owner = Any()
        var serverTickEvents = 0
        try {
            su.reset()
            assertEquals(0L, su.serverTicks)
            assertFalse(su.isTickMarker(net.minecraft.network.protocol.common.ClientboundPingPacket(0)))
            assertTrue(su.isTickMarker(net.minecraft.network.protocol.common.ClientboundPingPacket(42)))

            owner.on<adm.ec.events.TickEvent.Server> { serverTickEvents++ }
            su.onPing(100)
            assertEquals(2, su.pingTicks)
            assertEquals(2, su.lowestPingTicks)

            su.onServerTickPacket(net.minecraft.network.protocol.common.ClientboundPingPacket(1))
            assertEquals(1L, su.serverTicks)
            assertEquals(1L, su.serverTick)
            assertTrue(su.arrivedMs > 0L)
            assertEquals(1, serverTickEvents)

            val cw = com.engineerclient.terminals.ClickWindow()
            repeat(5) { cw.sent(1); cw.pling(1) }
            assertTrue(cw.full(1), "ClickWindow must block after 5 clicks on tick 1")
            assertFalse(cw.full(11), "ClickWindow must unblock after 10 server ticks")
        } finally {
            adm.ec.events.core.EventBus.removeOwner(owner)
            su.reset()
        }
    }

    @Test
    fun eventBusUnwrapsBundlePackets() {
        val owner = Any()
        val seenIds = mutableListOf<Int>()
        try {
            owner.onReceive<net.minecraft.network.protocol.common.ClientboundPingPacket> {
                seenIds.add(id)
            }
            val bundle = net.minecraft.network.protocol.game.ClientboundBundlePacket(
                listOf(
                    net.minecraft.network.protocol.common.ClientboundPingPacket(7),
                    net.minecraft.network.protocol.common.ClientboundPingPacket(13),
                )
            )
            assertTrue(adm.ec.events.core.EventBus.wantsReceivePacket(bundle))
            adm.ec.events.core.EventBus.postPacketReceive(bundle)
            assertEquals(listOf(7, 13), seenIds)
        } finally {
            adm.ec.events.core.EventBus.removeOwner(owner)
        }
    }

    @Test
    fun deadPlayersTracksDeathReviveAndReset() {
        val dp = com.engineerclient.DeadPlayers
        try {
            dp.clear()
            assertFalse(dp.isDead("TestPlayer"))
            dp.markDead("TestPlayer")
            assertTrue(dp.isDead("testplayer"))
            dp.markAlive("TESTPLAYER")
            assertFalse(dp.isDead("TestPlayer"))
            dp.markDead("AnotherPlayer")
            dp.clear()
            assertFalse(dp.isDead("AnotherPlayer"))
        } finally {
            dp.clear()
        }
    }

    @Test
    fun locationUtilsSimOverrideWorks() {
        val prevArea = adm.ec.skyblock.LocationUtils.simOverrideArea
        val prevSb = adm.ec.skyblock.LocationUtils.simOverrideSkyblock
        try {
            adm.ec.skyblock.LocationUtils.setSimOverride(adm.ec.skyblock.Island.Dungeon, true)
            assertEquals(adm.ec.skyblock.Island.Dungeon, adm.ec.skyblock.LocationUtils.currentArea)
            assertTrue(adm.ec.skyblock.LocationUtils.isInSkyblock)

            adm.ec.skyblock.LocationUtils.setSimOverride(null, null)
            assertFalse(adm.ec.skyblock.LocationUtils.simOverrideArea != null)
        } finally {
            adm.ec.skyblock.LocationUtils.setSimOverride(prevArea, prevSb)
        }
    }

    @Test
    fun dungeonWaypointsJsonRoundTrip() {
        val hadTickEnd = adm.ec.events.core.EventBus.hasListeners(adm.ec.events.TickEvent.End::class.java)
        val dw = adm.ec.features.dungeon.DungeonWaypoints
        val snapshot = dw.toJson()
        try {
            val sample = """
                {
                  "rooms": {
                    "Dino": [
                      { "x": 3.0, "y": 70.0, "z": 5.0, "color": -11141121, "filled": true, "depth": false, "sizeX": 1.0, "sizeY": 1.0, "sizeZ": 1.0, "type": "SECRET", "title": "Chest" }
                    ]
                  },
                  "boss": [
                    { "x": 54.0, "y": 64.0, "z": 100.0, "color": -16711936, "filled": false, "depth": true, "sizeX": 2.0, "sizeY": 2.0, "sizeZ": 2.0, "type": "NORMAL", "title": "Pad" }
                  ]
                }
            """.trimIndent()
            dw.fromJson(sample)
            val dino = dw.waypointsForRoom("Dino")
            assertEquals(1, dino.size)
            assertEquals("Chest", dino[0].title)
            assertEquals(adm.ec.features.dungeon.DungeonWaypoints.WaypointType.SECRET, dino[0].type)
            val reencoded = dw.toJson()
            assertTrue(reencoded.contains("\"Dino\""))
            assertTrue(reencoded.contains("\"Pad\""))
        } finally {
            dw.fromJson(snapshot)
            if (!hadTickEnd) adm.ec.events.core.EventBus.removeOwner(dw)
        }
    }

    @Test
    fun f7BossAndP3ProgressResetCleanly() {
        com.engineerclient.dungeon.F7Boss.init()
        try {
            com.engineerclient.terminals.P3Progress.reset()
            assertFalse(com.engineerclient.terminals.P3Progress.running)
            assertEquals(1, com.engineerclient.terminals.P3Progress.section)
            adm.ec.events.core.EventBus.post(adm.ec.events.LevelEvent.Load(null))
            assertEquals(adm.ec.skyblock.M7Phases.Unknown, com.engineerclient.dungeon.F7Boss.phase)
            assertFalse(com.engineerclient.dungeon.F7Boss.coreOpen)
            assertFalse(com.engineerclient.dungeon.F7Boss.ended)
        } finally {
            adm.ec.events.core.EventBus.removeOwner(com.engineerclient.dungeon.F7Boss)
        }
    }

    @Test
    fun dungeonPartyParsesAllHypixelTabFormats() {
        val dp = adm.line.DungeonParty
        try {
            dp.reset()
            dp.readTabLine("[245] PlayerA (Mage XL)")
            dp.readTabLine("[120] [MVP+] PlayerB ⚚ (Archer 35)")
            dp.readTabLine("[90] PlayerC (DEAD)")
            dp.readTabLine("[10] GhostSlot (EMPTY)")
            dp.readTabLine("Shadow Assassin 1.2M❤")
            dp.readTabLine("Deaths: (1)")

            assertEquals(3, dp.members.size)
            assertEquals("Mage", dp.find("playera")?.clazz)
            assertEquals(40, dp.find("PlayerA")?.level)
            assertEquals("Archer", dp.find("PLAYERB")?.clazz)
            assertEquals(35, dp.find("PlayerB")?.level)
            assertTrue(dp.find("PlayerC")?.dead == true)
            assertEquals(null, dp.find("GhostSlot"))
        } finally {
            dp.reset()
        }
    }

    @Test
    fun dungeonMapCalibrateIgnoresGreenCheckmarks() {
        val tracker = adm.ec.features.map.DungeonMapItemTracker
        try {
            tracker.reset()
            val colors = ByteArray(128 * 128)
            // Small green checkmark cluster near top-left (should NOT break calibration)
            for (z in 6..9) for (x in 6..9) colors[z * 128 + x] = 30
            // Real 16x16 Entrance room square at (45, 25)
            for (z in 25..40) for (x in 45..60) colors[z * 128 + x] = 30
            assertTrue(tracker.calibrate(colors))
        } finally {
            tracker.reset()
        }
    }

    @Test
    fun dungeonMapTeammateFilterExcludesMobsEvenWhenPartyEmpty() {
        val map = adm.ec.features.map.DungeonMap
        val v2Npc = java.util.UUID.fromString("00000000-0000-2000-8000-000000000001")
        val v4Other = java.util.UUID.fromString("11111111-1111-4111-8111-111111111111")
        val v4Mate = java.util.UUID.fromString("22222222-2222-4222-8222-222222222222")

        // When party is empty, nobody non-self may be rendered as a teammate
        assertFalse(map.isValidTeammatePlayer(v4Mate, "Teammate", emptyMap()))
        assertFalse(map.isValidTeammatePlayer(v2Npc, "Shadow Assassin", emptyMap()))

        val party = mapOf("Teammate" to adm.line.DungeonParty.Member("Teammate", "Mage", 40, false))
        assertTrue(map.isValidTeammatePlayer(v4Mate, "teammate", party))
        assertFalse(map.isValidTeammatePlayer(v2Npc, "Teammate", party))
        assertFalse(map.isValidTeammatePlayer(v4Other, "RandomNPC", party))
    }

    @Test
    fun highlightModuleDelegatesThroughBridge() {
        val real = adm.ec.features.dungeon.Highlight
        val bridge = adm.ec.features.impl.dungeon.Highlight
        val prevEn = real.enabled
        val prevHide = real.hideNonStarred.value
        try {
            real.setEnabled(true)
            assertTrue(bridge.enabled)
            real.hideNonStarred.value = true
            assertTrue(bridge.hidesNonStarred())
            real.setEnabled(false)
            assertFalse(bridge.enabled)
            assertFalse(bridge.hidesNonStarred())
        } finally {
            real.hideNonStarred.value = prevHide
            real.setEnabled(prevEn)
        }
    }

    @Test
    fun cameraRidingBridgeSyncsFixes() {
        val cam = adm.ec.features.player.Camera
        val bridge = adm.ec.features.impl.render.Camera
        val fixSetting = cam.settings.first { it.name == "Fix Riding Camera" } as adm.ec.settings.impl.BooleanSetting
        val delaySetting = cam.settings.first { it.name == "Riding Input Delay Fix" } as adm.ec.settings.impl.BooleanSetting
        val prevEn = cam.enabled
        val prevFix = fixSetting.value
        val prevDelay = delaySetting.value
        try {
            fixSetting.value = true
            delaySetting.value = true
            cam.setEnabled(true)
            assertTrue(bridge.enabled)
            assertTrue(bridge.fixRidingCamera)
            assertTrue(bridge.ridingInputDelayFix)
            cam.setEnabled(false)
            assertFalse(bridge.enabled)
            assertFalse(bridge.fixRidingCamera)
            assertFalse(bridge.ridingInputDelayFix)
        } finally {
            fixSetting.value = prevFix
            delaySetting.value = prevDelay
            cam.setEnabled(prevEn)
        }
    }

    @Test
    fun menuHostOnlyHasColumnsAndPanelAndFallsBackLegacyIds() {
        val prevActive = adm.kit.menu.MenuHost.active.id
        val prevUi = adm.kit.Settings.ui.get("menu")?.deepCopy()
        val prevLayout = adm.features.admmeta.MenuSettings.layout
        try {
            assertEquals(listOf("columns", "panel"), adm.kit.menu.MenuHost.menus.map { it.id })
            val layoutSetting = adm.features.admmeta.MenuSettings.settings["layout"]!!
            assertEquals(listOf("columns", "panel"), layoutSetting.options)

            if (adm.kit.menu.MenuHost.active.id == "columns") {
                adm.kit.menu.MenuHost.use("panel", save = false)
            }
            adm.kit.menu.MenuHost.use("columns", save = false)
            assertEquals("columns", adm.kit.menu.MenuHost.active.id)
            assertEquals("columns", adm.kit.Settings.ui.get("menu")?.asString)
            assertEquals("columns", adm.features.admmeta.MenuSettings.layout)

            adm.kit.menu.MenuHost.cycle()
            assertEquals("panel", adm.kit.menu.MenuHost.active.id)
            assertEquals("panel", adm.kit.Settings.ui.get("menu")?.asString)
            assertEquals("panel", adm.features.admmeta.MenuSettings.layout)

            adm.kit.menu.MenuHost.cycle()
            assertEquals("columns", adm.kit.menu.MenuHost.active.id)

            // Removed classic UI IDs fall back cleanly to columns
            for (legacy in listOf("engineerclient", "classic", "legacy")) {
                adm.kit.menu.MenuHost.use("panel", save = false)
                adm.kit.menu.MenuHost.use(legacy, save = false)
                assertEquals("columns", adm.kit.menu.MenuHost.active.id)
                assertEquals("columns", adm.kit.Settings.ui.get("menu")?.asString)
                assertEquals("columns", adm.features.admmeta.MenuSettings.layout)
            }
        } finally {
            adm.kit.menu.MenuHost.use(prevActive, save = false)
            @Suppress("UNCHECKED_CAST")
            (adm.features.admmeta.MenuSettings.settings["layout"] as? adm.kit.Setting<String>)?.value = prevLayout
            if (prevUi != null) adm.kit.Settings.ui.add("menu", prevUi) else adm.kit.Settings.ui.remove("menu")
        }
    }

    @Test
    fun unifiedTabsPlaceHighlightGyroAndPetCorrectly() {
        adm.ec.features.ModuleManager.register(
            adm.ec.features.dungeon.Highlight,
            adm.ec.features.player.GyroWand,
            adm.ec.features.player.PetDisplay,
        )
        val tabs = adm.ec.features.ModuleManager.buildUnifiedTabs(emptyList())
        val dungeon = tabs.first { it.name == "Dungeon" }.entries.map { it.name }
        val player = tabs.first { it.name == "Player" }.entries.map { it.name }
        assertTrue("Highlight" in dungeon, "Expected Highlight in Dungeon tab, got $dungeon")
        assertTrue("GyroWand" in player, "Expected GyroWand in Player tab, got $player")
        assertTrue("PetDisplay" in player, "Expected PetDisplay in Player tab, got $player")
    }

    @Test
    fun numberSettingSetFromDoubleCoercesIntWithoutClassCast() {
        val intSetting = adm.ec.settings.impl.NumberSetting("Test Int", 5, 0..100, 1)
        intSetting.setFromDouble(42.7)
        assertEquals(43, intSetting.value)
        intSetting.setFromDouble(999.0)
        assertEquals(100, intSetting.value)
        intSetting.setFromDouble(-5.0)
        assertEquals(0, intSetting.value)
    }

    @Test
    fun leapOrderCustomReadsAndUpdatesRealLeapMenuSorting() {
        val prev = adm.ec.features.dungeon.LeapMenu.sorting.value
        try {
            adm.ec.features.dungeon.LeapMenu.sorting.value = adm.ec.features.dungeon.LeapMenu.Sorting.CLASS
            assertFalse(com.engineerclient.misc.LeapOrder.custom)
            adm.ec.features.dungeon.LeapMenu.sorting.value = adm.ec.features.dungeon.LeapMenu.Sorting.CUSTOM
            assertTrue(com.engineerclient.misc.LeapOrder.custom)
        } finally {
            adm.ec.features.dungeon.LeapMenu.sorting.value = prev
        }
    }

    @Test
    fun implBridgesHaveNoDummyModulesOrDuplicateEnums() {
        val implDir = java.nio.file.Path.of("src/ec/core/features/impl")
        assertTrue(java.nio.file.Files.isDirectory(implDir), "Missing $implDir")
        val dummyModuleRe = Regex("""object\s+\w+\s*:\s*Module\(""")
        val enumRe = Regex("""\benum\s+class\s+""")
        val files = java.nio.file.Files.walk(implDir).use { stream ->
            stream.filter { it.toString().endsWith(".kt") }.toList()
        }
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val text = java.nio.file.Files.readString(file)
            assertFalse(dummyModuleRe.containsMatchIn(text), "Dummy : Module(...) bridge found in $file")
            assertFalse(enumRe.containsMatchIn(text), "Duplicate enum class found in $file")
        }

        // Verify live delegation on key impl bridges (restoring enabled state afterwards).
        val prevBpf = adm.ec.features.dungeon.BetterPartyFinder.enabled
        val prevDw = adm.ec.features.dungeon.DungeonWaypoints.enabled
        val prevDh = adm.ec.features.dungeon.DoorHighlight.enabled
        val prevMimic = adm.ec.features.dungeon.Mimic.enabled
        val prevInv = adm.ec.features.dungeon.InvincibilityTimer.enabled
        val prevPet = adm.ec.features.player.PetDisplay.enabled
        val prevPlayer = adm.ec.features.player.PlayerDisplay.enabled
        val prevEther = adm.ec.features.player.Etherwarp.enabled
        val prevSplits = adm.features.splits.Splits.enabled
        try {
            adm.ec.features.dungeon.BetterPartyFinder.setEnabled(true)
            assertTrue(adm.ec.features.impl.dungeon.BetterPartyFinder.enabled)
            assertTrue(adm.ec.features.impl.dungeon.BetterPartyFinder.settings === adm.ec.features.dungeon.BetterPartyFinder.settings)

            adm.ec.features.dungeon.DungeonWaypoints.setEnabled(true)
            assertTrue(adm.ec.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints.enabled)
            assertTrue(adm.ec.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints.settings === adm.ec.features.dungeon.DungeonWaypoints.settings)

            adm.ec.features.dungeon.DoorHighlight.setEnabled(true)
            assertTrue(adm.ec.features.impl.dungeon.DoorHighlight.enabled)
            assertTrue(adm.ec.features.impl.dungeon.DoorHighlight.settings === adm.ec.features.dungeon.DoorHighlight.settings)

            adm.ec.features.dungeon.Mimic.setEnabled(true)
            assertTrue(adm.ec.features.impl.dungeon.Mimic.enabled)
            assertTrue(adm.ec.features.impl.dungeon.Mimic.settings === adm.ec.features.dungeon.Mimic.settings)

            adm.ec.features.dungeon.InvincibilityTimer.setEnabled(true)
            assertTrue(adm.ec.features.impl.dungeon.InvincibilityTimer.enabled)
            assertTrue(adm.ec.features.impl.dungeon.InvincibilityTimer.settings === adm.ec.features.dungeon.InvincibilityTimer.settings)

            adm.ec.features.player.PetDisplay.setEnabled(true)
            assertTrue(adm.ec.features.impl.skyblock.PetDisplay.enabled)
            assertTrue(adm.ec.features.impl.skyblock.PetDisplay.settings === adm.ec.features.player.PetDisplay.settings)

            adm.ec.features.player.PlayerDisplay.setEnabled(true)
            assertTrue(adm.ec.features.impl.skyblock.PlayerDisplay.enabled)
            assertTrue(adm.ec.features.impl.skyblock.PlayerDisplay.settings === adm.ec.features.player.PlayerDisplay.settings)

            adm.ec.features.player.Etherwarp.setEnabled(true)
            assertTrue(adm.ec.features.impl.render.Etherwarp.enabled)
            assertTrue(adm.ec.features.impl.render.Etherwarp.settings === adm.ec.features.player.Etherwarp.settings)

            adm.features.splits.Splits.enabled = true
            assertTrue(adm.ec.features.impl.skyblock.Splits.enabled)
            adm.features.splits.Splits.enabled = false
            assertFalse(adm.ec.features.impl.skyblock.Splits.enabled)
        } finally {
            adm.ec.features.dungeon.BetterPartyFinder.setEnabled(prevBpf)
            adm.ec.features.dungeon.DungeonWaypoints.setEnabled(prevDw)
            adm.ec.features.dungeon.DoorHighlight.setEnabled(prevDh)
            adm.ec.features.dungeon.Mimic.setEnabled(prevMimic)
            adm.ec.features.dungeon.InvincibilityTimer.setEnabled(prevInv)
            adm.ec.features.player.PetDisplay.setEnabled(prevPet)
            adm.ec.features.player.PlayerDisplay.setEnabled(prevPlayer)
            adm.ec.features.player.Etherwarp.setEnabled(prevEther)
            adm.features.splits.Splits.enabled = prevSplits
        }
    }

    @Test
    fun leapScalePlaceholderAndInvincibilityResetWorkWithoutReflection() {
        val prevScale = adm.ec.features.dungeon.LeapMenu.renderScale.value
        try {
            adm.ec.features.dungeon.LeapMenu.renderScale.value = 1.35f
            assertEquals(1.35f, com.engineerclient.misc.LeapScale.get(), 1e-4f)
            adm.ec.features.dungeon.LeapMenu.renderScale.value = 0.85f
            assertEquals(0.85f, com.engineerclient.misc.LeapScale.get(), 1e-4f)
        } finally {
            adm.ec.features.dungeon.LeapMenu.renderScale.value = prevScale
        }

        val str = adm.ec.settings.impl.StringSetting("Test Placeholder", "", placeholder = "old")
        str.placeholder = "PB 42.50"
        assertEquals("PB 42.50", str.placeholder)

        // Verify MasksUsed.resetTimers() delegates cleanly to InvincibilityTimer.resetTimers()
        com.engineerclient.misc.MasksUsed.markUsed(0)
        com.engineerclient.misc.MasksUsed.resetTimers()

        // Verify EngineerClient.safely swallows repeated exceptions without crashing
        repeat(10) {
            com.engineerclient.EngineerClient.safely("test_safely_suppress") {
                throw IllegalStateException("expected test failure")
            }
        }
    }

    @Test
    fun fullLegacyImportAliasesSelectorsTypeGuardsKeybindsAndSplits() {
        val highlight = adm.ec.features.dungeon.Highlight
        val prevHlEnabled = highlight.enabled
        val prevHideNonStarred = highlight.settings.firstOrNull { it.name == "Hide Non-Starred Names" }
            ?.let { (it as adm.ec.settings.impl.BooleanSetting).value } ?: false

        val itemAnimMod = object : adm.ec.features.Module("Item Animations", adm.ec.features.Category.RENDER) {
            val blocking = +adm.ec.settings.impl.BooleanSetting("Sword Blocking (1.8)", false)
        }
        val mapMod = object : adm.ec.features.Module("Dungeon Map", adm.ec.features.Category.DUNGEON) {
            val hideInBoss = +adm.ec.settings.impl.BooleanSetting("Hide In Boss", false)
        }
        val bpfMod = object : adm.ec.features.Module("Better Party Finder", adm.ec.features.Category.DUNGEON) {
            val minPb = +adm.ec.settings.impl.StringSetting("Minimum PB", "06:00", length = 12)
        }
        val croesusMod = object : adm.ec.features.Module("Croesus", adm.ec.features.Category.DUNGEON) {
            val rerollGuard = +adm.ec.settings.impl.BooleanSetting("Reroll Guard", false)
        }
        val invMod = object : adm.ec.features.Module("Invincibility Timer", adm.ec.features.Category.DUNGEON) {
            val show = +adm.ec.settings.impl.StringSelectorSetting("Show", "On Cooldown", listOf("Always", "On Cooldown", "In Boss"))
            val equippedMask = +adm.ec.settings.impl.BooleanSetting("Equipped Mask", true)
        }
        val lividMod = object : adm.ec.features.Module("Livid Solver", adm.ec.features.Category.DUNGEON) {
            val prefix = +adm.ec.settings.impl.StringSetting("Timer Prefix", "Livid: ", length = 32)
        }
        val wdMod = object : adm.ec.features.Module("Dungeon Waypoints", adm.ec.features.Category.DUNGEON) {
            val packs = +adm.ec.settings.impl.StringSetting("Selected Waypoint Packs", "", length = 128)
        }
        val m4TitlesMod = object : adm.ec.features.Module("M4 Titles", adm.ec.features.Category.DUNGEON) {
            val killTitle = +adm.ec.settings.impl.BooleanSetting("Kill Title", true)
        }
        val soundsMod = object : adm.ec.features.Module("Sounds", adm.ec.features.Category.RENDER) {
            val volumes = +adm.ec.settings.impl.MapSetting(
                "Volumes",
                mutableMapOf<String, Float>(),
                mapType = object : com.google.gson.reflect.TypeToken<MutableMap<String, Float>>() {}.type,
            )
            val balanced = +adm.ec.settings.impl.MapSetting(
                "Balanced",
                mutableMapOf<String, Float>(),
                mapType = object : com.google.gson.reflect.TypeToken<MutableMap<String, Float>>() {}.type,
            )
        }
        val filterMod = object : adm.ec.features.Module("ChatCommands", adm.ec.features.Category.COMMANDS) {
            val coords = +adm.ec.settings.impl.BooleanSetting("Coords", true)
            val filter = +adm.ec.settings.impl.BooleanSetting("Party Action Filter", true)
        }
        val targetFilter = adm.ec.features.ModuleManager.getModuleByName("ChatCommands") ?: filterMod
        val filterSetting = (targetFilter.settings.firstOrNull { it.name == "Party Action Filter" }
            ?: filterMod.filter.also { targetFilter.registerSetting(it) }) as adm.ec.settings.impl.BooleanSetting
        val prevFilterVal = filterSetting.value

        adm.ec.features.ModuleManager.register(
            highlight, itemAnimMod, mapMod, bpfMod, croesusMod, invMod, lividMod, wdMod, m4TitlesMod, soundsMod, filterMod,
        )

        // Direct SettingImpl hardening assertions
        val styleSel = adm.ec.settings.impl.StringSelectorSetting("Style", "Box", listOf("Filled Outline", "Outline", "Box"))
        styleSel.read(com.google.gson.JsonPrimitive("FILLED_OUTLINE"))
        assertEquals("Filled Outline", styleSel.value)
        styleSel.read(com.google.gson.JsonPrimitive("outline"))
        assertEquals("Outline", styleSel.value)
        styleSel.read(com.google.gson.JsonPrimitive(true))
        assertEquals("Outline", styleSel.value)

        val unitSel = adm.ec.settings.impl.StringSelectorSetting("Unit", "Seconds", listOf("Seconds", "Milliseconds", "Ticks"))
        unitSel.read(com.google.gson.JsonPrimitive("MILLISECONDS"))
        assertEquals("Milliseconds", unitSel.value)

        val enumSel = adm.ec.settings.impl.SelectorSetting("Mode", adm.ec.features.dungeon.LeapMenu.KeybindMode.CLASS)
        enumSel.read(com.google.gson.JsonPrimitive("CORNERS"))
        assertEquals(adm.ec.features.dungeon.LeapMenu.KeybindMode.CORNER, enumSel.value)

        val boolSetting = adm.ec.settings.impl.BooleanSetting("Flag", true)
        boolSetting.read(com.google.gson.JsonPrimitive("not_a_bool"))
        assertTrue(boolSetting.value)
        boolSetting.read(com.google.gson.JsonPrimitive(0))
        assertTrue(boolSetting.value)
        boolSetting.read(com.google.gson.JsonPrimitive("FALSE"))
        assertFalse(boolSetting.value)

        val strSetting = adm.ec.settings.impl.StringSetting("Prefix", "keep", length = 32)
        strSetting.read(com.google.gson.JsonPrimitive(true))
        assertEquals("keep", strSetting.value)
        strSetting.read(com.google.gson.JsonPrimitive(42))
        assertEquals("keep", strSetting.value)

        val prevKeybindsOn = adm.features.keybinds.Keybinds.enabled
        val prevBinds = adm.features.keybinds.Keybinds.commandBinds.toList()
        val prevSplitsPace = adm.features.splits.Splits.paceToggle.value
        val prevSplitsLag = adm.features.splits.Splits.lagToggle.value
        val prevSplitsClock = adm.features.splits.Splits.clock.value
        val prevSplitsColour = adm.features.splits.Splits.colourTime.value
        val prevSplitsDiff = adm.features.splits.Splits.diff.value

        val dir = java.nio.file.Files.createTempDirectory("ec-full-legacy-import-test")
        try {
            val admDir = dir.resolve("adm")
            val addonsDir = admDir.resolve("addons")
            java.nio.file.Files.createDirectories(addonsDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "Highlights",
                    "enabled": true,
                    "settings": { "Hide non-starred names": true }
                  },
                  {
                    "name": "Better Party Finder",
                    "enabled": true,
                    "settings": { "Minimum PB": 220 }
                  },
                  {
                    "name": "Croesus",
                    "enabled": true,
                    "settings": { "Reroll Guard": 5 }
                  },
                  {
                    "name": "Invincibility Timer",
                    "enabled": true,
                    "settings": { "Show": "ALWAYS", "Equipped Mask": "#AA00AAFF" }
                  },
                  {
                    "name": "Livid Solver",
                    "enabled": true,
                    "settings": { "Timer Prefix": true }
                  },
                  {
                    "name": "Dungeon Waypoints",
                    "enabled": true,
                    "settings": { "Selected Waypoint Packs": ["default", "custom"] }
                  },
                  {
                    "name": "M4 Titles",
                    "enabled": true,
                    "settings": { "Kill Title": "§aResume Killing" }
                  },
                  {
                    "name": "ChatCommands",
                    "enabled": true,
                    "settings": { "Party Action Filter": "OFF" }
                  },
                  {
                    "name": "Command Keybinds",
                    "enabled": true,
                    "settings": {
                      "Custom Key 1": "key.keyboard.y",
                      "Custom Command 1": "/joindungeon MASTER_CATACOMBS_FLOOR_SEVEN",
                      "Custom Key 6": "key.mouse.4",
                      "Custom Command 6": "/loadouts",
                      "Custom Key 7": "key.mouse.5",
                      "Custom Command 7": "/pets",
                      "Custom Key 8": "key.keyboard.unknown",
                      "Custom Command 8": "/ignored"
                    }
                  },
                  {
                    "name": "Splits",
                    "enabled": true,
                    "settings": {
                      "Show Pace": true,
                      "Show Lag": false,
                      "Color Based Off Time": true,
                      "Show Tick Time": false,
                      "Show PB": true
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
                    "name": "Item Animations",
                    "enabled": true,
                    "settings": { "Old Blocking": true }
                  },
                  {
                    "name": "Dungeon Map",
                    "enabled": true,
                    "settings": { "Disable in Boss": true }
                  },
                  {
                    "name": "Sounds",
                    "enabled": true,
                    "settings": {
                      "Volumes": { "minecraft:entity.blaze.hurt": 0.4 },
                      "Balanced": { "minecraft:entity.blaze.hurt": 0.75 }
                    }
                  }
                ]
                """.trimIndent(),
            )

            highlight.setEnabled(false)
            val count = adm.features.admmeta.ImportFeature.importLegacyConfig(dir)
            assertTrue(count >= 15, "Expected >=15 imported entries, got $count")

            // Module & setting aliases + enabled state
            assertTrue(highlight.enabled)
            assertTrue((highlight.settings.first { it.name == "Hide Non-Starred Names" } as adm.ec.settings.impl.BooleanSetting).value)
            assertTrue(itemAnimMod.enabled && itemAnimMod.blocking.value)
            assertTrue(mapMod.enabled && mapMod.hideInBoss.value)

            // Type conversions & guards
            assertEquals("03:40", bpfMod.minPb.value)
            assertTrue(croesusMod.rerollGuard.value)
            assertEquals("Always", invMod.show.value)
            assertTrue(invMod.equippedMask.value)
            assertEquals("Livid: ", lividMod.prefix.value)
            assertEquals("default,custom", wdMod.packs.value)
            assertTrue(m4TitlesMod.killTitle.value)
            assertFalse(filterSetting.value)

            // Map settings
            assertTrue(soundsMod.enabled)
            assertEquals(1, soundsMod.volumes.value.size)
            assertEquals(0.4f, soundsMod.volumes.value["minecraft:entity.blaze.hurt"] ?: 0f, 1e-4f)
            assertEquals(0.75f, soundsMod.balanced.value["minecraft:entity.blaze.hurt"] ?: 0f, 1e-4f)

            // Command Keybinds (keyboard + mouse 4/5 with 0-based GLFW buttons)
            assertTrue(adm.features.keybinds.Keybinds.enabled)
            val binds = adm.features.keybinds.Keybinds.commandBinds
            assertEquals(3, binds.size)
            assertEquals(com.mojang.blaze3d.platform.InputConstants.KEY_Y, binds[0].code)
            assertFalse(binds[0].mouse)
            assertEquals("/joindungeon MASTER_CATACOMBS_FLOOR_SEVEN", binds[0].command)
            assertEquals(3, binds[1].code)
            assertTrue(binds[1].mouse)
            assertEquals("/loadouts", binds[1].command)
            assertEquals(4, binds[2].code)
            assertTrue(binds[2].mouse)
            assertEquals("/pets", binds[2].command)

            // Splits settings
            assertTrue(adm.features.splits.Splits.paceToggle.value)
            assertFalse(adm.features.splits.Splits.lagToggle.value)
            assertTrue(adm.features.splits.Splits.colourTime.value)
            assertEquals("real", adm.features.splits.Splits.clock.value)
            assertEquals("best", adm.features.splits.Splits.diff.value)
        } finally {
            highlight.setEnabled(prevHlEnabled)
            highlight.settings.firstOrNull { it.name == "Hide Non-Starred Names" }?.let { (it as adm.ec.settings.impl.BooleanSetting).value = prevHideNonStarred }
            filterSetting.value = prevFilterVal
            adm.features.keybinds.Keybinds.enabled = prevKeybindsOn
            adm.features.keybinds.Keybinds.commandBinds.clear()
            adm.features.keybinds.Keybinds.commandBinds.addAll(prevBinds)
            adm.features.splits.Splits.paceToggle.value = prevSplitsPace
            adm.features.splits.Splits.lagToggle.value = prevSplitsLag
            adm.features.splits.Splits.clock.value = prevSplitsClock
            adm.features.splits.Splits.colourTime.value = prevSplitsColour
            adm.features.splits.Splits.diff.value = prevSplitsDiff
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun themesPresetsAndCustomColorsUpdateMenuHostAndGuiThemeLive() {
        val th = adm.features.admmeta.Themes
        val prevPreset = th.preset
        val prevCustom = th.customColors.value
        val prevAccent = th.accentColor.value
        val prevBg = th.bgColor.value
        val prevHeader = th.headerColor.value
        val prevSurface = th.surfaceColor.value
        val prevSurfaceOn = th.surfaceOnColor.value
        val prevBorder = th.borderColor.value
        val prevText = th.textColor.value
        val prevMenuTheme = adm.kit.menu.MenuHost.theme
        try {
            val presetOpts = th.settings["preset"]!!.options
            assertEquals(listOf("midnight", "purple", "slate", "emerald", "crimson", "amber"), presetOpts)

            // Every preset resolves cleanly and updates MenuHost.theme & GuiTheme.accent
            th.customColors.value = false
            for (name in presetOpts) {
                @Suppress("UNCHECKED_CAST")
                (th.settings["preset"] as adm.kit.Setting<String>).value = name
                val expected = th.palette(name)
                assertEquals(expected, adm.kit.menu.MenuHost.theme)
                assertEquals(expected.accent or (0xFF shl 24), adm.ec.clickgui.GuiTheme.accent.rgba)
            }
            assertEquals(0xFF8B5CF6.toInt(), th.palette("purple").accent)

            // Custom colors override every corresponding MenuTheme field and keep accent/text opaque
            th.customColors.value = true
            th.accentColor.value = 0x553623E4
            th.bgColor.value = 0xDD101018.toInt()
            th.headerColor.value = 0xEE080810.toInt()
            th.surfaceColor.value = 0xFF1A1A28.toInt()
            th.surfaceOnColor.value = 0xFF2E224A.toInt()
            th.borderColor.value = 0xFF4B3D70.toInt()
            th.textColor.value = 0x66EEEEEE
            th.applyTheme()

            val active = adm.kit.menu.MenuHost.theme
            assertEquals(0xFF3623E4.toInt(), active.accent)
            assertEquals(0xFF3623E4.toInt(), adm.ec.clickgui.GuiTheme.accent.rgba)
            assertEquals(0xDD101018.toInt(), active.bg)
            assertEquals(0xEE080810.toInt(), active.header)
            assertEquals(0xFF1A1A28.toInt(), active.surface)
            assertEquals(0xFF2E224A.toInt(), active.surfaceOn)
            assertEquals(0xFF4B3D70.toInt(), active.border)
            assertEquals(0xFFEEEEEE.toInt(), active.text)

            // blendSurfaceOn preserves surface alpha and tints RGB toward accent
            val blended = th.blendSurfaceOn(0xCC101010.toInt(), 0xFFFF0000.toInt())
            assertEquals(0xCC, (blended ushr 24) and 0xFF)
            assertTrue(((blended ushr 16) and 0xFF) > 0x10)
        } finally {
            @Suppress("UNCHECKED_CAST")
            (th.settings["preset"] as adm.kit.Setting<String>).value = prevPreset
            th.customColors.value = prevCustom
            th.accentColor.value = prevAccent
            th.bgColor.value = prevBg
            th.headerColor.value = prevHeader
            th.surfaceColor.value = prevSurface
            th.surfaceOnColor.value = prevSurfaceOn
            th.borderColor.value = prevBorder
            th.textColor.value = prevText
            adm.kit.menu.MenuHost.theme = prevMenuTheme
        }
    }

    @Test
    fun allEnabledHudsEditableOutsideDungeonAndHudEditorDefaultsToAll() {
        assertEquals(
            listOf(adm.kit.HudPhase.BOTH, adm.kit.HudPhase.CLEAR, adm.kit.HudPhase.BOSS),
            adm.kit.HudPhase.entries,
        )
        assertEquals(listOf("All", "Clear", "Boss"), adm.kit.HudPhase.entries.map { it.label })
        assertEquals(adm.kit.HudPhase.BOTH, adm.kit.menu.HudEditor.tab)

        val prevTab = adm.kit.menu.HudEditor.tab
        val prevEditing = adm.kit.HudEngine.editing
        val mapMod = adm.ec.features.map.DungeonMap
        val blessMod = adm.ec.features.dungeon.BlessingDisplay
        val invMod = adm.ec.features.dungeon.InvincibilityTimer
        val bpfMod = adm.ec.features.dungeon.BetterPartyFinder
        val bcMod = adm.ec.features.dungeon.BloodCamp
        val prevMapEn = mapMod.enabled
        val prevBlessEn = blessMod.enabled
        val prevInvEn = invMod.enabled
        val prevBpfEn = bpfMod.enabled
        val prevBcEn = bcMod.enabled
        val prevSplitsEn = adm.features.splits.Splits.enabled
        val prevBpfStats = bpfMod.statsDisplay.value
        try {
            adm.kit.menu.HudEditor.tab = adm.kit.HudPhase.BOSS
            adm.kit.menu.HudEditor.open()
            assertEquals(adm.kit.HudPhase.BOTH, adm.kit.menu.HudEditor.tab)
            assertTrue(adm.kit.HudEngine.editing)
            assertTrue(com.engineerclient.hud.HudEditor.isOpen())

            adm.kit.menu.HudEditor.close()
            assertFalse(adm.kit.HudEngine.editing)
            assertFalse(com.engineerclient.hud.HudEditor.isOpen())

            mapMod.setEnabled(true)
            blessMod.setEnabled(true)
            invMod.setEnabled(true)
            bpfMod.setEnabled(true)
            bpfMod.statsDisplay.value = true
            bcMod.setEnabled(true)
            adm.features.splits.Splits.enabled = true

            val keys = listOf(
                "ec_dungeon_map_hud.ec_dungeon_map",
                "splits.main",
                "ec_blessing_display_hud.blessings",
                "ec_invincibility_timer_hud.invincibility_timer",
                "ec_bpf_hud.bpf_stats",
                "ec_blood_camp_hud.blood_camp",
            )
            for (k in keys) {
                val h = adm.kit.HudEngine.byKey(k)
                assertNotNull(h, "Expected HUD element $k to be registered")
                assertTrue(h.activeInGame(), "Expected $k to be visible/editable in HudEditor outside dungeon")
                assertTrue(h.matchesEditorTab(adm.kit.HudPhase.BOTH, adm.kit.BossPhase.ALL), "Expected $k to match All tab")
                assertEquals(0L, h.stateHash(), "Expected $k stateHash to be 0 outside dungeon/run")
            }
        } finally {
            mapMod.setEnabled(prevMapEn)
            blessMod.setEnabled(prevBlessEn)
            invMod.setEnabled(prevInvEn)
            bpfMod.setEnabled(prevBpfEn)
            bpfMod.statsDisplay.value = prevBpfStats
            bcMod.setEnabled(prevBcEn)
            adm.features.splits.Splits.enabled = prevSplitsEn
            adm.kit.menu.HudEditor.tab = prevTab
            adm.kit.HudEngine.editing = prevEditing
        }
    }

    @Test
    fun noCaseInsensitiveClassNameCollisions() {
        assertEquals("adm.line.Login", adm.line.Login::class.java.name)
        assertEquals("adm.line.LogReader", adm.line.LogReader::class.java.name)
        assertEquals("damageinfo", adm.features.damage.DamageInfo.id)

        val dirs = listOf(
            java.nio.file.Path.of("build/classes/kotlin/main"),
            java.nio.file.Path.of("build/classes/java/main"),
        ).filter { java.nio.file.Files.isDirectory(it) }
        assertTrue(dirs.isNotEmpty(), "Expected compiled main class directories to exist")

        val byLower = HashMap<String, MutableList<String>>()
        for (dir in dirs) {
            java.nio.file.Files.walk(dir).use { stream ->
                stream
                    .filter { java.nio.file.Files.isRegularFile(it) && it.toString().endsWith(".class") }
                    .forEach { file ->
                        val rel = dir.relativize(file).toString().replace('\\', '/')
                        byLower.getOrPut(rel.lowercase()) { mutableListOf() }.add(rel)
                    }
            }
        }
        val collisions = byLower.values.filter { it.size > 1 }.sortedBy { it.first() }
        assertTrue(
            collisions.isEmpty(),
            "Found case-insensitive class collisions that break Windows/macOS: $collisions",
        )
    }

    @Test
    fun springBootsTracksPlingsAndExposesEditableHud() {
        val sb = adm.ec.features.player.SpringBoots
        val prevEnabled = sb.enabled
        val showHudSetting = sb.settings.first { it.name == "Spring Boots HUD" } as adm.ec.settings.impl.BooleanSetting
        val showPercentSetting = sb.settings.first { it.name == "Show Percent" } as adm.ec.settings.impl.BooleanSetting
        val prevShowHud = showHudSetting.value
        val prevShowPercent = showPercentSetting.value
        try {
            sb.resetCharge()
            showHudSetting.value = true
            sb.setEnabled(true)

            val hud = adm.kit.HudEngine.byKey("ec_springboots_hud.spring_boots")
            assertNotNull(hud, "Expected Spring Boots HUD element to be registered")
            assertTrue(hud.activeInGame(), "Expected Spring Boots HUD to be editable when enabled")
            assertTrue(hud.matchesEditorTab(adm.kit.HudPhase.BOTH, adm.kit.BossPhase.ALL))
            assertEquals(0L, hud.stateHash(), "Expected idle Spring Boots stateHash to be 0")

            // Low pitch plings cap at 2 steps (3.0f -> 6.5f -> stays 6.5f)
            assertTrue(sb.recordPling(0.6984127f))
            assertEquals(3.0f, sb.currentHeight())
            assertTrue(sb.recordPling(0.6984127f))
            assertEquals(6.5f, sb.currentHeight())
            assertTrue(sb.recordPling(0.6984127f))
            assertEquals(6.5f, sb.currentHeight())

            // High pitch pling advances past low steps
            assertTrue(sb.recordPling(0.82539684f))
            assertEquals(9.0f, sb.currentHeight())
            assertTrue(hud.stateHash() != 0L, "Expected non-zero stateHash while charging")

            // Advancing past the table length clamps at 61.0f
            repeat(50) { sb.recordPling(1.7777778f) }
            assertEquals(61.0f, sb.currentHeight())

            // Non-matching pling/launch pitches are ignored
            assertFalse(sb.recordPling(0.5f))
            assertFalse(sb.recordLaunch(0.5f))
            assertEquals(61.0f, sb.currentHeight())

            // Launch pitch resets charge and stateHash
            assertTrue(sb.recordLaunch(0.0952381f))
            assertEquals(0.0f, sb.currentHeight())
            assertEquals(0L, hud.stateHash())

            // Tier colors match Odin thresholds
            assertEquals(0xFFFF5555.toInt(), sb.tierColorArgb(13.5f))
            assertEquals(0xFFFFFF55.toInt(), sb.tierColorArgb(22.5f))
            assertEquals(0xFFFFAA00.toInt(), sb.tierColorArgb(33.0f))
            assertEquals(0xFF55FF55.toInt(), sb.tierColorArgb(43.5f))
            assertEquals(0xFF55FFFF.toInt(), sb.tierColorArgb(44.0f))
        } finally {
            sb.resetCharge()
            showHudSetting.value = prevShowHud
            showPercentSetting.value = prevShowPercent
            sb.setEnabled(prevEnabled)
        }
    }

    @Test
    fun modTakeoverRemovedAndOptInConfigImportIsReadOnly() {
        val loader = FeaturesTest::class.java.classLoader
        for (removed in listOf(
            "com.engineerclient.misc.ModImport",
            "com.engineerclient.ModTakeover",
        )) {
            val present = runCatching { Class.forName(removed, false, loader) }.isSuccess
            assertFalse(present, "Expected removed takeover class to be absent: $removed")
        }

        val conflictKeys = com.engineerclient.misc.ModConflicts.MODS.keys
        assertEquals(
            setOf(
                "packdisabler",
                "gnetum",
                "exordium",
                "entityculling",
                "immediatelyfast",
                "catharsis",
                "ixeris",
                "betterblockentities",
            ),
            conflictKeys,
        )
        for (skyblockMod in listOf("odin", "devonian", "lumen", "birdaddon", "birdaddons", "blade-addons", "bladeaddons", "noammaddons")) {
            assertFalse(skyblockMod in conflictKeys, "SkyBlock mod '$skyblockMod' must not be auto-disabled")
        }

        // Touch ImportFeature so its init registers ImportEditor
        assertEquals("import", ImportFeature.id)
        assertTrue(adm.kit.menu.MenuHost.editors["import"] === adm.features.admmeta.ImportEditor)

        val sb = adm.ec.features.player.SpringBoots
        val mk = adm.ec.features.player.MenuKeybinds
        val cam = adm.ec.features.player.Camera
        val tt = com.engineerclient.dungeon.TickTimers
        adm.ec.features.ModuleManager.register(sb, mk, cam, tt)

        val prevSb = sb.enabled
        val prevMk = mk.enabled
        val prevCam = cam.enabled
        val prevTt = tt.enabled
        val prevSplits = adm.features.splits.Splits.enabled
        val showPercentSetting = sb.settings.first { it.name == "Show Percent" } as adm.ec.settings.impl.BooleanSetting
        val wardrobeSetting = mk.settings.first { it.name == "Wardrobe Keybinds" } as adm.ec.settings.impl.BooleanSetting
        val loadoutSetting = mk.settings.first { it.name == "Loadout Keybinds" } as adm.ec.settings.impl.BooleanSetting
        val petSetting = mk.settings.first { it.name == "Pet Keybinds" } as adm.ec.settings.impl.BooleanSetting
        val hurtSetting = cam.settings.first { it.name == "No Hurt Camera" } as adm.ec.settings.impl.BooleanSetting
        val goldorSetting = tt.settings.first { it.name == "Goldor Count" } as adm.ec.settings.impl.SelectorSetting<*>
        val prevShowPercent = showPercentSetting.value
        val prevWardrobe = wardrobeSetting.value
        val prevLoadout = loadoutSetting.value
        val prevPet = petSetting.value
        val prevHurt = hurtSetting.value
        val prevGoldor = goldorSetting.value.toString()

        val dir = java.nio.file.Files.createTempDirectory("ec-optin-import-test")
        try {
            val odinFile = dir.resolve("odin/odin-config.json")
            java.nio.file.Files.createDirectories(odinFile.parent)
            val odinText = """
                [
                  { "name": "Spring Boots", "enabled": true, "settings": { "Show Percent": true } },
                  { "name": "Wardrobe Keybinds", "enabled": true, "settings": {} }
                ]
            """.trimIndent()
            java.nio.file.Files.writeString(odinFile, odinText)

            val devFile = dir.resolve("devonianConfig.json")
            val devText = """
                { "config": { "noHurtCamera": true } }
            """.trimIndent()
            java.nio.file.Files.writeString(devFile, devText)

            val bladeFile = dir.resolve("blade-addons.json")
            val bladeText = """
                { "enableSplits": true, "inDeathTicks": true, "makeGoldorTickUp": true }
            """.trimIndent()
            java.nio.file.Files.writeString(bladeFile, bladeText)

            assertFalse(ImportFeature.isAvailable(ImportFeature.Source.LEGACY, dir))
            assertTrue(ImportFeature.isAvailable(ImportFeature.Source.ODIN, dir))
            assertTrue(ImportFeature.isAvailable(ImportFeature.Source.DEVONIAN, dir))
            assertTrue(ImportFeature.isAvailable(ImportFeature.Source.BLADE, dir))

            sb.setEnabled(false)
            showPercentSetting.value = false
            mk.setEnabled(false)
            wardrobeSetting.value = false
            loadoutSetting.value = true
            petSetting.value = true
            cam.setEnabled(false)
            hurtSetting.value = false
            tt.setEnabled(false)
            adm.features.splits.Splits.enabled = false

            val odinCount = ImportFeature.importSource(ImportFeature.Source.ODIN, dir)
            assertTrue(odinCount > 0, "Expected Odin import to apply settings, got $odinCount")
            assertTrue(sb.enabled)
            assertTrue(showPercentSetting.value)
            assertTrue(mk.enabled)
            assertTrue(wardrobeSetting.value)
            assertFalse(loadoutSetting.value)
            assertFalse(petSetting.value)

            val devCount = ImportFeature.importSource(ImportFeature.Source.DEVONIAN, dir)
            assertTrue(devCount > 0, "Expected Devonian import to apply settings, got $devCount")
            assertTrue(cam.enabled)
            assertTrue(hurtSetting.value)

            val bladeCount = ImportFeature.importSource(ImportFeature.Source.BLADE, dir)
            assertTrue(bladeCount > 0, "Expected Blade import to apply settings, got $bladeCount")
            assertTrue(adm.features.splits.Splits.enabled)
            assertTrue(tt.enabled)
            assertEquals("3s Up", goldorSetting.value.toString())

            // Source files must remain byte-for-byte untouched and no takeover artifacts created.
            assertEquals(odinText, java.nio.file.Files.readString(odinFile))
            assertEquals(devText, java.nio.file.Files.readString(devFile))
            assertEquals(bladeText, java.nio.file.Files.readString(bladeFile))
            assertFalse(java.nio.file.Files.exists(dir.resolve("engineerclient/imported")))
            var disabledFound = false
            java.nio.file.Files.walk(dir).use { stream ->
                disabledFound = stream.anyMatch { it.toString().endsWith(".disabled") }
            }
            assertFalse(disabledFound, "No .disabled files should ever be created")
        } finally {
            showPercentSetting.value = prevShowPercent
            wardrobeSetting.value = prevWardrobe
            loadoutSetting.value = prevLoadout
            petSetting.value = prevPet
            hurtSetting.value = prevHurt
            goldorSetting.read(com.google.gson.JsonPrimitive(prevGoldor))
            sb.setEnabled(prevSb)
            mk.setEnabled(prevMk)
            cam.setEnabled(prevCam)
            tt.setEnabled(prevTt)
            adm.features.splits.Splits.enabled = prevSplits
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun salvageOverlayCleanRoomClassificationAndLegacyAliases() {
        val so = com.engineerclient.dungeon.SalvageOverlay
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.SALVAGE,
            so.classifyDrop("SKELETON_GRUNT_CHESTPLATE", "Skeleton Grunt Chestplate", 32, 0, ignoreStarred = true, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.TOP_ROLL,
            so.classifyDrop("SKELETON_MASTER_CHESTPLATE", "Skeleton Master Chestplate", 50, 0, ignoreStarred = true, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.NONE,
            so.classifyDrop("SKELETON_MASTER_CHESTPLATE", "Skeleton Master Chestplate", 50, 0, ignoreStarred = true, skipTopRoll = true),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.NONE,
            so.classifyDrop("ZOMBIE_KNIGHT_SWORD", "Zombie Knight Sword ✪", 35, 0, ignoreStarred = true, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.NONE,
            so.classifyDrop("ZOMBIE_KNIGHT_SWORD", "Zombie Knight Sword", 35, 1, ignoreStarred = true, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.SALVAGE,
            so.classifyDrop("ZOMBIE_KNIGHT_SWORD", "Zombie Knight Sword ✪", 35, 1, ignoreStarred = false, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.NONE,
            so.classifyDrop("ICE_SPRAY_WAND", "Ice Spray Wand", 50, 0, ignoreStarred = false, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.NONE,
            so.classifyDrop("STARRED_ICE_SPRAY_WAND", "⚚ Ice Spray Wand", 50, 0, ignoreStarred = false, skipTopRoll = false),
        )
        assertEquals(
            com.engineerclient.dungeon.SalvageOverlay.Tag.NONE,
            so.classifyDrop("SUPER_HEAVY_LEGGINGS", "Super Heavy Leggings", null, 0, ignoreStarred = true, skipTopRoll = false),
        )

        assertTrue(so.isDungeonJunkName("Inflatable Jerry x64"))
        assertTrue(so.isDungeonJunkName("Defuse Kit"))
        assertFalse(so.isDungeonJunkName("Hyperion"))

        adm.ec.features.ModuleManager.register(so)
        val prevEnabled = so.enabled
        val salvageSetting = so.settings.first { it.name == "Salvageable Tint" } as adm.ec.settings.impl.ColorSetting
        val topSetting = so.settings.first { it.name == "Max Quality Tint" } as adm.ec.settings.impl.ColorSetting
        val junkToggle = so.settings.first { it.name == "Mark Dungeon Junk" } as adm.ec.settings.impl.BooleanSetting
        val junkColorSetting = so.settings.first { it.name == "Dungeon Junk Tint" } as adm.ec.settings.impl.ColorSetting
        val prevSalvage = salvageSetting.value
        val prevTop = topSetting.value
        val prevJunkOn = junkToggle.value
        val prevJunkColor = junkColorSetting.value

        val dir = java.nio.file.Files.createTempDirectory("ec-salvage-alias-test")
        try {
            val admDir = dir.resolve("adm")
            java.nio.file.Files.createDirectories(admDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """
                [
                  {
                    "name": "Salvage Overlay",
                    "enabled": true,
                    "settings": {
                      "Highlight Color": "#11223344",
                      "50% Stats Color": "#55667788",
                      "Highlight Junk": true,
                      "Junk Color": "#99AABBCC"
                    }
                  }
                ]
                """.trimIndent(),
            )
            val count = adm.ec.features.ModuleManager.importLegacyConfig(dir)
            assertTrue(count >= 4, "Expected >=4 migrated Salvage Overlay settings, got $count")
            assertEquals(0x44112233, salvageSetting.value.rgba)
            assertEquals(0x88556677.toInt(), topSetting.value.rgba)
            assertTrue(junkToggle.value)
            assertEquals(0xCC99AABB.toInt(), junkColorSetting.value.rgba)
        } finally {
            salvageSetting.value = prevSalvage
            topSetting.value = prevTop
            junkToggle.value = prevJunkOn
            junkColorSetting.value = prevJunkColor
            so.setEnabled(prevEnabled)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun soundMixerCleanRoomGainHistoryAndCategorization() {
        val sounds = com.engineerclient.visual.Sounds
        val testId = "minecraft:test.mixer_clean_room"
        val hadPrev = sounds.hasCustomGain(testId)
        val prevGain = sounds.gainFor(testId)
        try {
            sounds.resetGain(testId)
            assertFalse(sounds.hasCustomGain(testId))
            assertEquals(1.0f, sounds.gainFor(testId))

            sounds.setGain(testId, -0.5f)
            assertTrue(sounds.hasCustomGain(testId))
            assertEquals(0.0f, sounds.gainFor(testId))

            sounds.setGain(testId, 3.5f)
            assertEquals(2.0f, sounds.gainFor(testId))

            sounds.setGain(testId, 0.436f)
            assertEquals(0.44f, sounds.gainFor(testId))

            // Snapping back to 100% removes the override entry
            sounds.setGain(testId, 1.002f)
            assertFalse(sounds.hasCustomGain(testId))
            assertEquals(1.0f, sounds.gainFor(testId))

            // Filter classification
            val f = com.engineerclient.visual.SoundManagerScreen.Companion
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.BLOCKS, f.classifyFilter("block.stone.break"))
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.MOBS, f.classifyFilter("entity.ender_dragon.growl"))
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.WORLD, f.classifyFilter("ambient.cave"))
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.WORLD, f.classifyFilter("music.game"))
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.WORLD, f.classifyFilter("weather.rain"))
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.ITEMS, f.classifyFilter("item.armor.equip_diamond"))
            assertEquals(com.engineerclient.visual.SoundManagerScreen.Filter.UI_OTHER, f.classifyFilter("ui.button.click"))

            // Display formatting
            assertEquals("Ender Dragon — Growl", f.formatSoundName("entity.ender_dragon.growl"))
            assertEquals("Stone — Break", f.formatSoundName("block.stone.break"))
            assertEquals("Button — Click", f.formatSoundName("ui.button.click"))
        } finally {
            if (hadPrev) sounds.setGain(testId, prevGain) else sounds.resetGain(testId)
        }
    }

    @Test
    fun autoSprintMixinRegisteredAndRandomStuffSprintsReflectsToggle() {
        val mixinsJson = com.google.gson.JsonParser.parseString(
            java.nio.file.Files.readString(java.nio.file.Path.of("res/engineerclient.mixins.json"))
        ).asJsonObject
        val clients = mixinsJson.getAsJsonArray("client").map { it.asString }
        assertTrue("AutoSprintMixin" in clients, "Expected AutoSprintMixin in res/engineerclient.mixins.json")

        val rs = com.engineerclient.misc.RandomStuff
        val autoSprintSetting = rs.settings.first { it.name == "Auto Sprint" } as adm.ec.settings.impl.BooleanSetting
        val prevEnabled = rs.enabled
        val prevAuto = autoSprintSetting.value
        try {
            rs.setEnabled(false)
            autoSprintSetting.value = true
            assertFalse(rs.sprints())
            rs.setEnabled(true)
            autoSprintSetting.value = false
            assertFalse(rs.sprints())
            autoSprintSetting.value = true
            assertTrue(rs.sprints())
        } finally {
            autoSprintSetting.value = prevAuto
            rs.setEnabled(prevEnabled)
        }
    }

    @Test
    fun stormTimersStripFormattingCompensatePingAndSuppressLegacyStormInfo() {
        // MessageEvent strips MC § color codes so exact boss chat matches never miss.
        val msg = adm.ec.events.MessageEvent.Chat(
            net.minecraft.network.chat.Component.literal("§c⚠ Storm is enraged! ⚠")
        )
        assertEquals("⚠ Storm is enraged! ⚠", msg.text)

        val tt = com.engineerclient.dungeon.TickTimers
        adm.ec.features.ModuleManager.register(tt)
        val prevTtEnabled = tt.enabled
        val stormHud = adm.kit.HudEngine.byKey("storminfo.storm")
        val prevStormInfoEn = adm.features.storm.StormInfo.enabled
        val prevStormHudToggle = adm.features.storm.StormInfo.timerHud
        try {
            adm.ec.utils.ServerUtils.reset()
            com.engineerclient.dungeon.F7Boss.resetForTest()
            tt.resetForTest()
            tt.setEnabled(true)
            adm.features.storm.StormInfo.enabled = true
            adm.features.storm.StormInfo.settings["timerHud"]?.load("true")

            // Legacy StormInfo HUD must yield when Tick Timers is enabled.
            assertNotNull(stormHud)
            assertFalse(stormHud.enabledWhen())

            // Simulate 100ms ping -> pingTicks = 2.
            adm.ec.utils.ServerUtils.onPing(100)
            assertEquals(2, adm.ec.utils.ServerUtils.pingTicks)

            // Storm starts at serverTick 100 -> stormStart = 99.
            adm.ec.utils.ServerUtils.serverTicks = 100L
            com.engineerclient.dungeon.F7Boss.feedLineForTest("§4[BOSS] Storm§f: Pathetic Maxor, just like expected.", 100)
            tt.handleChatForTest("§4[BOSS] Storm§f: Pathetic Maxor, just like expected.")
            assertEquals(99, com.engineerclient.dungeon.F7Boss.stormStart)

            // Giga title "3" at tick 200 -> strikes at 200 + (3-1)*25 + 20 = 270; ping-adjusted left = 270 - 2 - 200 = 68.
            adm.ec.utils.ServerUtils.serverTicks = 200L
            tt.handleGigaTitleForTest("§c§l3")
            assertEquals(68, tt.gigaTicksLeftForTest())

            // Storm enraged captured at tick 720 -> stormDiedTicks = 720 - 99 - 1 = 620.
            adm.ec.utils.ServerUtils.serverTicks = 720L
            com.engineerclient.dungeon.F7Boss.feedLineForTest("§c⚠ Storm is enraged! ⚠", 720)
            // Even if client thread processes chat 3 ticks later (tick 723), arrival tick 720 wins.
            adm.ec.utils.ServerUtils.serverTicks = 723L
            tt.handleChatForTest("§c⚠ Storm is enraged! ⚠")
            assertEquals(620, tt.stormDiedTicksForTest())
        } finally {
            tt.resetForTest()
            com.engineerclient.dungeon.F7Boss.resetForTest()
            adm.ec.utils.ServerUtils.reset()
            tt.setEnabled(prevTtEnabled)
            adm.features.storm.StormInfo.enabled = prevStormInfoEn
            adm.features.storm.StormInfo.settings["timerHud"]?.load(prevStormHudToggle.toString())
        }
    }

    @Test
    fun croesusRecognizesViewsPricesItemsAndGuardsRerolls() {
        val c = adm.ec.features.dungeon.Croesus
        assertEquals(adm.ec.features.dungeon.Croesus.View.MENU, c.classifyView("Croesus"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.MENU, c.classifyView("§8(1/2) Croesus"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.RUN, c.classifyView("The Catacombs - Floor VII"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.RUN, c.classifyView("Master Catacombs - Floor VII"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.REWARD_CHEST, c.classifyView("Bedrock Chest"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.REWARD_CHEST, c.classifyView("Wood Chest"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.OTHER, c.classifyView("Auction House"))

        try {
            com.engineerclient.skyblock.ItemWorth.setTestPrices(
                lbinMap = mapOf(
                    "SPIRIT;4" to 12_000_000.0,
                    "NECRON_HANDLE" to 550_000_000.0,
                ),
                bazaarMap = mapOf(
                    "ENCHANTMENT_ULTIMATE_LEGION_5" to 42_000_000.0,
                    "ESSENCE_WITHER" to 1_500.0,
                    "SHARD_WITHER" to 250_000.0,
                ),
                itemsByName = mapOf("Necron's Handle" to "NECRON_HANDLE"),
            )

            val legPet = net.minecraft.network.chat.Component.literal("[Lvl 1] Spirit")
                .withStyle { it.withColor(net.minecraft.network.chat.TextColor.fromLegacyFormat(net.minecraft.ChatFormatting.GOLD)) }
            assertEquals(12_000_000.0 to false, c.priceContentLine("[Lvl 1] Spirit", legPet, true, emptySet()))
            assertEquals(42_000_000.0 to false, c.priceContentLine("Enchanted Book (Legion V)", null, true, emptySet()))
            assertEquals(15_000.0 to false, c.priceContentLine("Wither Essence x10", null, true, emptySet()))
            assertEquals(0.0 to false, c.priceContentLine("Wither Essence x10", null, false, emptySet()))
            assertEquals(250_000.0 to false, c.priceContentLine("Wither Shard", null, true, emptySet()))
            assertEquals(550_000_000.0 to false, c.priceContentLine("Necron's Handle", null, true, emptySet()))
            assertEquals(0.0 to true, c.priceContentLine("Necron's Handle", null, true, setOf("necron_handle")))

            assertTrue(c.shouldBlockReroll(guardOn = true, thresholdCoins = 5_000_000.0, profitCoins = 12_000_000.0, ctrlDown = false))
            assertFalse(c.shouldBlockReroll(guardOn = true, thresholdCoins = 5_000_000.0, profitCoins = 12_000_000.0, ctrlDown = true))
            assertFalse(c.shouldBlockReroll(guardOn = true, thresholdCoins = 5_000_000.0, profitCoins = 4_999_999.0, ctrlDown = false))
        } finally {
            com.engineerclient.skyblock.ItemWorth.clearTestPrices()
        }
    }

    @Test
    fun dungeonMapTracksRemoteTeammatesAndColorsUndiscoveredRoomsDifferently() {
        val tracker = adm.ec.features.map.DungeonMapItemTracker
        val dp = adm.line.DungeonParty
        try {
            dp.reset()
            tracker.reset()

            // Tab lines with extra symbols/ranks parse cleanly into DungeonParty.
            dp.readTabLine("✦ [420] [MVP+] Alice (Mage XL)")
            dp.readTabLine("[399] Bob (Archer XXXV)")
            assertNotNull(dp.find("Alice"))
            assertNotNull(dp.find("Bob"))

            // Build a 128x128 map: Entrance (30) at (22, 22), explored brown room (63) at (42, 22),
            // undiscovered gray '?' room (85) at (62, 22), and undiscovered black '?' pixel (119) at (82, 22).
            val colors = ByteArray(128 * 128)
            fun fillSquare(x0: Int, z0: Int, size: Int, col: Byte) {
                for (z in z0 until z0 + size) for (x in x0 until x0 + size) colors[z * 128 + x] = col
            }
            fillSquare(22, 22, 16, 30)
            fillSquare(42, 22, 16, 63)
            fillSquare(62, 22, 16, 85)
            fillSquare(82, 22, 16, 119)
            assertTrue(tracker.processPixels(colors))
            assertEquals(2, tracker.currentStartX)
            assertEquals(2, tracker.currentStartZ)
            assertEquals(16, tracker.currentRoomSize)

            // Cell indices: i = (px - 2) / 20, j = (pz - 2) / 20
            val entCell = 1 * 6 + 1
            val brownCell = 2 * 6 + 1
            val grayCell = 3 * 6 + 1
            val blackCell = 4 * 6 + 1
            assertTrue(tracker.isCellOnMap(entCell) && tracker.isCellExplored(entCell))
            assertTrue(tracker.isCellOnMap(brownCell) && tracker.isCellExplored(brownCell))
            assertTrue(tracker.isCellOnMap(grayCell) && !tracker.isCellExplored(grayCell))
            assertEquals(adm.ec.skyblock.MapCheckmark.UNEXPLORED, tracker.checkmarkOfCell(grayCell))
            assertTrue(tracker.isCellOnMap(blackCell) && !tracker.isCellExplored(blackCell))

            // Remote teammate decoration matching (Bob is NOT in livePositions).
            val decAlice = adm.ec.features.map.DungeonMapItemTracker.RawDecoration(x = -40, y = -40, rot = 0, isSelfFrame = false)
            val decBob = adm.ec.features.map.DungeonMapItemTracker.RawDecoration(x = 40, y = 40, rot = 4, isSelfFrame = false)
            val selfFrame = adm.ec.features.map.DungeonMapItemTracker.RawDecoration(x = -80, y = -80, rot = 8, isSelfFrame = true)
            val (aliceWX, aliceWZ, _) = tracker.decorationToWorld(decAlice.x, decAlice.y, decAlice.rot)
            val matched = tracker.matchDecorationsToParty(
                decorations = listOf(selfFrame, decAlice, decBob),
                livingMates = listOf("Alice", "Bob"),
                livePositions = mapOf("alice" to (aliceWX + 1.0 to aliceWZ + 1.0)),
            )
            assertEquals(2, matched.size)
            assertEquals(aliceWX + 1.0, matched.getValue("Alice").worldX, 1e-4)
            assertEquals(90f, matched.getValue("Bob").yaw, 1e-4f)
            assertTrue(adm.ec.features.map.MapGeometry.isInsideGrid(matched.getValue("Bob").worldX, matched.getValue("Bob").worldZ))
        } finally {
            tracker.reset()
            dp.reset()
        }
    }

    @Test
    fun phoenixProcMatchesVariantsAndNotifiesLikeBonzo() {
        val inv = adm.ec.features.dungeon.InvincibilityTimer
        val prevEnabled = inv.enabled
        val prevHook = inv.alertHookForTest
        val prevLive = adm.line.Encoder.live
        try {
            adm.line.Encoder.live = false
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX, inv.matchProcMessage("Your Phoenix Pet saved you from certain death!"))
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX, inv.matchProcMessage("§eYour §r§cPhoenix Pet §r§esaved you from certain death!"))
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX, inv.matchProcMessage("Your \ue068 Phoenix Pet saved you from certain death!"))
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX, inv.matchProcMessage("Your [Lvl 100] Phoenix Pet saved you from certain death!"))
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.BONZO_MASK, inv.matchProcMessage("§aYour §r§9\ue068 Bonzo's Mask §r§asaved your life!"))
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.BONZO_MASK, inv.matchProcMessage("Your Bonzo's Mask saved your life!"))
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.SPIRIT_MASK, inv.matchProcMessage("§6Second Wind Activated§r§a! Your Spirit Mask saved your life!"))
            assertEquals(null, inv.matchProcMessage("Party > Bob: Your Phoenix Pet saved you from certain death!"))

            // Legacy fallback Masks feature matches the same variants.
            adm.features.masks.Masks.reset()
            assertEquals("Phoenix", adm.features.masks.Masks.readChat("Your \ue068 Phoenix Pet saved you from certain death!", 1000L))
            assertTrue(adm.features.masks.Masks.phoenixReadyAtMs == 1000L + adm.features.masks.Masks.PHOENIX_CD_MS)

            // Triggering Phoenix fires the on-screen alert hook, sets active immunity + cooldown, and marks MasksUsed.
            inv.resetTimers()
            com.engineerclient.misc.MasksUsed.clearUsed()
            inv.setEnabled(true)
            var captured: Triple<adm.ec.features.dungeon.InvincibilityTimer.ProcType, String, String>? = null
            inv.alertHookForTest = { proc, title, sub -> captured = Triple(proc, title, sub) }
            inv.triggerProc(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX)
            assertNotNull(captured)
            assertEquals(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX, captured.first)
            assertTrue(captured.second.contains("Phoenix Pet"))
            assertTrue(captured.third.contains("PROCCED!"))
            assertTrue(inv.activeRemainingSeconds(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX) > 0.0)
            assertTrue(inv.remainingSeconds(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX) > 0.0)
            assertTrue(com.engineerclient.misc.MasksUsed.shows(adm.ec.features.dungeon.InvincibilityTimer.ProcType.PHOENIX.ordinal, true))
        } finally {
            adm.line.Encoder.live = prevLive
            inv.alertHookForTest = prevHook
            inv.resetTimers()
            com.engineerclient.misc.MasksUsed.clearUsed()
            adm.features.masks.Masks.reset()
            inv.setEnabled(prevEnabled)
        }
    }

    @Test
    fun playerDisplayPuaAndUnicodeParsingFilteringStatsAndHealthMana() {
        val pd = adm.ec.features.player.PlayerDisplay
        val abl = adm.ec.skyblock.ActionBarListener
        val hm = com.engineerclient.misc.HealthMana
        val prevEnabled = pd.enabled
        val prevIcons = (pd.settings.first { it.name == "Show Icons" } as adm.ec.settings.impl.BooleanSetting).value
        val prevSepOv = (pd.settings.first { it.name == "Separate Overflow Mana" } as adm.ec.settings.impl.BooleanSetting).value
        val prevHideZero = (pd.settings.first { it.name == "Hide 0 Overflow" } as adm.ec.settings.impl.BooleanSetting).value
        val prevHealthColor = (pd.settings.first { it.name == "Health Color" } as adm.ec.settings.impl.ColorSetting).value
        val prevManaColor = (pd.settings.first { it.name == "Mana Color" } as adm.ec.settings.impl.ColorSetting).value
        val hideNames = listOf("Hide Health", "Hide Mana", "Hide Overflow Mana", "Hide Defense", "Hide Vitality", "Hide Secrets")
        val prevHides = hideNames.associateWith { n -> (pd.settings.first { it.name == n } as adm.ec.settings.impl.BooleanSetting).value }
        val prevArea = adm.ec.skyblock.LocationUtils.simOverrideArea
        val prevSb = adm.ec.skyblock.LocationUtils.simOverrideSkyblock
        val prevLive = adm.line.Encoder.live
        val prevLowHide = hm.hideThresholdHash()
        val prevHideLowSetting = (hm.run {
            val f = this::class.java.getDeclaredField("hideUnlessLowSetting").apply { isAccessible = true }
            f.get(this) as adm.ec.settings.impl.BooleanSetting
        })
        val prevHideLowVal = prevHideLowSetting.value
        val prevThreshSetting = (hm.run {
            val f = this::class.java.getDeclaredField("thresholdSetting").apply { isAccessible = true }
            f.get(this) as adm.ec.settings.impl.NumberSetting<Int>
        })
        val prevThreshVal = prevThreshSetting.value

        try {
            abl.reset()
            adm.line.Encoder.live = false
            // 1. PUA parsing works even when PlayerDisplay is disabled.
            pd.setEnabled(false)
            val puaBar = net.minecraft.network.chat.Component.empty()
                .append(net.minecraft.network.chat.Component.literal("2,450/2,450\uE010").withStyle(net.minecraft.ChatFormatting.RED))
                .append(net.minecraft.network.chat.Component.literal("     "))
                .append(net.minecraft.network.chat.Component.literal("1,340\uE008").withStyle(net.minecraft.ChatFormatting.GREEN))
                .append(net.minecraft.network.chat.Component.literal("     "))
                .append(net.minecraft.network.chat.Component.literal("1,820/2,000\uE003  600\uE017").withStyle(net.minecraft.ChatFormatting.AQUA))
                .append(net.minecraft.network.chat.Component.literal("     "))
                .append(net.minecraft.network.chat.Component.literal("142/150\uE028").withStyle(net.minecraft.ChatFormatting.DARK_RED))
            pd.filterOverlayMessage(puaBar)
            assertEquals(2450, abl.currentHealth)
            assertEquals(2450, abl.maxHealth)
            assertEquals(1340, abl.currentDefense)
            assertEquals(1820, abl.currentMana)
            assertEquals(2000, abl.maxMana)
            assertEquals(600, abl.overflowMana)
            assertEquals(142, abl.currentVitality)
            assertEquals(150, abl.maxVitality)
            assertTrue(abl.isVitalityShown)
            assertTrue(abl.hasRecentSkyblockBar())

            // Secrets replace Defense; Defense must be preserved, and mana w/o overflow resets overflowMana to 0.
            val secBar = "2,300/2,450\uE010     2/5 Secrets     1,900/2,000\uE003     69\uE027     10⁑     T3!     -42 Mana (Rapid-fire)     +163.7 Combat (1,560,940/2,000,000)"
            pd.filterActionBarPlain(secBar)
            assertEquals(2300, abl.currentHealth)
            assertEquals(1340, abl.currentDefense)
            assertEquals(1900, abl.currentMana)
            assertEquals(0, abl.overflowMana)
            assertEquals(2, abl.secretsFound)
            assertEquals(5, abl.secretsTotal)
            assertEquals(69, abl.trueDefense)
            assertEquals(10, abl.armorStacks)
            assertEquals(3, abl.terminatorStage)
            assertTrue(abl.shown(adm.ec.skyblock.ActionBarListener.Stat.SECRETS))
            assertTrue(abl.shown(adm.ec.skyblock.ActionBarListener.Stat.MANA_USE))
            assertTrue(abl.shown(adm.ec.skyblock.ActionBarListener.Stat.SKILL_XP))

            // 2. Classic Unicode icons parse cleanly too.
            val uniBar = "1,500/3,000❤ +120     900❈ Defense     1,000/1,500✎ Mana 450ʬ     120♨ Vitality"
            pd.filterActionBarPlain(uniBar)
            assertEquals(1500, abl.currentHealth)
            assertEquals(3000, abl.maxHealth)
            assertEquals(900, abl.currentDefense)
            assertEquals(1000, abl.currentMana)
            assertEquals(1500, abl.maxMana)
            assertEquals(450, abl.overflowMana)
            assertEquals(120, abl.currentVitality)
            assertEquals(120, abl.maxVitality)

            // 3. Filtering strips PUA & Unicode segments (including overflow independently of mana, and extra stats).
            pd.setEnabled(true)
            (pd.settings.first { it.name == "Hide Defense" } as adm.ec.settings.impl.BooleanSetting).value = true
            (pd.settings.first { it.name == "Hide Overflow Mana" } as adm.ec.settings.impl.BooleanSetting).value = true
            (pd.settings.first { it.name == "Hide Secrets" } as adm.ec.settings.impl.BooleanSetting).value = true
            val puaOut = pd.filterOverlayMessage(
                net.minecraft.network.chat.Component.empty()
                    .append(net.minecraft.network.chat.Component.literal("2,450/2,450\uE010").withStyle(net.minecraft.ChatFormatting.RED))
                    .append(net.minecraft.network.chat.Component.literal("     1,340\uE008     2/5 Secrets     1,820/2,000\uE003  600\uE017"))
            )
            assertNotNull(puaOut)
            assertTrue(puaOut.string.contains("2,450/2,450\uE010"))
            assertTrue(puaOut.string.contains("1,820/2,000\uE003"))
            assertFalse(puaOut.string.contains("1,340\uE008"))
            assertFalse(puaOut.string.contains("Secrets"))
            assertFalse(puaOut.string.contains("600\uE017"))

            // All hidden -> returns null.
            (pd.settings.first { it.name == "Hide Health" } as adm.ec.settings.impl.BooleanSetting).value = true
            (pd.settings.first { it.name == "Hide Mana" } as adm.ec.settings.impl.BooleanSetting).value = true
            assertEquals(null, pd.filterOverlayMessage(net.minecraft.network.chat.Component.literal("2,450/2,450\uE010     1,820/2,000\uE003")))

            // 4. Stats HUD still displays all stats even when Hide Health/Mana/Defense are enabled, formats commas, respects showIcons & hideZeroOverflow.
            (pd.settings.first { it.name == "Show Icons" } as adm.ec.settings.impl.BooleanSetting).value = false
            (pd.settings.first { it.name == "Separate Overflow Mana" } as adm.ec.settings.impl.BooleanSetting).value = false
            (pd.settings.first { it.name == "Hide 0 Overflow" } as adm.ec.settings.impl.BooleanSetting).value = true
            pd.filterActionBarPlain("2,450/2,450\uE010     1,340\uE008     1,820/2,000\uE003")
            val statsNoIcons = pd.buildStatsLines(example = false).map { it.first }
            assertTrue(statsNoIcons.any { it == "2,450/2,450" }, "Expected comma HP without icon: $statsNoIcons")
            assertTrue(statsNoIcons.any { it == "1,340 Def" }, "Expected comma Def without icon: $statsNoIcons")
            assertTrue(statsNoIcons.any { it == "1,820/2,000" }, "Expected Mana without +0 overflow or icon: $statsNoIcons")
            assertTrue(statsNoIcons.none { it.contains('✦') || it.contains('ʬ') || it.contains('❤') }, "No icons expected when showIcons=false: $statsNoIcons")

            // 5. All 7 individual HUDs + HealthMana bars are registered and live-wired.
            val hudNames = pd.settings.filterIsInstance<adm.ec.settings.impl.HUDSetting>().map { it.name }.toSet()
            for (expected in listOf("Health HUD", "Mana HUD", "Overflow Mana HUD", "Defense HUD", "Vitality HUD", "EHP HUD", "Speed HUD", "Stats HUD")) {
                assertTrue(expected in hudNames, "Missing PlayerDisplay HUD: $expected")
            }
            hm.install()
            val hudNamesAfter = pd.settings.filterIsInstance<adm.ec.settings.impl.HUDSetting>().map { it.name }.toSet()
            assertTrue("Health Bar HUD" in hudNamesAfter, "HealthMana Health Bar HUD should be registered")
            assertTrue("Mana Bar HUD" in hudNamesAfter, "HealthMana Mana Bar HUD should be registered")
            prevHideLowSetting.value = true
            prevThreshSetting.value = 50
            abl.currentHealth = 2000
            abl.maxHealth = 2000
            assertTrue(hm.hidesHealth())
            abl.currentHealth = 500
            assertFalse(hm.hidesHealth())

            // 6. LocationUtils.isInSkyblock accepts SKYBLOCK even with unknown/newer island mode.
            adm.ec.skyblock.LocationUtils.setSimOverride(null, null)
            adm.line.Core.read(1, adm.line.SessionLocation("mini1A", "SKYBLOCK", null, "foraging_2", null))
            assertTrue(adm.ec.skyblock.LocationUtils.isInSkyblock)
            assertEquals(adm.ec.skyblock.Island.Galatea, adm.ec.skyblock.LocationUtils.currentArea)

            // 7. Legacy config import restores individual PlayerDisplay HUDs.
            val dir = java.nio.file.Files.createTempDirectory("ec-pd-full")
            try {
                val admDir = dir.resolve("adm")
                java.nio.file.Files.createDirectories(admDir)
                java.nio.file.Files.writeString(
                    admDir.resolve("adm-config.json"),
                    """[{"name":"Player Display","enabled":true,"settings":{"Health HUD":{"x":123,"y":45,"scale":1.5,"enabled":true}}}]""",
                )
                adm.ec.features.ModuleManager.register(pd)
                val migrated = adm.ec.features.ModuleManager.importLegacyConfig(dir)
                assertTrue(migrated >= 1)
                val healthHudSetting = pd.settings.first { it.name == "Health HUD" } as adm.ec.settings.impl.HUDSetting
                assertTrue(healthHudSetting.value.enabled)
                assertEquals(123, healthHudSetting.value.x)
                assertEquals(45, healthHudSetting.value.y)
            } finally {
                dir.toFile().deleteRecursively()
            }
        } finally {
            adm.line.Core.reset()
            adm.ec.skyblock.LocationUtils.setSimOverride(prevArea, prevSb)
            adm.line.Encoder.live = prevLive
            prevHideLowSetting.value = prevHideLowVal
            prevThreshSetting.value = prevThreshVal
            (pd.settings.first { it.name == "Show Icons" } as adm.ec.settings.impl.BooleanSetting).value = prevIcons
            (pd.settings.first { it.name == "Separate Overflow Mana" } as adm.ec.settings.impl.BooleanSetting).value = prevSepOv
            (pd.settings.first { it.name == "Hide 0 Overflow" } as adm.ec.settings.impl.BooleanSetting).value = prevHideZero
            (pd.settings.first { it.name == "Health Color" } as adm.ec.settings.impl.ColorSetting).value = prevHealthColor
            (pd.settings.first { it.name == "Mana Color" } as adm.ec.settings.impl.ColorSetting).value = prevManaColor
            prevHides.forEach { (n, v) -> (pd.settings.first { it.name == n } as adm.ec.settings.impl.BooleanSetting).value = v }
            pd.setEnabled(prevEnabled)
            abl.reset()
        }
    }

    @Test
    fun nameMemoCachesNullAndHighlightLookClassifiesKinds() {
        var calls = 0
        val memo = adm.ec.utils.NameMemo<String?> { comp ->
            calls++
            if (comp.string.contains("keep")) "kept" else null
        }
        val missComp = net.minecraft.network.chat.Component.literal("§7Zombie 100❤")
        val hitComp = net.minecraft.network.chat.Component.literal("keep me")
        assertEquals(null, memo[null, missComp])
        assertEquals(null, memo[null, missComp])
        assertEquals(1, calls, "Expected null result to be cached")
        assertEquals("kept", memo[null, hitComp])
        assertEquals("kept", memo[null, hitComp])
        assertEquals(2, calls)
        memo.clear()
        assertEquals(null, memo[null, missComp])
        assertEquals(3, calls)

        // HighlightLook.kindOf handles formatting codes, PUA heart, and non-starred mobs without throwing.
        val hl = com.engineerclient.misc.HighlightLook
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.STAR, hl.kindOf("§6✯ §cZombie Soldier §e1.2M§c❤"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.STAR, hl.kindOf("§6✯§rSkeleton"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.TANK, hl.kindOf("§6✯ Withermancer §a500k\uE010"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.FEL, hl.kindOf("§6✯ Fel §a2M❤"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.MINI, hl.kindOf("§cLost Adventurer §a5M\uE010"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.MINI, hl.kindOf("§cKing Midas §a10M❤"))
        assertEquals(null, hl.kindOf("§cZombie Grunt §a120k❤"))
        assertEquals(null, hl.kindOf("§bWither Key"))
    }

    @Test
    fun highlightNonStarredClearMobNameAndConfigAlias() {
        val hl = adm.ec.features.dungeon.Highlight
        assertTrue(hl.settings.any { it.name == "Hide Non-Starred Names" })
        assertFalse(hl.settings.any { it.name == "Hide Non-Starred Mobs" })

        assertTrue(hl.isNonStarredClearMobName("§cZombie Grunt §a120k❤"))
        assertTrue(hl.isNonStarredClearMobName("§cWithermancer §a500k\uE010"))
        assertTrue(hl.isNonStarredClearMobName("§7Skeleton Master §a300k❤"))
        assertFalse(hl.isNonStarredClearMobName("§6✯ §cZombie Grunt §a120k❤"))
        assertFalse(hl.isNonStarredClearMobName("§cLost Adventurer §a5M❤"))
        assertFalse(hl.isNonStarredClearMobName("§bWither Key"))
        assertFalse(hl.isNonStarredClearMobName("§cShadow Assassin §a4M❤"))

        val prevEn = hl.enabled
        val prevVal = hl.hideNonStarred.value
        val dir = java.nio.file.Files.createTempDirectory("ec-hl-alias-test")
        try {
            val admDir = dir.resolve("adm")
            java.nio.file.Files.createDirectories(admDir)
            java.nio.file.Files.writeString(
                admDir.resolve("adm-config.json"),
                """[{"name":"Highlight","enabled":true,"settings":{"Hide Non-Starred Mobs":true}}]""",
            )
            hl.hideNonStarred.value = false
            hl.setEnabled(false)
            adm.ec.features.ModuleManager.register(hl)
            adm.features.admmeta.ImportFeature.importLegacyConfig(dir)
            assertTrue(hl.enabled)
            assertTrue(hl.hideNonStarred.value)
        } finally {
            hl.hideNonStarred.value = prevVal
            hl.setEnabled(prevEn)
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun terracottaTimerTracksFlowerPotUpdatesAndGiantsReset() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()
        val tt = adm.ec.features.boss.TerracottaTimer
        val prevEn = tt.enabled
        val prevFloor = adm.line.Run.floor
        try {
            tt.setEnabled(true)
            tt.resetForTest()
            adm.line.Core.read(1, adm.line.SessionLocation("m6", "SKYBLOCK", null, "dungeon", "The Catacombs"))
            adm.line.Run.start("m6")
            adm.line.Run.floorIs("F6")
            adm.line.Phases.reached("boss", 10, 1000L, true)

            val pos = net.minecraft.core.BlockPos(10, 68, 20)
            val potState = net.minecraft.world.level.block.Blocks.FLOWER_POT.defaultBlockState()
            val airState = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState()
            adm.ec.events.core.EventBus.post(adm.ec.events.BlockUpdateEvent(pos, airState, potState))
            assertEquals(1, tt.activePotCount())
            assertEquals(300, tt.nextPotTicks())

            // Duplicate update for the same pot does not double-count.
            adm.ec.events.core.EventBus.post(adm.ec.events.BlockUpdateEvent(pos, potState, potState))
            assertEquals(1, tt.activePotCount())

            // Server tick decrements countdown.
            adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
            assertEquals(299, tt.nextPotTicks())

            // Reverting from flower pot removes the entry early.
            adm.ec.events.core.EventBus.post(adm.ec.events.BlockUpdateEvent(pos, potState, airState))
            assertEquals(0, tt.activePotCount())

            // Master Mode F6 (M6) uses 240 ticks.
            adm.line.Run.floorIs("M6")
            adm.ec.events.core.EventBus.post(adm.ec.events.BlockUpdateEvent(pos, airState, potState))
            assertEquals(1, tt.activePotCount())
            assertEquals(240, tt.nextPotTicks())

            // Sadan giants line clears active pots and enters giants phase.
            adm.ec.events.core.EventBus.post(
                adm.ec.events.MessageEvent.Chat(net.minecraft.network.chat.Component.literal("[BOSS] Sadan: ENOUGH!"), false),
            )
            assertTrue(tt.isGiantsPhase())
            assertEquals(0, tt.activePotCount())
            adm.ec.events.core.EventBus.post(adm.ec.events.BlockUpdateEvent(pos, airState, potState))
            assertEquals(0, tt.activePotCount())

            // Restore floor string if needed by later test.
            if (prevFloor.isNotEmpty()) adm.line.Run.floorIs(prevFloor)
        } finally {
            tt.resetForTest()
            tt.setEnabled(prevEn)
            adm.line.Core.reset()
            adm.line.Run.reset()
        }
    }

    @Test
    fun bloodCampDefaultsToSingleBoxAndTracksMoveCountdown() {
        val bc = adm.ec.features.dungeon.BloodCamp
        val prevEn = bc.enabled
        try {
            assertFalse(bc.showPositionBox.value, "Blood Camp should draw a single predicted box by default")
            assertNotNull(adm.kit.HudEngine.byKey("ec_blood_camp_hud.blood_camp"))

            bc.setEnabled(true)
            bc.resetForTest()
            adm.line.Core.read(1, adm.line.SessionLocation("f7", "SKYBLOCK", null, "dungeon", "The Catacombs"))
            adm.line.Run.start("f7")
            adm.ec.events.core.EventBus.post(
                adm.ec.events.MessageEvent.Chat(
                    net.minecraft.network.chat.Component.literal("[BOSS] The Watcher: Ah, we meet again..."),
                    false,
                ),
            )
            assertEquals(adm.ec.features.dungeon.BloodCamp.MOVE_TICKS, bc.currentMoveTicks())
            adm.ec.events.core.EventBus.post(adm.ec.events.TickEvent.Server)
            assertEquals(adm.ec.features.dungeon.BloodCamp.MOVE_TICKS - 1, bc.currentMoveTicks())
        } finally {
            bc.resetForTest()
            bc.setEnabled(prevEn)
            adm.line.Core.reset()
            adm.line.Run.reset()
        }
    }

    @Test
    fun commandsExcludeEcAndMenuKeyAndApiConfigWork() {
        assertFalse("ec" in com.engineerclient.EngineerClient.COMMANDS, "/ec must not intercept Hypixel Ender Chest")
        assertTrue("adm" in com.engineerclient.EngineerClient.COMMANDS)
        assertTrue("engineerclient" in com.engineerclient.EngineerClient.COMMANDS)

        val ms = adm.features.admmeta.MenuSettings
        val prevKey = ms.menuKeyCode()
        val prevUrl = ms.apiProxyUrlSetting.value
        val prevApiKey = ms.hypixelApiKeySetting.value
        try {
            ms.setMenuKey(0)
            assertEquals(0, ms.menuKeyCode())
            assertEquals("None", ms.menuKeyName())
            ms.syncApiConfig("https://example-worker.workers.dev", "secret-123")
            assertEquals("https://example-worker.workers.dev", adm.ec.features.impl.render.ClickGUIModule.hypixelApiUrl)
            assertEquals("https://example-worker.workers.dev", adm.ec.utils.network.hypixelapi.HypixelData.effectiveProxyUrl())
            assertEquals("secret-123", adm.ec.utils.network.hypixelapi.HypixelData.apiKey)
            assertTrue(adm.ec.utils.network.hypixelapi.HypixelData.isConfigured())
            val ep = adm.ec.utils.network.hypixelapi.RequestUtils.resolveProfileEndpoint("abc123")
            assertNotNull(ep)
            assertEquals("https://example-worker.workers.dev/get/abc123", ep.first)
            assertTrue(ep.second.isEmpty())
            ms.syncApiConfig("", "direct-key")
            val direct = adm.ec.utils.network.hypixelapi.RequestUtils.resolveProfileEndpoint("abc123")
            assertNotNull(direct)
            assertEquals("https://api.hypixel.net/v2/skyblock/profiles?uuid=abc123", direct.first)
            assertEquals("direct-key", direct.second["API-Key"])
        } finally {
            ms.setMenuKey(prevKey)
            ms.syncApiConfig(prevUrl, prevApiKey)
        }
    }

    @Test
    fun partyUtilsTracksJoinPartyWithLeaveAndDisband() {
        val pu = adm.ec.skyblock.PartyUtils
        val prevYou = adm.line.Core.youNameOverride
        try {
            pu.reset()
            adm.line.Core.youNameOverride = "SelfPlayer"
            pu.handleChat("§eYou have joined §b[MVP+] LeaderGuy§e's party!", postEvents = false)
            pu.handleChat("You'll be partying with: [MVP+] LeaderGuy, Alice, [VIP] Bob, Charlie", postEvents = false)
            assertTrue(pu.isInParty)
            assertEquals(5, pu.memberCount)
            assertEquals("LeaderGuy", pu.partyLeader)
            assertTrue(pu.isLeader("LeaderGuy"))

            pu.handleChat("[VIP] Bob has left the party.", postEvents = false)
            assertEquals(4, pu.memberCount)

            pu.handleChat("LeaderGuy has disbanded the party!", postEvents = false)
            assertFalse(pu.isInParty)
            assertEquals(0, pu.memberCount)
        } finally {
            pu.reset()
            adm.line.Core.youNameOverride = prevYou
        }
    }

    @Test
    fun terminatorUltimateAndMagicalPowerHelpersWork() {
        val dp = com.engineerclient.skyblock.ItemTweaks.terminatorUltimateFromMeta(
            itemId = "TERMINATOR",
            displayName = "Terminator",
            enchantLevels = mapOf("ultimate_duplex" to 5),
            loreLines = emptyList(),
        )
        assertNotNull(dp)
        assertEquals("§c§l[Duplex V]", dp.first)
        assertEquals("§cDP", dp.second)

        val se = com.engineerclient.skyblock.ItemTweaks.terminatorUltimateFromMeta(
            itemId = "",
            displayName = "§dTerminator ✪✪✪✪✪",
            enchantLevels = emptyMap(),
            loreLines = listOf("§d§lSoul Eater V§9, Power VII"),
        )
        assertNotNull(se)
        assertEquals("§d§l[Soul Eater V]", se.first)
        assertEquals("§dSE", se.second)

        assertEquals(null, com.engineerclient.skyblock.ItemTweaks.terminatorUltimateFromMeta("HYPERION", "Hyperion", mapOf("ultimate_duplex" to 5), emptyList()))

        assertEquals(3, adm.ec.utils.magicalPowerForRarity("COMMON"))
        assertEquals(22, adm.ec.utils.magicalPowerForRarity("MYTHIC"))
        assertEquals(32, adm.ec.utils.magicalPowerForRarity("LEGENDARY", "HEGEMONY_ARTIFACT"))
        assertEquals(0, adm.ec.utils.magicalPowerForRarity("UNKNOWN"))
    }

    @Test
    fun betterPartyFinderHighlightsJoinableAndRejectsDupeOrFull() {
        val bpf = adm.ec.features.dungeon.BetterPartyFinder
        val joinableLore = listOf(
            "Dungeon Level Required: 35",
            "Members:",
            " Alice: Tank (38)",
            " Bob: Mage (40)",
        )
        val ok = bpf.parseListingLines(joinableLore, ownClass = adm.ec.skyblock.DungeonClass.ARCHER, ignoreCata = false, ignoreClass = false, ignoreOwn = false)
        assertNotNull(ok)
        assertEquals(35, ok.cataReq)
        assertTrue(ok.canJoin)
        assertEquals(2, ok.members.size)

        val dupe = bpf.parseListingLines(joinableLore, ownClass = adm.ec.skyblock.DungeonClass.MAGE, ignoreCata = false, ignoreClass = false, ignoreOwn = false)
        assertNotNull(dupe)
        assertFalse(dupe.canJoin, "Duplicate own class must mark listing non-joinable")

        val fullLore = listOf(
            "Catacombs Level Required: 30",
            "Members:",
            " A: Archer (35)",
            " B: Berserk (35)",
            " C: Healer (35)",
            " D: Mage (35)",
            " E: Tank (35)",
        )
        val full = bpf.parseListingLines(fullLore, ownClass = adm.ec.skyblock.DungeonClass.ARCHER, ignoreCata = false, ignoreClass = false, ignoreOwn = true)
        assertNotNull(full)
        assertFalse(full.canJoin, "Full 5/5 party must mark listing non-joinable")
    }

    @Test
    fun clearBreakdownAndSecretCreditFallbackNeverShowUnknownForSelf() {
        val sc = com.engineerclient.clearbreakdown.SecretCredit()
        sc.sighting("chest:1", "r1", "Main", setOf("MePlayer"), exact = true, atMs = 100L)
        sc.sighting("item:2", "r1", "Main", setOf("MePlayer"), exact = true, atMs = 200L)
        sc.sighting("item:3", "r1", "Main", setOf("MePlayer", "Mate"), exact = false, atMs = 300L)
        assertEquals(2, sc.seenBy("MePlayer"))
        assertEquals(0, sc.seenBy("Mate"))

        assertEquals(9, com.engineerclient.clearbreakdown.ClearBreakdown.resolveGained(isSelf = true, own = 9, before = 100L, after = 105L, seenCount = 2))
        assertEquals(5, com.engineerclient.clearbreakdown.ClearBreakdown.resolveGained(isSelf = true, own = null, before = 100L, after = 105L, seenCount = 2))
        assertEquals(2, com.engineerclient.clearbreakdown.ClearBreakdown.resolveGained(isSelf = true, own = null, before = null, after = null, seenCount = 2))
        assertEquals(null, com.engineerclient.clearbreakdown.ClearBreakdown.resolveGained(isSelf = false, own = null, before = null, after = null, seenCount = 0))
    }

    @Test
    fun croesusMatchesMasterModeRewardChestsAndDefaultsHudEnabled() {
        val c = adm.ec.features.dungeon.Croesus
        assertEquals(adm.ec.features.dungeon.Croesus.View.REWARD_CHEST, c.classifyView("Master Mode Bedrock Chest"))
        assertEquals(adm.ec.features.dungeon.Croesus.View.REWARD_CHEST, c.classifyView("Obsidian Chest"))
        val hudSetting = c.settings.first { it.name == "Croesus Chest HUD" } as adm.ec.settings.impl.HUDSetting
        assertTrue(hudSetting.value.enabled, "Croesus Chest HUD should be enabled by default so in-dungeon reward chests show overlay")
    }

    @Test
    fun dungeonWaypointsEtherwarpJsonRoundTrip() {
        val dw = adm.ec.features.dungeon.DungeonWaypoints
        val prev = dw.toJson()
        try {
            dw.fromJson("""{"rooms":{"TestRoom":[{"x":1.0,"y":70.0,"z":2.0,"color":-5635841,"filled":true,"depth":false,"sizeX":1.0,"sizeY":1.0,"sizeZ":1.0,"type":"ETHERWARP","title":"EW1"}]},"boss":[]}""")
            val list = dw.waypointsForRoom("TestRoom")
            assertEquals(1, list.size)
            assertEquals(adm.ec.features.dungeon.DungeonWaypoints.WaypointType.ETHERWARP, list[0].type)
            assertEquals("EW1", list[0].title)
        } finally {
            dw.fromJson(prev)
        }
    }

    @Test
    fun mapGeometryWorldToPixelIsContinuousAcrossCellBoundary() {
        val g = adm.ec.features.map.MapGeometry
        val p0 = g.worldToPixel(-169.01)
        val p1 = g.worldToPixel(-169.0)
        val p2 = g.worldToPixel(-168.5)
        val p3 = g.worldToPixel(-168.0)
        val p4 = g.worldToPixel(-167.99)
        assertTrue(p0 <= p1 && p1 < p2 && p2 < p3 && p3 <= p4, "worldToPixel must be monotonic: $p0, $p1, $p2, $p3, $p4")
        assertTrue((p3 - p1) <= g.GAP_PX + 0.01f, "Expected smooth gap transition across [31..32], got ${p3 - p1}")
    }

    @Test
    fun scoreboardNametagsDialogueCatchesLegacyBossLinesAndKeepsHealthTags() {
        val sn = com.engineerclient.render.ScoreboardNametags
        assertTrue(sn.isDialogue(net.minecraft.network.chat.Component.literal("§4§l....")))
        assertTrue(sn.isDialogue(net.minecraft.network.chat.Component.literal("[BOSS] Goldor: Who dares trespass?")))
        assertTrue(sn.isDialogue(net.minecraft.network.chat.Component.literal("§6What was that?")))
        assertTrue(sn.isDialogue(net.minecraft.network.chat.Component.literal("JERRY! RUN!")))
        assertFalse(sn.isDialogue(net.minecraft.network.chat.Component.literal("§c[Lv100] Zombie 500/500❤")))
        assertFalse(sn.isDialogue(net.minecraft.network.chat.Component.literal("§cInactive Terminal")))
        assertFalse(sn.isDialogue(net.minecraft.network.chat.Component.literal("§aActivated")))
    }

    @Test
    fun hudActiveWhenHidesInactiveSubfeatureAndEcEditorClearsSearchOnOpen() {
        var subActive = false
        val mod = object : adm.ec.features.Module("TestActiveWhen", adm.ec.features.Category.DUNGEON) {
            val h by HUD("CondHUD", toggleable = false) { 10 to 10 }.withActiveWhen { subActive }
        }
        mod.setEnabled(true)
        adm.ec.features.ModuleManager.register(mod)
        val kh = adm.kit.HudEngine.byKey("${mod.bridgeFeature.id}.condhud")
        assertNotNull(kh)
        assertFalse(kh.activeInGame(), "HUD must stay hidden when its activeWhen predicate is false")
        subActive = true
        assertTrue(kh.activeInGame(), "HUD must show when module enabled and activeWhen is true")

        val ed = adm.ec.features.EcModuleEditor(mod)
        ed.searchFilter = "old query"
        ed.open()
        assertEquals("", ed.searchFilter, "EcModuleEditor.open() must not retain stale search text")
    }

    @Test
    fun recorePreviewClearsOutsideMenuAndColumnsScaleClamps() {
        val dummyMod = object : adm.ec.features.Module("TestRecoreLook", adm.ec.features.Category.DUNGEON) {}
        val look = com.engineerclient.practice.LeapHighlightLook(
            module = dummyMod,
            dropdownName = "Look",
            shown = { true },
            there = "test",
            previewDesc = "test",
            color = adm.ec.utils.Color(255, 170, 0, 0.5f),
        )
        val prevOverride = com.engineerclient.practice.LeapHighlightLook.previewMenuCheckOverride
        val ms = adm.features.admmeta.MenuSettings
        val prevScale = ms.columnsScale.value
        try {
            var menuOpen = true
            com.engineerclient.practice.LeapHighlightLook.previewMenuCheckOverride = { menuOpen }
            look.setPreviewForTest(true)
            assertTrue(look.preview, "Preview should render while menu is open")
            menuOpen = false
            assertFalse(look.preview, "Preview must not render once menu is closed")
            menuOpen = true
            assertTrue(look.preview)
            com.engineerclient.practice.LeapHighlightLook.clearPreviews()
            assertFalse(look.preview, "clearPreviews() must turn Preview back off")

            ms.columnsScale.value = 1.25
            assertEquals(1.25f, ms.columnsScaleFactor(), 1e-4f)
            ms.columnsScale.value = 5.0
            assertEquals(2.0f, ms.columnsScaleFactor(), 1e-4f)
            ms.columnsScale.value = 0.1
            assertEquals(0.5f, ms.columnsScaleFactor(), 1e-4f)
        } finally {
            com.engineerclient.practice.LeapHighlightLook.previewMenuCheckOverride = prevOverride
            com.engineerclient.practice.LeapHighlightLook.clearPreviews()
            ms.columnsScale.value = prevScale
        }
    }

    @Test
    fun sharedApiProxyDiscoveryAndPrecedence() {
        val hd = adm.ec.utils.network.hypixelapi.HypixelData
        val prevOverride = hd.apiBaseUrl
        val prevDiscovered = hd.discoveredProxyUrl
        val prevKey = hd.apiKey
        val prevGui = adm.ec.features.impl.render.ClickGUIModule.hypixelApiUrl
        try {
            hd.apiBaseUrl = ""
            adm.ec.features.impl.render.ClickGUIModule.hypixelApiUrl = ""
            hd.discoveredProxyUrl = "https://shared.example.workers.dev"
            hd.apiKey = ""
            assertEquals("https://shared.example.workers.dev", hd.effectiveProxyUrl())
            assertEquals("shared", hd.effectiveProxySource())
            assertTrue(hd.isConfigured())

            hd.apiBaseUrl = "https://custom.example.workers.dev"
            assertEquals("https://custom.example.workers.dev", hd.effectiveProxyUrl())
            assertEquals("override", hd.effectiveProxySource())

            assertEquals(5 * 60 * 1000L, adm.ec.utils.network.hypixelapi.RequestUtils.SUMMARY_TTL_MS)
            assertEquals(2 * 60 * 1000L, adm.ec.utils.network.hypixelapi.RequestUtils.SECRETS_TTL_MS)
        } finally {
            hd.apiBaseUrl = prevOverride
            hd.discoveredProxyUrl = prevDiscovered
            hd.apiKey = prevKey
            adm.ec.features.impl.render.ClickGUIModule.hypixelApiUrl = prevGui
        }
    }

    @Test
    fun bowUltimateBadgesWorkAcrossAllBows() {
        val juju = com.engineerclient.skyblock.ItemTweaks.terminatorUltimateFromMeta(
            itemId = "JUJU_SHORTBOW",
            displayName = "§dJuju Shortbow",
            enchantLevels = mapOf("ultimate_soul_eater" to 5),
            loreLines = emptyList(),
        )
        assertNotNull(juju)
        assertEquals("§d§l[Soul Eater V]", juju.first)
        assertEquals("§dSE", juju.second)

        val lastBreath = com.engineerclient.skyblock.ItemTweaks.terminatorUltimateFromMeta(
            itemId = "LAST_BREATH",
            displayName = "§6Last Breath",
            enchantLevels = emptyMap(),
            loreLines = listOf("§d§lDuplex V§9, Power VII"),
        )
        assertNotNull(lastBreath)
        assertEquals("§c§l[Duplex V]", lastBreath.first)
        assertEquals("§cDP", lastBreath.second)

        assertTrue(com.engineerclient.skyblock.ItemTweaks.enabled, "ItemTweaks should be enabled by default for bow tags")
    }

    @Test
    fun betterPartyFinderDupeDetectionAndClearHiding() {
        val bpf = adm.ec.features.dungeon.BetterPartyFinder
        val detected = bpf.detectOwnClassFromLore(listOf("Dungeon Class", "Currently Selected: Archer"))
        assertEquals(adm.ec.skyblock.DungeonClass.ARCHER, detected)

        val listing = bpf.parseListingLines(
            loreLines = listOf(
                "Catacombs Level Required: 35",
                "Members:",
                " Alice: Archer (38)",
                " Bob: Mage (39)",
            ),
            ownClass = adm.ec.skyblock.DungeonClass.ARCHER,
            ignoreCata = false,
            ignoreClass = false,
            ignoreOwn = false,
        )
        assertNotNull(listing)
        assertFalse(listing.canJoin, "Dupe Archer listing must not be joinable")
        assertTrue(bpf.resolveListingHighlightArgb(listing.canJoin, showUnjoinable = false) == null)
        assertNotNull(bpf.resolveListingHighlightArgb(canJoin = true, showUnjoinable = false))

        assertFalse(bpf.shouldShowStatsHud(inDungeons = true), "PF HUD must hide inside dungeons/clear")
    }

    @Test
    fun storagePreviewKeyParsingAndHeaderRoundTrip() {
        val sp = com.engineerclient.skyblock.StoragePreview
        assertEquals("ec:3" to "Ender Chest #3", sp.parseContainerKey("Ender Chest (Page 3/9)"))
        assertEquals("bp:12" to "Backpack #12", sp.parseContainerKey("§6Jumbo Backpack§8 (Slot #12)"))
        assertEquals("ec:2" to "Ender Chest #2", sp.parseStorageIconKey("§aEnder Chest Page 2"))
        assertEquals("bp:4" to "Backpack #4", sp.parseStorageIconKey("§eBackpack Slot 4"))
        val raw = sp.encodeRawSnapshot("Backpack #4", 5, emptyList())
        assertEquals("Backpack #4" to 5, sp.decodeRawSnapshotHeader(raw))
    }

    @Test
    fun secretCounterSyncsGreenRoomAndDoorHighlightFiltersCurrentRoom() {
        val room = adm.ec.skyblock.DungeonRoom(
            name = "TestRoom",
            data = adm.ec.skyblock.RoomData(name = "TestRoom", type = adm.ec.skyblock.RoomType.NORMAL, secrets = 3),
        )
        room.foundSecrets = 1
        room.checkmark = adm.ec.skyblock.MapCheckmark.GREEN
        com.engineerclient.dungeon.SecretCounter.setCountForTest(1 to 3)
        com.engineerclient.dungeon.SecretCounter.syncCurrentRoomCheckmark(room)
        assertEquals(3 to 3, com.engineerclient.dungeon.SecretCounter.getCountForTest())
        assertEquals(3, room.foundSecrets)

        val dh = adm.ec.features.dungeon.DoorHighlight
        assertFalse(
            dh.shouldRenderDoorBox(
                inCurrentRoom = false,
                opened = false,
                predicted = false,
                type = adm.ec.skyblock.DoorType.WITHER,
                runOpen = true,
                onlyCurrent = true,
            ),
            "Doors outside current room must not render when Only Current Room is enabled",
        )
        assertTrue(
            dh.shouldRenderDoorBox(
                inCurrentRoom = true,
                opened = false,
                predicted = false,
                type = adm.ec.skyblock.DoorType.WITHER,
                runOpen = true,
                onlyCurrent = true,
            ),
        )
    }

    @Test
    fun mapDecorationsStayStableAndNoPartySwapOnMissingLiveEntity() {
        val tracker = adm.ec.features.map.DungeonMapItemTracker
        val decs = listOf(
            adm.ec.features.map.DungeonMapItemTracker.RawDecoration(-80, -80, 0, false),
            adm.ec.features.map.DungeonMapItemTracker.RawDecoration(40, 40, 4, false),
        )
        val w0 = tracker.decorationToWorld(-80, -80, 0, 12, 12, 16)
        val w1 = tracker.decorationToWorld(40, 40, 4, 12, 12, 16)
        val matched = tracker.matchDecorationsToParty(
            decorations = decs,
            livingMates = listOf("Alpha", "Beta"),
            livePositions = emptyMap(),
            lastKnown = mapOf(
                "alpha" to (w1.first to w1.second),
                "beta" to (w0.first to w0.second),
            ),
            startX = 12,
            startZ = 12,
            roomSize = 16,
        )
        assertEquals(w1.first, matched.getValue("Alpha").worldX, 0.01)
        assertEquals(w0.first, matched.getValue("Beta").worldX, 0.01)
    }

    @Test
    fun tickTimersLightningDevArrowsHitboxesAndTeammateHighlight() {
        com.engineerclient.dungeon.TickTimers.resetForTest()
        com.engineerclient.dungeon.TickTimers.handleChatForTest(com.engineerclient.dungeon.F7Boss.STORM_START)
        com.engineerclient.dungeon.TickTimers.handleChatForTest("[BOSS] Storm: ENERGY HEED MY CALL!")
        assertNotNull(com.engineerclient.dungeon.TickTimers.gigaTicksLeftForTest())

        com.engineerclient.devices.DevArrows.restart()
        com.engineerclient.devices.DevArrows.applyTargetTransitionForTest(2, oldWasEmerald = false, newIsEmerald = true, newIsBlue = false)
        assertEquals(2, com.engineerclient.devices.DevArrows.targetPositionForTest())
        com.engineerclient.devices.DevArrows.applyTargetTransitionForTest(2, oldWasEmerald = false, newIsEmerald = false, newIsBlue = true)
        assertTrue(com.engineerclient.devices.DevArrows.isMarkedForTest(2))
        assertEquals(-1, com.engineerclient.devices.DevArrows.targetPositionForTest())

        assertEquals(
            2,
            com.engineerclient.terminals.P3Terminals.resolveLiveSection(
                chat = 0, doneBound = 0, inP3 = true, progressRunning = true, progressSection = 2, doorSec = 1, coreOpened = false,
            ),
        )
        assertEquals(
            1,
            com.engineerclient.terminals.P3Terminals.resolveLiveSection(
                chat = 0, doneBound = 0, inP3 = true, progressRunning = false, progressSection = 1, doorSec = 1, coreOpened = false,
            ),
        )

        val mage = adm.ec.skyblock.DungeonPlayer(name = "TestMage", clazz = adm.ec.skyblock.DungeonClass.MAGE)
        val expectedMage = adm.ec.features.dungeon.LeapMenu.highlightColorFor(mage)
        assertEquals(
            expectedMage.rgba,
            adm.ec.features.dungeon.Highlight.resolveTeammateColor(mage, matchLeap = true).rgba,
        )
        assertEquals(
            adm.ec.features.dungeon.ClassColors.mage.rgba,
            adm.ec.features.map.SampleMapLayout.classColor("Mage"),
        )
    }

    @Test
    fun cleanChatCategoriesHideSelectivelyAndKeepCountdownVisibleByDefault() {
        val raw = com.engineerclient.chat.ChatRules.bundledText()
        assertNotNull(raw, "res/chat/hidden.json must be bundled")
        val root = com.google.gson.JsonParser.parseString(raw).asJsonObject
        for (sec in listOf("custom", "block")) {
            val arr = root.getAsJsonArray(sec)
            assertTrue(arr.size() > 0)
            for (el in arr) {
                val catId = el.asJsonObject.get("category")?.asString
                assertNotNull(
                    com.engineerclient.chat.ChatCategory.fromId(catId),
                    "Invalid or missing category '$catId' in $sec: $el",
                )
            }
        }

        val rules = com.engineerclient.chat.ChatRules.bundled()
        assertTrue(rules.invalid.isEmpty(), "Bundled rules must have zero invalid regexes: ${rules.invalid}")

        // Countdown visible by default, hidden when enabled
        assertFalse(com.engineerclient.chat.ChatCategory.COUNTDOWN.defaultHide)
        for (line in listOf("Starting in 5 seconds.", "Starting in 1 second.")) {
            val m = rules.match(line) { true }
            assertNotNull(m, "Expected '$line' to match a rule")
            assertEquals(com.engineerclient.chat.ChatCategory.COUNTDOWN, m.category)
            assertTrue(rules.match(line) { it.defaultHide } == null, "'$line' must remain visible under default toggles")
        }

        // Disabling BOSS_DIALOGUE allows [BOSS] lines through while other categories still hide
        assertTrue(rules.match("[BOSS] Storm: Pathetic Maxor, just like expected.") { it != com.engineerclient.chat.ChatCategory.BOSS_DIALOGUE } == null)
        assertNotNull(rules.match("Creeper Veil Activated!") { it != com.engineerclient.chat.ChatCategory.BOSS_DIALOGUE })

        // Disabling ABILITIES allows Creeper Veil through while BLESSINGS still hides dungeon buff
        assertTrue(rules.match("Creeper Veil Activated!") { it != com.engineerclient.chat.ChatCategory.ABILITIES } == null)
        assertNotNull(rules.match("DUNGEON BUFF! You found a Blessing of Power IV!") { it != com.engineerclient.chat.ChatCategory.ABILITIES })

        // Huge Explosive Shot "show" exception still passes even with COMBAT enabled
        assertTrue(rules.match("Your Explosive Shot hit 5 enemies for 1,234,567,890 damage.") { true } == null)

        // User custom rules default to CUSTOM and obey the CUSTOM toggle
        val user = com.engineerclient.chat.ChatRules.parse("""{"custom":[{"regex":"^Hello test$","action":"block"}]}""")
        assertNotNull(user.match("Hello test") { it == com.engineerclient.chat.ChatCategory.CUSTOM })
        assertTrue(user.match("Hello test") { it != com.engineerclient.chat.ChatCategory.CUSTOM } == null)
    }

    @Test
    fun itemAbilityCooldownParsingCdrFormattingAndChatSync() {
        val cd = adm.ec.features.player.ItemAbilityCooldown
        cd.clearAllForTest()

        assertEquals(5.0, cd.parseLoreCooldownSeconds(listOf("§6Ability: Ice Spray §e§lRIGHT CLICK", "§8Cooldown: §a5s"))!!, 1e-6)
        assertEquals(1.5, cd.parseLoreCooldownSeconds(listOf("Cooldown: 1.5s"))!!, 1e-6)
        assertTrue(cd.parseLoreCooldownSeconds(listOf("No cooldown here")) == null)

        val hyp = cd.resolveSpec("HYPERION", emptyList())
        assertNotNull(hyp)
        assertEquals(5.0, hyp.baseSeconds, 1e-6)

        val custom = cd.resolveSpec("MY_TEST_WAND", listOf("Cooldown: 8s"))
        assertNotNull(custom)
        assertEquals(8.0, custom.baseSeconds, 1e-6)

        // Mage CDR: level 30 -> 25% + 15% = 40% solo, 20% dupe
        assertEquals(6.0, cd.effectiveCooldownSeconds(10.0, mageCdrAllowed = true, inDungeon = true, clazz = adm.ec.skyblock.DungeonClass.MAGE, classLvl = 30, dupeMage = false, applyCdr = true), 1e-6)
        assertEquals(8.0, cd.effectiveCooldownSeconds(10.0, mageCdrAllowed = true, inDungeon = true, clazz = adm.ec.skyblock.DungeonClass.MAGE, classLvl = 30, dupeMage = true, applyCdr = true), 1e-6)
        assertEquals(10.0, cd.effectiveCooldownSeconds(10.0, mageCdrAllowed = false, inDungeon = true, clazz = adm.ec.skyblock.DungeonClass.MAGE, classLvl = 30, dupeMage = false, applyCdr = true), 1e-6)

        assertEquals("24", cd.formatCountdown(23.2))
        assertEquals("4.2", cd.formatCountdown(4.2))

        val now = 1_000_000L
        assertTrue(cd.handleChatLine("This ability is on cooldown for 3.2s.", heldItemId = "ICE_SPRAY_WAND", nowMs = now))
        assertEquals(3.2, cd.remainingSeconds("ICE_SPRAY_WAND", now), 0.05)

        assertTrue(cd.handleChatLine("Bonzo's Mask saved your life!", nowMs = now))
        assertEquals(180.0, cd.remainingSeconds("BONZO_MASK", now), 0.1)

        assertTrue(cd.handleChatLine("Ice Spray is now available!", heldItemId = "ICE_SPRAY_WAND", nowMs = now))
        assertEquals(0.0, cd.remainingSeconds("ICE_SPRAY_WAND", now), 1e-6)

        cd.clearAllForTest()
    }

    @Test
    fun pfGlassDoorsMinibossesLightingDefaultsAndP3Gates() {
        // PF rank-prefixed Berserker dupe detection & Party Full
        val dupeLore = listOf(
            "Members:",
            "• [MVP+] Alpha: Berserker (45)",
            "[VIP] Beta: Mage (Level 44)",
            "Catacombs Level Required: 40",
        )
        val dupeInfo = adm.ec.features.dungeon.BetterPartyFinder.parseListingLines(
            dupeLore,
            ownClass = adm.ec.skyblock.DungeonClass.BERSERK,
            ignoreCata = false,
            ignoreClass = false,
            ignoreOwn = false,
        )
        assertNotNull(dupeInfo)
        assertEquals(2, dupeInfo.members.size)
        assertFalse(dupeInfo.canJoin, "Duplicate Berserker class must mark party unjoinable")

        val fullInfo = adm.ec.features.dungeon.BetterPartyFinder.parseListingLines(
            listOf("Members:", "Party Full"),
            ownClass = adm.ec.skyblock.DungeonClass.TANK,
            ignoreCata = false,
            ignoreClass = false,
            ignoreOwn = false,
        )
        assertNotNull(fullInfo)
        assertFalse(fullInfo.canJoin, "Party Full must mark listing unjoinable")

        // PF stats HUD defaults off & old PartyFeature highlighter defaults off
        assertFalse(adm.ec.features.dungeon.BetterPartyFinder.shouldShowStatsHud(inDungeons = false, inPfContext = true))
        assertFalse(adm.features.party.PartyFeature.finderOverlay)

        // Door glass fill alpha is translucent
        val glassAlpha = adm.ec.features.dungeon.DoorHighlight.renderDoorFillAlpha(0.85f, adm.ec.features.dungeon.DoorHighlight.DoorStyle.GLASS)
        assertTrue(glassAlpha in 0.16f..0.34f, "Expected translucent glass alpha, got $glassAlpha")
        assertEquals(0f, adm.ec.features.dungeon.DoorHighlight.renderDoorFillAlpha(0.85f, adm.ec.features.dungeon.DoorHighlight.DoorStyle.OUTLINE), 1e-6f)

        // Miniboss & Shadow Assassin kindOf matching with and without heart symbol
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.MINI, com.engineerclient.misc.HighlightLook.kindOf("§cLost Adventurer"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.MINI, com.engineerclient.misc.HighlightLook.kindOf("§cFrozen Adventurer 12M❤"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.MINI, com.engineerclient.misc.HighlightLook.kindOf("§6Angry Archaeologist"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.MINI, com.engineerclient.misc.HighlightLook.kindOf("§eKing Midas"))
        assertEquals(com.engineerclient.misc.HighlightLook.Kind.ASSASSIN, com.engineerclient.misc.HighlightLook.kindOf("§5Shadow Assassin"))

        // P3 terminal live section strictly suppressed outside P3 (P1/P2/P4/P5)
        assertTrue(com.engineerclient.terminals.P3Terminals.isStrictlyNonP3Phase(adm.ec.skyblock.M7Phases.P1, adm.ec.skyblock.M7Phases.Unknown))
        assertTrue(com.engineerclient.terminals.P3Terminals.isStrictlyNonP3Phase(adm.ec.skyblock.M7Phases.P2, adm.ec.skyblock.M7Phases.P2))
        assertFalse(com.engineerclient.terminals.P3Terminals.isStrictlyNonP3Phase(adm.ec.skyblock.M7Phases.P3, adm.ec.skyblock.M7Phases.P3))
        assertEquals(
            0,
            com.engineerclient.terminals.P3Terminals.resolveLiveSection(
                chat = 1, doneBound = 1, inP3 = true, progressRunning = true, progressSection = 1, doorSec = 1, coreOpened = false, nonP3Phase = true,
            ),
        )

        // DevArrows render gate and reset behavior
        assertTrue(com.engineerclient.devices.DevArrows.shouldRenderForTest(inP3 = true, inRoom = true, completed = false))
        assertFalse(com.engineerclient.devices.DevArrows.shouldRenderForTest(inP3 = true, inRoom = false, completed = false))
        assertFalse(com.engineerclient.devices.DevArrows.shouldRenderForTest(inP3 = true, inRoom = true, completed = true))
        com.engineerclient.devices.DevArrows.applyTargetTransitionForTest(4, oldWasEmerald = false, newIsEmerald = true, newIsBlue = false)
        assertEquals(4, com.engineerclient.devices.DevArrows.targetPositionForTest())
        com.engineerclient.devices.DevArrows.restart()
        assertEquals(-1, com.engineerclient.devices.DevArrows.targetPositionForTest())
        assertFalse(com.engineerclient.devices.DevArrows.isMarkedForTest(4))

        // Core defaults enabled & safer defaults for lighting, P3, and i4
        assertTrue(com.engineerclient.render.Visibility.enabled)
        assertTrue(com.engineerclient.dungeon.ClearInfo.enabled)
        assertTrue(adm.ec.features.dungeon.Highlight.enabled)
        assertTrue(com.engineerclient.dungeon.TickTimers.enabled)
        assertFalse(com.engineerclient.terminals.TerminalSection.showOtherSections)
        assertFalse(com.engineerclient.devices.Devices.depthCheck)
        assertFalse(adm.features.performance.Performance.lightBypass)
    }

    @Test
    fun performanceHudPolarityAndTermSimRandomPool() {
        val ecPerf = com.engineerclient.visual.Performance
        val legacyPerf = adm.features.performance.Performance
        val prevEnabled = ecPerf.enabled
        try {
            assertTrue(ecPerf.isPerfHudEnabledForTest(), "EC Performance HUD must default enabled")
            ecPerf.setEnabled(false)
            val legacyHud = adm.kit.HudEngine.byKey("performance.perf_hud")
            assertNotNull(legacyHud, "Expected performance.perf_hud to be registered")
            assertFalse(legacyHud.activeInGame(), "Legacy perf_hud must stay off when Performance module is disabled")
            assertFalse(legacyPerf.performanceHud)
        } finally {
            ecPerf.setEnabled(prevEnabled)
        }

        // /termsim random includes all 6 terminal types by default and respects per-type toggles
        val allTypes = com.engineerclient.terminals.TermSimulator.enabledRandomPool()
        assertEquals(com.engineerclient.terminals.TerminalTypes.entries.toList(), allTypes)

        val onlyMelody = com.engineerclient.terminals.TermSimulator.enabledRandomPool { it == com.engineerclient.terminals.TerminalTypes.MELODY }
        assertEquals(listOf(com.engineerclient.terminals.TerminalTypes.MELODY), onlyMelody)
        assertEquals(
            com.engineerclient.terminals.TerminalTypes.MELODY,
            com.engineerclient.terminals.TermSimulator.rollRandomType({ it == com.engineerclient.terminals.TerminalTypes.MELODY }),
        )

        assertTrue(com.engineerclient.terminals.TermSimulator.enabledRandomPool { false }.isEmpty())
        assertTrue(com.engineerclient.terminals.TermSimulator.rollRandomType({ false }) == null)
    }

    @Test
    fun legacyEcConfigSupportsArrayAndObjectFormatsAndAllPaths() {
        val arrRoot = com.google.gson.JsonParser.parseString(
            """[{"name":"Visibility","enabled":true,"settings":{"Fullbright":false}}]""",
        )
        val arrMap = adm.ec.features.ModuleManager.parseLegacyModulesElement(arrRoot)
        assertEquals(setOf("Visibility"), arrMap.keys)

        val objRoot = com.google.gson.JsonParser.parseString(
            """{"Clear Info":{"enabled":true,"settings":{"Enable Room Alerts":true}}}""",
        )
        val objMap = adm.ec.features.ModuleManager.parseLegacyModulesElement(objRoot)
        assertEquals(setOf("Clear Info"), objMap.keys)

        val tmpDir = java.nio.file.Files.createTempDirectory("ec_legacy_test")
        try {
            val ecDir = tmpDir.resolve("engineerclient")
            java.nio.file.Files.createDirectories(ecDir)
            java.nio.file.Files.writeString(
                ecDir.resolve("engineerclient.json"),
                """
                [
                  {
                    "name": "Melody Message",
                    "enabled": true,
                    "settings": {
                      "Show Player": "CLASS"
                    }
                  },
                  {
                    "name": "Livid Solver",
                    "enabled": true,
                    "settings": {
                      "Timer Prefix": true
                    }
                  },
                  {
                    "name": "Performance",
                    "enabled": true,
                    "settings": {
                      "Performance HUD": {"x": 15, "y": 25, "scale": 1.5, "enabled": true}
                    }
                  }
                ]
                """.trimIndent(),
            )
            assertTrue(ImportFeature.isAvailable(ImportFeature.Source.LEGACY, tmpDir))

            val melodyMod = adm.ec.features.boss.MelodyMessage
            val lividMod = adm.ec.features.boss.LividSolver
            adm.ec.features.ModuleManager.register(melodyMod, lividMod)

            val prevPrefix = lividMod.settings.firstOrNull { it.name == "Timer Prefix" }?.let { (it as? adm.ec.settings.impl.StringSetting)?.value }
            val imported = ImportFeature.importLegacyConfig(tmpDir)
            assertTrue(imported > 0, "Expected settings imported from engineerclient/engineerclient.json")

            val showPlayer = melodyMod.settings.firstOrNull { it.name == "Show Player" } as? adm.ec.settings.impl.BooleanSetting
            assertEquals(true, showPlayer?.value, "Legacy Show Player='CLASS' must convert to true")

            val timerPrefix = lividMod.settings.firstOrNull { it.name == "Timer Prefix" } as? adm.ec.settings.impl.StringSetting
            if (timerPrefix != null) {
                assertFalse(timerPrefix.value == "true", "Boolean Timer Prefix must not corrupt string setting to 'true'")
                if (prevPrefix != null) timerPrefix.value = prevPrefix
            }

            assertFalse(adm.features.performance.Performance.performanceHud, "Importing legacy config must not re-enable inverted legacy perf_hud")
        } finally {
            tmpDir.toFile().deleteRecursively()
        }

        val tmpAdmDir = java.nio.file.Files.createTempDirectory("ec_legacy_root_adm")
        try {
            java.nio.file.Files.writeString(tmpAdmDir.resolve("adm-config.json"), "[]")
            assertTrue(ImportFeature.isAvailable(ImportFeature.Source.LEGACY, tmpAdmDir))
        } finally {
            tmpAdmDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun blazePuzzleMatchesHigherLowerRoomNamesParsesHpAndOrder() {
        val bp = adm.ec.features.puzzles.BlazePuzzle
        assertTrue(bp.isBlazeRoomName("Higher Blaze"))
        assertTrue(bp.isBlazeRoomName("Lower Blaze"))
        assertTrue(bp.isBlazeRoomName("Higher Or Lower"))
        assertTrue(bp.isBlazeRoomName("Blaze"))
        assertFalse(bp.isBlazeRoomName("Boulder"))
        assertFalse(bp.isBlazeRoomName(null))

        assertEquals(54123L, bp.parseHp("§8[§7Lv15§8] §cBlaze §a54,123§f/§a54,123§c❤"))
        assertEquals(54123L, bp.parseHp("Blaze 12,000/54,123❤"))
        assertEquals(5500L, bp.parseHp("Blaze 5.5k/5.5k❤"))
        assertEquals(3200L, bp.parseHp("Blaze 3,200❤"))
        assertTrue(bp.parseHp("Blaze 0/54,123❤") == null)

        // Hypixel Higher/Lower Blaze rule:
        // Higher Blaze (top chest) -> shoot lowest HP to highest HP (descending = false)
        // Lower Blaze (bottom chest) -> shoot highest HP to lowest HP (descending = true)
        assertFalse(bp.resolveDescending("Higher Blaze", topChestFound = true, bottomChestFound = false, avgBlazeY = null))
        assertTrue(bp.resolveDescending("Higher Blaze", topChestFound = false, bottomChestFound = true, avgBlazeY = null))
        assertFalse(bp.resolveDescending("Blaze", topChestFound = false, bottomChestFound = false, avgBlazeY = 92.0))
        assertTrue(bp.resolveDescending("Blaze", topChestFound = false, bottomChestFound = false, avgBlazeY = 42.0))
        assertFalse(bp.resolveDescending("Higher Blaze", topChestFound = false, bottomChestFound = false, avgBlazeY = null))
        assertTrue(bp.resolveDescending("Lower Blaze", topChestFound = false, bottomChestFound = false, avgBlazeY = null))

        // Arrow trajectory prediction blocks shooting a non-target Blaze (index > 0) and allows shooting index 0
        val boxes = listOf(
            net.minecraft.world.phys.AABB(0.0, 69.0, 9.5, 1.0, 71.0, 10.5),   // index 0 = target
            net.minecraft.world.phys.AABB(5.0, 69.0, 9.5, 6.0, 71.0, 10.5),   // index 1 = wrong blaze
        )
        assertEquals(0, bp.firstHitIndexAlongRay(net.minecraft.world.phys.Vec3(0.5, 70.0, 0.0), net.minecraft.world.phys.Vec3(0.0, 0.0, 3.0), boxes))
        assertEquals(1, bp.firstHitIndexAlongRay(net.minecraft.world.phys.Vec3(5.5, 70.0, 0.0), net.minecraft.world.phys.Vec3(0.0, 0.0, 3.0), boxes))
        assertEquals(-1, bp.firstHitIndexAlongRay(net.minecraft.world.phys.Vec3(-5.0, 70.0, 0.0), net.minecraft.world.phys.Vec3(0.0, 0.0, 3.0), boxes))

        assertTrue(adm.ec.features.puzzles.PuzzleSolvers.enabled)
    }

    @Test
    fun pfMortClassDetectionChatStackScoreDoorsMapSecretsAndLeapFixes() {
        val bpf = adm.ec.features.dungeon.BetterPartyFinder
        // Mort Catacombs Gate / tab list / Dungeon Classes icon detection
        assertEquals(adm.ec.skyblock.DungeonClass.ARCHER, bpf.detectOwnClassFromLore(listOf("Currently Selected: Archer")))
        assertEquals(adm.ec.skyblock.DungeonClass.MAGE, bpf.detectOwnClassFromLore(listOf("Dungeon Class: Mage")))
        assertEquals(
            adm.ec.skyblock.DungeonClass.BERSERK,
            bpf.detectOwnClassFromLore(listOf("SELECTED"), itemName = "Berserk"),
        )
        assertTrue(bpf.detectOwnClassFromLore(listOf("Click to select!"), itemName = "Archer") == null)

        // Never falsely highlight green when own class is UNKNOWN on a 4/5 party
        val poochLore = listOf(
            "PoochSword's Party",
            "Dungeon Level Required: 31",
            "Members:",
            "StevesPickaxe: Berserk (29)",
            "PoochSword: Healer (30)",
            "HeroGamer4365: Mage (36)",
            "SMI_1386: Archer (30)",
            "Empty",
        )
        assertFalse(bpf.parseListingLines(poochLore, ownClass = adm.ec.skyblock.DungeonClass.UNKNOWN, ignoreCata = false, ignoreClass = false, ignoreOwn = false)!!.canJoin)
        assertTrue(bpf.parseListingLines(poochLore, ownClass = adm.ec.skyblock.DungeonClass.TANK, ignoreCata = false, ignoreClass = false, ignoreOwn = false)!!.canJoin)
        assertFalse(bpf.parseListingLines(poochLore, ownClass = adm.ec.skyblock.DungeonClass.ARCHER, ignoreCata = false, ignoreClass = false, ignoreOwn = false)!!.canJoin)

        // Compact chat normalization strips formatting, invisible chars, and trailing (N)
        assertEquals(
            "Hello world!",
            com.engineerclient.render.Visibility.normalizeStackKey("§aHello\u00A0 world! §7(4)"),
        )

        // ScoreTime parses both MM:SS and 1h 2m 3s
        assertEquals(195, com.engineerclient.dungeon.ScoreTime.runSeconds("03:15"))
        assertEquals(3723, com.engineerclient.dungeon.ScoreTime.runSeconds("1h 2m 3s"))
        assertEquals(-1, com.engineerclient.dungeon.ScoreTime.runSeconds("invalid"))

        // DungeonScore.skill deducts 10 per uncompleted puzzle
        adm.line.DungeonScore.reset()
        adm.line.DungeonScore.setCounts(completedRooms = 10, totalRooms = 10, puzzlesFailed = 0)
        adm.line.DungeonScore.readTabLine("Puzzles: (3)")
        assertEquals(70, adm.line.DungeonScore.skill)

        // DevArrows re-arms on emerald target and rejects S1-S3 teammate completions
        com.engineerclient.devices.DevArrows.restart()
        assertFalse(com.engineerclient.devices.DevArrows.shouldCompleteFromChat(section = 1, inRoom = true, isSelf = false, markedCount = 2))
        assertTrue(com.engineerclient.devices.DevArrows.shouldCompleteFromChat(section = 4, inRoom = false, isSelf = false, markedCount = 0))
        com.engineerclient.devices.DevArrows.applyTargetTransitionForTest(3, oldWasEmerald = false, newIsEmerald = true, newIsBlue = false)
        assertFalse(com.engineerclient.devices.DevArrows.isDeviceCompleteForTest())

        // DoorHighlight defaults enabled & through walls
        assertTrue(adm.ec.features.dungeon.DoorHighlight.enabled)
        assertTrue(adm.ec.features.dungeon.DoorHighlight.doorThroughWalls.value)

        // Map secrets label formats found/max (0/5, 3/5)
        assertEquals("0/5", adm.ec.features.map.SampleMapLayout.formatRoomLabel(adm.ec.features.map.RoomTextOption.SECRETS, "Hall", 5, 0))
        assertEquals("Hall 3/5", adm.ec.features.map.SampleMapLayout.formatRoomLabel(adm.ec.features.map.RoomTextOption.BOTH, "Hall", 5, 3))

        // LeapMenu auto-fits inside small viewports and never overrides camera when toggles are off
        val (_, rects) = adm.ec.features.dungeon.LeapMenu.computeCardLayout(427, 240, 2.0f)
        assertTrue(rects.all { it[0] >= 0 && it[1] >= 0 && it[2] <= 427 && it[3] <= 240 })
        assertTrue(adm.ec.features.dungeon.LeapMenu.visualLook(0f) == null)
    }

    @Test
    fun tickTimersClearJoinsCombinedAndSupportsCountUpAndDown() {
        val tt = com.engineerclient.dungeon.TickTimers
        adm.ec.features.ModuleManager.register(tt)
        val combineSetting = tt.settings.first { it.name == "Combine Timers" } as adm.ec.settings.impl.BooleanSetting
        val clearOnSetting = tt.settings.first { it.name == "Clear Timer" } as adm.ec.settings.impl.BooleanSetting
        @Suppress("UNCHECKED_CAST")
        val clearCountSetting = tt.settings.first { it.name == "Clear Count" } as adm.ec.settings.impl.SelectorSetting<com.engineerclient.dungeon.TickTimers.ClearCount>
        val prevEnabled = tt.enabled
        val prevCombine = combineSetting.value
        val prevClearOn = clearOnSetting.value
        val prevClearCount = clearCountSetting.value
        try {
            adm.ec.utils.ServerUtils.reset()
            com.engineerclient.dungeon.F7Boss.resetForTest()
            tt.resetForTest()
            tt.setEnabled(true)
            combineSetting.value = true
            clearOnSetting.value = true
            clearCountSetting.value = com.engineerclient.dungeon.TickTimers.ClearCount.DOWN

            // Combined HUD must render in BOTH Clear and Boss phases.
            assertEquals(adm.kit.HudPhase.BOTH, tt.combinedHudPhaseForTest())

            // Count Down: starts at 54.0s, ticks down every 2 ticks (0.1s), resets to 4.0s when portal spawns.
            adm.ec.utils.ServerUtils.serverTicks = 100L
            tt.handleChatForTest("[BOSS] The Watcher: Oh... hello?")
            assertEquals("54.0", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 102L
            assertEquals("53.9", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 104L
            assertEquals("53.8", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 300L
            assertEquals("44.0", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 500L
            tt.handleChatForTest("[BOSS] The Watcher: You have proven yourself. You may pass.")
            assertEquals("4.0", tt.combinedTextForTest()?.first)

            // Count Up: starts at 0.0s, keeps counting past 50s while portal not yet open, hands off to Maxor.
            tt.resetForTest()
            clearCountSetting.value = com.engineerclient.dungeon.TickTimers.ClearCount.UP
            adm.ec.utils.ServerUtils.serverTicks = 100L
            tt.handleChatForTest("[BOSS] The Watcher: Oh... hello?")
            assertEquals("0.0", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 350L
            assertEquals("12.5", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 1200L
            assertEquals("55.0", tt.combinedTextForTest()?.first)
            adm.ec.utils.ServerUtils.serverTicks = 1220L
            tt.handleChatForTest(com.engineerclient.dungeon.F7Boss.MAXOR_START)
            assertEquals(null, tt.clearTextForTest())
            assertEquals("0.00", tt.combinedTextForTest()?.first)
        } finally {
            adm.ec.utils.ServerUtils.reset()
            com.engineerclient.dungeon.F7Boss.resetForTest()
            tt.resetForTest()
            combineSetting.value = prevCombine
            clearOnSetting.value = prevClearOn
            clearCountSetting.value = prevClearCount
            tt.setEnabled(prevEnabled)
        }
    }

    @Test
    fun betterPartyFinderKickFromListingParsesNoteTimeAndFloor() {
        val bpf = adm.ec.features.dungeon.BetterPartyFinder
        val floorSetting = bpf.settings.first { it.name == "Floor" } as adm.ec.settings.impl.StringSelectorSetting
        val mmSetting = bpf.settings.first { it.name == "Master Mode" } as adm.ec.settings.impl.BooleanSetting
        val minPbSetting = bpf.settings.first { it.name == "Minimum PB" } as adm.ec.settings.impl.StringSetting
        val kickFromListingSetting = bpf.settings.first { it.name == "Kick From Listing" } as adm.ec.settings.impl.BooleanSetting

        val prevFloor = floorSetting.value
        val prevMm = mmSetting.value
        val prevMinPb = minPbSetting.value
        val prevKickFromListing = kickFromListingSetting.value
        try {
            assertTrue(kickFromListingSetting.default)

            assertEquals(300, bpf.parseNoteTimeSeconds("sub 5"))
            assertEquals(300, bpf.parseNoteTimeSeconds("sub5"))
            assertEquals(330, bpf.parseNoteTimeSeconds("Current Note: S+ sub 5:30 no dupe"))
            assertEquals(285, bpf.parseNoteTimeSeconds("sub 4.45"))
            assertEquals(375, bpf.parseNoteTimeSeconds("pb 06:15"))
            assertEquals(null, bpf.parseNoteTimeSeconds("S+ no dupe cata 40"))
            assertEquals(null, bpf.parseNoteTimeSeconds("sub 0"))
            assertEquals(null, bpf.parseNoteTimeSeconds("sub 20"))

            assertTrue(bpf.applyGroupBuilderListing("Master Mode The Catacombs", "Floor VII", "Current Note: S+ sub 5:30", notify = false))
            assertEquals("F7", floorSetting.value)
            assertTrue(mmSetting.value)
            assertEquals("05:30", minPbSetting.value)

            assertTrue(bpf.applyGroupBuilderListing("The Catacombs", "Floor V", "Current Note: 4:45 pb", notify = false))
            assertEquals("F5", floorSetting.value)
            assertFalse(mmSetting.value)
            assertEquals("04:45", minPbSetting.value)

            assertTrue(bpf.applyGroupBuilderListing("The Catacombs", "Entrance", "Current Note: chill run", notify = false))
            assertEquals("E", floorSetting.value)
            assertFalse(mmSetting.value)
            assertEquals("04:45", minPbSetting.value)
        } finally {
            floorSetting.value = prevFloor
            mmSetting.value = prevMm
            minPbSetting.value = prevMinPb
            kickFromListingSetting.value = prevKickFromListing
        }
    }

    @Test
    fun lavaFogUsesAtmosphericAndPuzzleFailDoesNotSelfLoop() {
        val vis = com.engineerclient.render.Visibility
        val noLavaFog = vis.settings.first { it.name == "No Lava Fog" } as adm.ec.settings.impl.BooleanSetting
        val lavaAsWater = vis.settings.first { it.name == "Lava As Water" } as adm.ec.settings.impl.BooleanSetting
        val prevEnabled = vis.enabled
        val prevNoLavaFog = noLavaFog.value
        val prevLavaAsWater = lavaAsWater.value
        try {
            vis.setEnabled(true)
            noLavaFog.value = true
            lavaAsWater.value = false
            adm.ec.events.core.SubscribeWhile.changed()
            val resolvedNoLava = com.engineerclient.render.Visibility.resolveLavaFogType(net.minecraft.world.level.material.FogType.LAVA)
            assertEquals(net.minecraft.world.level.material.FogType.ATMOSPHERIC, resolvedNoLava)
            assertFalse(resolvedNoLava == net.minecraft.world.level.material.FogType.NONE)

            lavaAsWater.value = true
            adm.ec.events.core.SubscribeWhile.changed()
            assertEquals(
                net.minecraft.world.level.material.FogType.WATER,
                com.engineerclient.render.Visibility.resolveLavaFogType(net.minecraft.world.level.material.FogType.LAVA),
            )

            noLavaFog.value = false
            lavaAsWater.value = false
            adm.ec.events.core.SubscribeWhile.changed()
            assertEquals(
                net.minecraft.world.level.material.FogType.LAVA,
                com.engineerclient.render.Visibility.resolveLavaFogType(net.minecraft.world.level.material.FogType.LAVA),
            )
            assertEquals(
                net.minecraft.world.level.material.FogType.WATER,
                com.engineerclient.render.Visibility.resolveLavaFogType(net.minecraft.world.level.material.FogType.WATER),
            )
            assertEquals(
                net.minecraft.world.level.material.FogType.ATMOSPHERIC,
                com.engineerclient.render.Visibility.resolveLavaFogType(net.minecraft.world.level.material.FogType.ATMOSPHERIC),
            )
        } finally {
            noLavaFog.value = prevNoLavaFog
            lavaAsWater.value = prevLavaAsWater
            vis.setEnabled(prevEnabled)
            adm.ec.events.core.SubscribeWhile.changed()
        }

        // Puzzle fail filter must match Hypixel's line and never match EC's own reminder.
        val ps = adm.ec.features.puzzles.PuzzleSolvers
        assertTrue(ps.isHypixelPuzzleFailLine("PUZZLE FAIL! Steve killed the wrong blaze!"))
        assertFalse(ps.isHypixelPuzzleFailLine("[EC] Puzzle failed (Higher Blaze) — use Architect's First Draft!"))
        assertFalse(ps.isHypixelPuzzleFailLine("Puzzle failed (Higher Blaze) — use Architect's First Draft!"))

        // Local system message flag toggles cleanly on entry/exit.
        assertFalse(adm.ec.events.EventDispatcher.isPostingLocalSystemMessage())
        adm.ec.events.EventDispatcher.withLocalSystemMessage {
            assertTrue(adm.ec.events.EventDispatcher.isPostingLocalSystemMessage())
        }
        assertFalse(adm.ec.events.EventDispatcher.isPostingLocalSystemMessage())
    }

    @Test
    fun auditFixesFormatCacheItemTweaksSplitsLividAndSlotBinds() {
        // FormatCache uses exact bit caching (capacity), never coarse integer quantization.
        val pctCache = adm.ec.utils.FormatCache(1) { String.format(java.util.Locale.ROOT, "%.1f%%", it * 100.0) }
        assertEquals("47.0%", pctCache(0.47))
        assertEquals("48.5%", pctCache(0.485))
        assertEquals("100.0%", pctCache(1.0))

        // ItemTweaks detects Hypixel's real Duplex NBT key ("ultimate_reiterate").
        val dup = com.engineerclient.skyblock.ItemTweaks.terminatorUltimateFromMeta(
            itemId = "TERMINATOR",
            displayName = "Hasty Terminator",
            enchantLevels = mapOf("ultimate_reiterate" to 5),
            loreLines = emptyList(),
            isVanillaBow = true,
        )
        assertEquals("§c§l[Duplex V]" to "§cDP", dup)

        // Splits shadow defaults to true and reached mode immediately shows Blood Open on Mort.
        assertTrue(adm.features.splits.Splits.shadow.default)
        val prevShow = adm.features.splits.Splits.show.value
        try {
            adm.features.splits.Splits.show.value = "reached"
            val v = adm.features.splits.Splits.View("F7", listOf(adm.line.Moment(10, 500L, "open")), 10, 500L, 0L)
            val table = adm.features.splits.Splits.build(v, preview = false)
            assertTrue(table.rows.any { row -> row.firstOrNull()?.any { it.text.contains("Blood Open") } == true })
        } finally {
            adm.features.splits.Splits.show.value = prevShow
        }

        // Livid ceiling wool coordinate is (5, 108, 43).
        assertEquals(net.minecraft.core.BlockPos(5, 108, 43), adm.ec.features.boss.LividSolver.WOOL_POS)

        // SlotBinds allows thinner line widths down to 0.25 with default 0.75f.
        assertEquals(0.75f, adm.ec.features.player.SlotBinds.lineWidth)

        // PetDisplay countText safely accepts null vanilla countText without throwing NPE.
        assertEquals(null, adm.ec.features.player.PetDisplay.countText(net.minecraft.world.item.ItemStack.EMPTY, null))
    }

    @Test
    fun croesusAutoRecombPfJoinStatsLightningQuizAndMapClearedColor() {
        // 1. Croesus / ItemWorth prices Auto Recombobulator from LBIN (case-insensitive) instead of 0 / 1k NPC.
        com.engineerclient.skyblock.ItemWorth.setTestPrices(
            lbinMap = mapOf("AUTO_RECOMBOBULATOR" to 10_200_000.0),
            bazaarMap = emptyMap(),
            itemsByName = mapOf("Auto Recombobulator" to "AUTO_RECOMBOBULATOR", "Auto Recombobulator 3000" to "AUTO_RECOMBOBULATOR"),
        )
        try {
            val (price, blacklisted) = adm.ec.features.dungeon.Croesus.priceContentLine("Auto Recombobulator")
            assertFalse(blacklisted)
            assertEquals(10_200_000.0, price, 0.01)
            assertEquals(10_200_000.0, com.engineerclient.skyblock.ItemWorth.price("auto_recombobulator") ?: 0.0, 0.01)
        } finally {
            com.engineerclient.skyblock.ItemWorth.clearTestPrices()
        }

        // 2. BetterPartyFinder join stats message formats Cata, Secrets, MP, and floor PBs.
        val joinLine = adm.ec.features.dungeon.BetterPartyFinder.formatJoinStatsLine(
            playerName = "Beany_",
            joinClass = "Mage",
            joinClassLvl = 42,
            stats = adm.ec.features.dungeon.BetterPartyFinder.PlayerStats(
                cataLevel = 47.6,
                secrets = 54320,
                magicalPower = 1480,
                pbSeconds = 308,
                pbByFloor = mapOf("M7" to 308, "F7" to 275),
            ),
            activeFloor = "M7",
        )
        assertTrue(joinLine.contains("Beany_"))
        assertTrue(joinLine.contains("Mage 42"))
        assertTrue(joinLine.contains("Cata 47.6"))
        assertTrue(joinLine.contains("54.3k Secrets"))
        assertTrue(joinLine.contains("1480 MP"))
        assertTrue(joinLine.contains("M7"))
        assertTrue(joinLine.contains("5:08"))

        // 3. Storm Giga Lightning re-arms on subsequent lightning lines and parses decorated countdown titles.
        val tt = com.engineerclient.dungeon.TickTimers
        adm.ec.utils.ServerUtils.reset()
        com.engineerclient.dungeon.F7Boss.resetForTest()
        tt.resetForTest()
        adm.ec.utils.ServerUtils.serverTicks = 100L
        tt.handleChatForTest(com.engineerclient.dungeon.F7Boss.STORM_START)
        tt.handleChatForTest("[BOSS] Storm: ENERGY HEED MY CALL!")
        assertEquals(145, tt.gigaTicksLeftForTest())
        adm.ec.utils.ServerUtils.serverTicks = 260L
        assertEquals(null, tt.gigaTicksLeftForTest())
        // Second lightning in same phase must also start a fresh countdown.
        tt.handleChatForTest("[BOSS] Storm: THUNDER, LET ME BE YOUR CATALYST!")
        assertEquals(145, tt.gigaTicksLeftForTest())
        tt.handleGigaTitleForTest("§c⚡ 3 ⚡")
        assertEquals(70, tt.gigaTicksLeftForTest())

        // 4. Quiz answer slots match real Hypixel room pedestals (A=20,69,6; B=15,69,9; C=10,69,6).
        val slots = adm.ec.features.puzzles.QuizPuzzle.ANSWER_SLOTS
        assertEquals(adm.ec.features.puzzles.GridPoint(20, 69, 6), slots[0])
        assertEquals(adm.ec.features.puzzles.GridPoint(15, 69, 9), slots[1])
        assertEquals(adm.ec.features.puzzles.GridPoint(10, 69, 6), slots[2])

        // 5. DungeonMap has distinct dark brown (uncleared) vs light brown (cleared) normal room colors.
        val darkNormal = adm.ec.features.map.DungeonMap.normalRoomColor.value.rgba
        val lightCleared = adm.ec.features.map.DungeonMap.clearedNormalRoomColor.value.rgba
        assertTrue(darkNormal != lightCleared)
        val darkLuma = ((darkNormal shr 16) and 0xFF) + ((darkNormal shr 8) and 0xFF) + (darkNormal and 0xFF)
        val lightLuma = ((lightCleared shr 16) and 0xFF) + ((lightCleared shr 8) and 0xFF) + (lightCleared and 0xFF)
        assertTrue(lightLuma > darkLuma + 100)
    }

    @Test
    fun batchFixesMapLoadoutPerfPetSplitsSlotBindsCursorAndRoomClearedHud() {
        // 1. DungeonMap has no option to reveal unopened rooms or enable prediction.
        val mapSettingNames = adm.ec.features.map.DungeonMap.settings.map { it.name.lowercase() }
        assertFalse(mapSettingNames.any { it.contains("legit map") })
        assertFalse(mapSettingNames.any { it.contains("prediction") })
        assertFalse(adm.features.map.DungeonMap.settings.containsKey("mapPrediction"))

        // DungeonMapItemTracker uses strict whitelists, rejects non-zero top-left, calibrates with centered Entrance door,
        // verifies blank door neighbors, and stops on boss map overwrite.
        val tracker = adm.ec.features.map.DungeonMapItemTracker
        try {
            tracker.reset()
            val nonBlank = ByteArray(128 * 128)
            nonBlank[0] = 30
            assertFalse(tracker.processPixels(nonBlank))

            val colors = ByteArray(128 * 128)
            fun fillRect(x0: Int, z0: Int, w: Int, h: Int, col: Byte) {
                for (z in z0 until z0 + h) for (x in x0 until x0 + w) colors[z * 128 + x] = col
            }
            // F0-F3 18x18 Entrance with centered south door (green 30) extending height > 20px at midX.
            fillRect(5, 5, 18, 18, 30)
            fillRect(12, 23, 4, 4, 30)
            // Explored brown room (63) east of Entrance with a valid thin door (blank ±4px sides).
            fillRect(27, 5, 18, 18, 63)
            fillRect(23, 12, 4, 4, 63)
            // Non-whitelisted bogus color (42) further east should be ignored.
            fillRect(49, 5, 18, 18, 42)
            // Joined 2x1 brown room gap below (solid across ±4px) should NOT count as a door.
            fillRect(27, 27, 18, 18, 63)
            fillRect(27, 23, 18, 4, 63)
            assertTrue(tracker.processPixels(colors))
            assertEquals(18, tracker.currentRoomSize)
            assertTrue(tracker.isCellExplored(0 * 6 + 0))
            assertTrue(tracker.isCellExplored(1 * 6 + 0))
            assertFalse(tracker.isCellOnMap(2 * 6 + 0))
            assertTrue(tracker.isDoorVisible((0 * 6 + 0) * 2 + 1))
            assertFalse(tracker.isDoorVisible((1 * 6 + 0) * 2))

            // Boss map overwriting entrance pixel stops further updates.
            colors[5 * 128 + 5] = 18
            assertFalse(tracker.processPixels(colors))
        } finally {
            tracker.reset()
        }

        // 2. MenuKeybinds uses the real Hypixel 3x4 Loadout slot grid.
        assertEquals(
            listOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43),
            adm.ec.features.player.MenuKeybinds.DEFAULT_LOADOUT_SLOTS,
        )
        assertEquals(
            listOf(14, 15, 16, 23, 24, 25, 32, 33, 34, 41, 42, 43),
            adm.ec.features.player.MenuKeybinds.resolveLoadoutSlots(),
        )

        // 3. EngineerHudCache.syncClock updates tickToken even outside computeFingerprint.
        val prevTick = com.engineerclient.hud.EngineerHudCache.tickToken()
        com.engineerclient.hud.EngineerHudCache.syncClock((prevTick + 42L).toInt(), System.nanoTime())
        assertEquals(prevTick + 42L, com.engineerclient.hud.EngineerHudCache.tickToken())

        // 4. PetDisplay HUDs default enabled and AUTOPET_RE matches messages with prefixes/suffixes.
        assertTrue(adm.ec.features.player.PetDisplay.currentPetHud.enabled)
        assertTrue(adm.ec.features.player.PetDisplay.autopetHud.enabled)
        assertNotNull(adm.ec.features.player.PetDisplay.AUTOPET_RE.find("§e[Rule] Autopet equipped your [Lvl 200] Golden Dragon! VIEW RULE"))

        // 5. Splits shadow is visible and enabled across presets.
        assertTrue(adm.features.splits.Splits.shadow.visible)
        assertTrue(adm.features.splits.Splits.shadow.value)

        // 6. SlotBinds lineWidth default is 0.75f with 0.25 min.
        assertEquals(0.75f, adm.ec.features.player.SlotBinds.lineWidth)
        val lwSetting = adm.ec.features.player.SlotBinds.settings.first { it.name == "Line Width" } as adm.ec.settings.impl.NumberSetting<*>
        assertEquals(0.25, lwSetting.min, 1e-6)

        // 7. RandomStuff unhookTimeout defaults to 400ms.
        val unhookSetting = com.engineerclient.misc.RandomStuff.settings.first { it.name == "Unhook Timeout" } as adm.ec.settings.impl.NumberSetting<*>
        assertEquals(400.0, (unhookSetting.value as Number).toDouble(), 1e-6)

        // 8. ClearInfo registers "Room Cleared" in HudEngine and RoomAlerts.hudHash activates/expires cleanly.
        assertNotNull(com.engineerclient.dungeon.ClearInfo.roomClearedHud)
        val roomClearedEntry = adm.kit.HudEngine.all.firstOrNull { it.label.contains("Room Cleared", ignoreCase = true) }
        assertNotNull(roomClearedEntry)
        val roomAlertsSetting = com.engineerclient.dungeon.ClearInfo.settings.first { it.name == "Enable Room Alerts" } as adm.ec.settings.impl.BooleanSetting
        val alertStyleSetting = com.engineerclient.dungeon.ClearInfo.settings.first { it.name == "Alert Style" } as adm.ec.settings.impl.SelectorSetting<com.engineerclient.dungeon.RoomAlerts.Style>
        val prevRoomAlerts = roomAlertsSetting.value
        val prevStyle = alertStyleSetting.value
        val prevEnabled = com.engineerclient.dungeon.ClearInfo.enabled
        try {
            if (!com.engineerclient.dungeon.ClearInfo.enabled) com.engineerclient.dungeon.ClearInfo.toggle()
            roomAlertsSetting.value = true
            alertStyleSetting.value = com.engineerclient.dungeon.RoomAlerts.Style.TITLE
            com.engineerclient.dungeon.RoomAlerts.clearAlertForTest()
            assertEquals(0L, com.engineerclient.dungeon.RoomAlerts.hudHash())
            com.engineerclient.dungeon.RoomAlerts.triggerAlertForTest("Room Cleared!", 0x55FF55, 5000L)
            assertTrue(com.engineerclient.dungeon.RoomAlerts.hudHash() != 0L)
            com.engineerclient.dungeon.RoomAlerts.triggerAlertForTest("Room Cleared!", 0x55FF55, -1L)
            assertEquals(0L, com.engineerclient.dungeon.RoomAlerts.hudHash())
        } finally {
            com.engineerclient.dungeon.RoomAlerts.clearAlertForTest()
            roomAlertsSetting.value = prevRoomAlerts
            alertStyleSetting.value = prevStyle
            if (com.engineerclient.dungeon.ClearInfo.enabled != prevEnabled) com.engineerclient.dungeon.ClearInfo.toggle()
        }
    }

    @Test
    fun userBatchGyroEtherSoundChimeMapMasksPrinceHighlightAndFairyDoor() {
        // 1. GyroWand tracks Gravity Storm (30s left-click) and ignores Cells Alignment (10s right-click).
        val gyro = adm.ec.features.player.GyroWand
        val iac = adm.ec.features.player.ItemAbilityCooldown
        try {
            gyro.resetForTest()
            iac.clearAllForTest()
            val gyroSpec = iac.KNOWN_ABILITIES.getValue("GYROKINETIC_WAND")
            assertEquals(30.0, gyroSpec.baseSeconds, 1e-6)
            assertTrue(gyroSpec.triggerOnLeftClick)
            val lore = listOf(
                "§6Ability: Gravity Storm §e§lLEFT CLICK",
                "§8Cooldown: §a30s",
                "§6Ability: Cells Alignment §e§lRIGHT CLICK",
                "§8Cooldown: §a10s",
            )
            assertEquals(30.0, iac.parseLoreCooldownSeconds(lore, "Gravity Storm"))
            assertFalse(gyro.handleChatLine("You aligned 3 nearby players!", holdingGyro = true, nowMs = 1_000L))
            assertEquals(0L, gyro.remainingCooldownMs(1_000L))
            assertFalse(gyro.handleChatLine("This ability is on cooldown for 8.5s.", holdingGyro = true, nowMs = 1_000L))
            assertEquals(0L, gyro.remainingCooldownMs(1_000L))
            assertTrue(gyro.handleChatLine("Used Gravity Storm!", holdingGyro = true, nowMs = 1_000L))
            assertTrue(gyro.remainingCooldownMs(1_000L) >= 14_000L)
            assertFalse(iac.handleChatLine("You aligned 2 nearby players!", heldItemId = "GYROKINETIC_WAND", nowMs = 2_000L))
        } finally {
            gyro.resetForTest()
            iac.clearAllForTest()
        }

        // 2. LoudSound uses MASTER source (not UI) and Etherwarp volume slider goes up to 4.0.
        assertTrue(com.engineerclient.misc.LoudSound.isLoud(2.5f))
        val testEvent = net.minecraft.sounds.SoundEvent.createVariableRangeEvent(net.minecraft.resources.Identifier.parse("minecraft:entity.experience_orb.pickup"))
        val loud = com.engineerclient.misc.LoudSound(testEvent, 1.0f, 2.5f)
        assertEquals(net.minecraft.sounds.SoundSource.MASTER, loud.source)
        val ewVol = adm.ec.features.player.Etherwarp.settings.first { it.name == "Etherwarp Sound Volume" } as adm.ec.settings.impl.NumberSetting<*>
        assertEquals(4.0, ewVol.max, 1e-6)

        // 3. SecretClicked exposes customizable chime & locked chest sound settings.
        val sc = adm.ec.features.dungeon.SecretClicked
        val scNames = sc.settings.map { it.name }
        for (req in listOf("Chime Sound", "Chime Volume", "Chime Pitch", "Play Chime Sound", "Locked Chest Sound", "Locked Chest Volume", "Locked Chest Pitch")) {
            assertTrue(req in scNames, "Missing SecretClicked setting: $req")
        }
        val cs = sc.chimeSoundSettings()
        assertEquals("entity.experience_orb.pickup", cs.first)
        assertTrue(cs.second > 0f)

        // 4. DungeonMap restores classic customizations while keeping no unopened-room reveal option + instant walked-into cell.
        val dm = adm.ec.features.map.DungeonMap
        val dmNames = dm.settings.map { it.name }
        for (req in listOf("LCM Style", "Room Size", "Door Width", "Checkmark Scale", "Checkmark Style", "Show Question Marks", "Outline Width", "Custom Map Padding", "Map Padding", "Prince Crowns", "Own Marker Color", "Player Names")) {
            assertTrue(req in dmNames, "Missing DungeonMap setting: $req")
        }
        assertFalse(dmNames.any { it.equals("Legit Map", true) || it.equals("Disable Prediction", true) })
        try {
            dm.reset()
            assertTrue(dm.updatePlayerCell(-185.0, -185.0))
            assertTrue(dm.isCellWalkedInto(0))
            assertFalse(dm.updatePlayerCell(-185.0, -185.0))
        } finally {
            dm.reset()
        }

        // 5. MaskWarning settings are consolidated inside Invincibility Timer under "DPS Mask Warning".
        com.engineerclient.dungeon.MaskWarning.install()
        assertTrue(adm.ec.features.dungeon.InvincibilityTimer.settings.any { it.name == "DPS Mask Warning" })
        assertTrue(adm.ec.features.dungeon.InvincibilityTimer.settings.any { it.name == "Warn On Wither DPS" })
        assertEquals(null, adm.ec.features.ModuleManager.getModuleByName("Mask Warning"))

        // 6. SecretWaypoints exposes Prince crypt color settings and identifies Prince crypt blocks.
        com.engineerclient.dungeon.SecretWaypoints.install()
        val swNames = adm.ec.features.dungeon.SecretClicked.settings.map { it.name }
        assertTrue("Prince Crypt Color" in swNames)
        assertTrue("Prince Color" in swNames)
        assertTrue(com.engineerclient.dungeon.SecretWaypoints.isPrinceCryptBlock("minecraft:gold_block"))
        assertTrue(com.engineerclient.dungeon.SecretWaypoints.isPrinceCryptBlock("minecraft:obsidian"))
        assertTrue(com.engineerclient.dungeon.SecretWaypoints.isPrinceCryptBlock("minecraft:polished_andesite"))
        assertTrue(com.engineerclient.dungeon.SecretWaypoints.isPrinceCryptBlock("minecraft:sea_lantern"))
        assertFalse(com.engineerclient.dungeon.SecretWaypoints.isPrinceCryptBlock("minecraft:stone_bricks"))

        // 7. HighlightLook rejects dead/dying tags (0 HP) so they never linger and box nearby non-starred mobs.
        val hl = com.engineerclient.misc.HighlightLook
        assertTrue(hl.isDeadTagName("§6✯ §cZombie Soldier §e0§c❤"))
        assertTrue(hl.isDeadTagName("§6✯ Skeleton §e0/500k\uE010"))
        assertFalse(hl.isDeadTagName("§6✯ Zombie Soldier §a500k§c❤"))

        // 8. DoorHighlight hides Fairy's exit door while outside Fairy and highlights entry path into Fairy.
        val dh = adm.ec.features.dungeon.DoorHighlight
        val beforeFairy = adm.ec.skyblock.DungeonRoom("Before", adm.ec.skyblock.RoomData("Before", adm.ec.skyblock.RoomType.NORMAL))
        val fairy = adm.ec.skyblock.DungeonRoom("Fairy", adm.ec.skyblock.RoomData("Fairy", adm.ec.skyblock.RoomType.FAIRY))
        val blood = adm.ec.skyblock.DungeonRoom("Blood", adm.ec.skyblock.RoomData("Blood", adm.ec.skyblock.RoomType.BLOOD))
        assertTrue(dh.isFairyEntryFromCurrent(beforeFairy, fairy, beforeFairy))
        assertFalse(dh.isFairyExitWhileOutsideFairy(beforeFairy, fairy, beforeFairy))
        assertTrue(dh.isFairyExitWhileOutsideFairy(fairy, blood, beforeFairy))
        assertFalse(dh.isFairyExitWhileOutsideFairy(fairy, blood, fairy))
    }

    @Test
    fun etherwarpNoDoubleDingAndM7WitherDragons() {
        net.minecraft.SharedConstants.tryDetectVersion()
        net.minecraft.server.Bootstrap.bootStrap()

        // 1. Etherwarp double-ding fix: when EtherSound owes a 0-ping DRAGON sound, Etherwarp cancels without replaying.
        com.engineerclient.misc.EtherSound.clear()
        val ew = adm.ec.features.player.Etherwarp
        val dragonHolder = net.minecraft.core.Holder.direct(net.minecraft.sounds.SoundEvents.ENDER_DRAGON_HURT)
        val exactPkt = net.minecraft.network.protocol.game.ClientboundSoundPacket(
            dragonHolder, net.minecraft.sounds.SoundSource.HOSTILE, 0.0, 0.0, 0.0, 1f, 34f / 63f, 0L,
        )
        val approxPkt = net.minecraft.network.protocol.game.ClientboundSoundPacket(
            dragonHolder, net.minecraft.sounds.SoundSource.HOSTILE, 0.0, 0.0, 0.0, 1f, 0.54f, 0L,
        )

        com.engineerclient.misc.EtherSound.played(com.engineerclient.misc.EtherSound.Kind.ETHER)
        assertEquals(true to false, ew.handleSoundPacket(exactPkt), "0-ping sound already played -> must cancel without playing custom sound twice")
        assertEquals(true to true, ew.handleSoundPacket(exactPkt), "No owed sound -> must cancel and play custom sound once")

        com.engineerclient.misc.EtherSound.played(com.engineerclient.misc.EtherSound.Kind.ETHER)
        assertTrue(com.engineerclient.misc.EtherSound.swallow(approxPkt), "Pitch 0.54f within 0.05 tolerance must be swallowed")
        com.engineerclient.misc.EtherSound.clear()

        // 2. WitherDragons enabled by default with all 4 HUDs enabled and visible in HudEngine.
        val wd = adm.ec.features.boss.WitherDragons
        assertTrue(wd.enabled, "WitherDragons should be enabled by default")
        val requiredHuds = listOf("Dragon Timer HUD", "Arrow Stack Countdown", "Last Breath Status", "Last Breath Countdown")
        for (hudName in requiredHuds) {
            val s = wd.settings.firstOrNull { it.name == hudName } as? adm.ec.settings.impl.HUDSetting
            assertNotNull(s, "Missing WitherDragons HUD setting: $hudName")
            assertTrue(s.hud.enabled, "WitherDragons HUD '$hudName' should be enabled by default")
            val kitHud = adm.kit.HudEngine.all.firstOrNull { it.label == "Wither Dragons: $hudName" }
            assertNotNull(kitHud, "HUD '$hudName' missing from HudEngine.all")
            assertTrue(kitHud.activeInGame(), "HUD '$hudName' should be active in HUD Editor")
        }

        // 3. Flame spawn detection (normal y=19 & HIGH y=27), respawn after death, and strict rejection of bad packets.
        try {
            wd.resetState()
            fun flame(x: Double, y: Double, z: Double, count: Int = 20, speed: Float = 0f, dx: Float = 2f, dy: Float = 3f, dz: Float = 2f) =
                net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket(
                    net.minecraft.core.particles.ParticleTypes.FLAME, false, false, x, y, z, dx, dy, dz, speed, count,
                )

            // Reject invalid count / speed / y
            assertEquals(null, wd.handleSpawnParticle(flame(56.0, 19.0, 125.0, count = 19), p5Override = true))
            assertEquals(null, wd.handleSpawnParticle(flame(56.0, 19.0, 125.0, speed = 0.1f), p5Override = true))
            assertEquals(null, wd.handleSpawnParticle(flame(56.0, 22.0, 125.0), p5Override = true))

            // Accept all 5 dragons (including HIGH y=27.0)
            assertEquals(adm.ec.features.boss.WitherDragons.Dragon.PURPLE, wd.handleSpawnParticle(flame(56.0, 19.0, 125.0), p5Override = true))
            assertEquals(adm.ec.features.boss.WitherDragons.Dragon.BLUE, wd.handleSpawnParticle(flame(84.0, 27.0, 94.0), p5Override = true))
            assertEquals(adm.ec.features.boss.WitherDragons.Dragon.RED, wd.handleSpawnParticle(flame(27.0, 19.0, 59.0), p5Override = true))
            assertEquals(adm.ec.features.boss.WitherDragons.Dragon.GREEN, wd.handleSpawnParticle(flame(27.0, 27.0, 94.0), p5Override = true))
            assertEquals(adm.ec.features.boss.WitherDragons.Dragon.ORANGE, wd.handleSpawnParticle(flame(85.0, 19.0, 56.0), p5Override = true))

            // Respawn after death
            wd.markDeadForTest(adm.ec.features.boss.WitherDragons.Dragon.RED)
            assertEquals(adm.ec.features.boss.WitherDragons.DragonState.DEAD, wd.stateOfForTest(adm.ec.features.boss.WitherDragons.Dragon.RED))
            assertEquals(adm.ec.features.boss.WitherDragons.Dragon.RED, wd.handleSpawnParticle(flame(27.0, 19.0, 59.0), p5Override = true))

            // 4. Split targeting gives distinct dragons for early vs later classes across dual-spawn pairs.
            val prevSplit = wd.split
            val prevLater = wd.laterDragonClasses
            try {
                wd.settings.first { it.name == "Split" }.let { (it as adm.ec.settings.impl.BooleanSetting).value = true }
                wd.settings.first { it.name == "Later Dragon Classes" }.let { (it as adm.ec.settings.impl.StringSelectorSetting).value = "Healer & Tank" }

                val pairs = listOf(
                    Triple(adm.ec.features.boss.WitherDragons.Dragon.RED, adm.ec.features.boss.WitherDragons.Dragon.ORANGE, flame(27.0, 19.0, 59.0) to flame(85.0, 19.0, 56.0)),
                    Triple(adm.ec.features.boss.WitherDragons.Dragon.PURPLE, adm.ec.features.boss.WitherDragons.Dragon.GREEN, flame(56.0, 19.0, 125.0) to flame(27.0, 19.0, 94.0)),
                    Triple(adm.ec.features.boss.WitherDragons.Dragon.PURPLE, adm.ec.features.boss.WitherDragons.Dragon.RED, flame(56.0, 19.0, 125.0) to flame(27.0, 19.0, 59.0)),
                )
                for ((d1, d2, pkts) in pairs) {
                    wd.resetState()
                    wd.handleSpawnParticle(pkts.first, p5Override = true)
                    wd.handleSpawnParticle(pkts.second, p5Override = true)
                    val arch = wd.computeTargetDragon(adm.ec.skyblock.DungeonClass.ARCHER)
                    val heal = wd.computeTargetDragon(adm.ec.skyblock.DungeonClass.HEALER)
                    assertNotNull(arch)
                    assertNotNull(heal)
                    assertTrue(arch != heal, "Split failed for $d1+$d2: archer=$arch healer=$heal")
                }
            } finally {
                wd.settings.first { it.name == "Split" }.let { (it as adm.ec.settings.impl.BooleanSetting).value = prevSplit }
                wd.settings.first { it.name == "Later Dragon Classes" }.let { (it as adm.ec.settings.impl.StringSelectorSetting).value = prevLater }
            }
        } finally {
            wd.resetState()
        }

        // 5. StackPlan & ArrowFlight ballistics produce valid run timing and pitch for M7 approach distances.
        val pitch = adm.ec.features.boss.ArrowFlight.boxPitch(h = 24.0, dy = 9.0)
        assertNotNull(pitch, "ArrowFlight.boxPitch should return valid pitch for M7 range")
        val sp = adm.ec.features.boss.StackPlan()
        sp.build(dy = 9.0, half = 8.0, attr = 0.45)
        val runAt = sp.plan(ticks = 60, d0 = 24.0, earliest = 0, standShots = true)
        assertTrue(runAt >= 0, "Expected valid run-start tick >= 0, got $runAt")
        assertTrue(sp.stacked > 0, "Expected stacked shots > 0, got ${sp.stacked}")
    }
}
