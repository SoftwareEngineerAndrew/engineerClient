package com.engineerclient

import com.google.gson.JsonParser
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConfigMigrationTest {
    private fun migrate(brSettings: String): com.google.gson.JsonObject {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"BR Roles","enabled":true,"settings":$brSettings}]""")
        ConfigMigration.run(core)
        val modules = JsonParser.parseString(Files.readString(file)).asJsonArray
        return modules.map { it.asJsonObject }.first { it["name"].asString == "BR Roles" }.getAsJsonObject("settings")
    }

    @Test fun doorerKillsOnIsAlways() {
        val s = migrate("""{"Doorer Kills":true}""")
        assertEquals("ALWAYS", s["Door Kills"].asString)
        assertFalse(s.has("Doorer Kills"))
    }

    @Test fun doorerKillsOffIsNever() {
        assertEquals("NEVER", migrate("""{"Doorer Kills":false}""")["Door Kills"].asString)
    }

    @Test fun doorKillsAlreadySetIsKept() {
        assertEquals("AFTER_FAIRY", migrate("""{"Doorer Kills":true,"Door Kills":"AFTER_FAIRY"}""")["Door Kills"].asString)
    }

    @Test fun necronDropHudIsNecronDps() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"Timers","enabled":true,"settings":{"Necron Drop":{"enabled":false,"x":12}}}]""")
        ConfigMigration.run(core)
        val t = JsonParser.parseString(Files.readString(file)).asJsonArray.first().asJsonObject.getAsJsonObject("settings")
        assertFalse(t.has("Necron Drop"))
        assertEquals(12, t.getAsJsonObject("Necron DPS")["x"].asInt)
    }

    @Test fun bossDeadKeepsItsTime() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"Boss Dead","enabled":true,"settings":{"Title Time":2.5}}]""")
        ConfigMigration.run(core)
        val t = JsonParser.parseString(Files.readString(file)).asJsonArray.first().asJsonObject.getAsJsonObject("settings")
        assertFalse(t.has("Title Time"))
        assertEquals(2.5, t["Alert Time"].asDouble)
    }

    @Test fun doneWarningHudHasItsOwnName() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"Terminals","enabled":true,"settings":{"Done Warning":{"enabled":false,"x":12}}}]""")
        ConfigMigration.run(core)
        val modules = JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }
        val t = modules.first { it["name"].asString == "Terminal Section" }.getAsJsonObject("settings")
        assertFalse(t.has("Done Warning"))
        assertEquals(12, t.getAsJsonObject("Done Warning HUD")["x"].asInt)
    }

    private fun migrateClassWarnings(modules: String): List<com.google.gson.JsonObject> {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, modules)
        ConfigMigration.run(core)
        val all = JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }
        assertFalse(all.any { it["name"].asString == "Dupe Class Warning" })
        return all.filter { it["name"].asString == "Class Warning" }
    }

    @Test fun dupeClassWarningIsClassWarnings() {
        val w = migrateClassWarnings("""[{"name":"Class Warning","enabled":false,"settings":{"Chat Line":false}},{"name":"Dupe Class Warning","enabled":true,"settings":{"Chat Line":true,"Tell Party":true}}]""").single()
        assertEquals(true, w["enabled"].asBoolean)
        val s = w.getAsJsonObject("settings")
        assertEquals(listOf(true, true, true, false, false), listOf("Chat Line", "Tell Party", "Duplicate Class", "Solo M7 Archer", "Solo F7 Mage").map { s[it].asBoolean })
    }

    @Test fun classWarningKeepsItsOwnLook() {
        val s = migrateClassWarnings("""[{"name":"Class Warning","enabled":true,"settings":{"Chat Line":false}},{"name":"Dupe Class Warning","enabled":false,"settings":{"Chat Line":true}}]""").single().getAsJsonObject("settings")
        assertEquals(listOf(false, false, true, true), listOf("Chat Line", "Duplicate Class", "Solo M7 Archer", "Solo F7 Mage").map { s[it].asBoolean })
    }

    @Test fun classWarningsThatWereOffStayDefault() {
        val w = migrateClassWarnings("""[{"name":"Class Warning","enabled":false,"settings":{}},{"name":"Dupe Class Warning","enabled":false,"settings":{}}]""").single()
        assertEquals(false, w["enabled"].asBoolean)
        assertFalse(w.getAsJsonObject("settings").has("Duplicate Class"))
    }

    private fun migrateAds(adsSettings: String): com.google.gson.JsonObject {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"ADS","enabled":true,"settings":$adsSettings}]""")
        ConfigMigration.run(core)
        return JsonParser.parseString(Files.readString(file)).asJsonArray.first().asJsonObject.getAsJsonObject("settings")
    }

    @Test fun shortbowCooldownOfTwoIsDropped() {
        val s = migrateAds("""{"Shortbow Cooldown":2.0}""")
        assertFalse(s.has("Shortbow Cooldown"))
        assertFalse(s.has("Shortbow Shot Cooldown"))
    }

    @Test fun shortbowCooldownSetByHandIsKept() {
        assertEquals(7, migrateAds("""{"Shortbow Cooldown":7.0}""")["Shortbow Shot Cooldown"].asInt)
    }

    private fun migrateAdr(adrSettings: String): com.google.gson.JsonObject {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"ADR","enabled":true,"settings":$adrSettings}]""")
        ConfigMigration.run(core)
        return JsonParser.parseString(Files.readString(file)).asJsonArray.first().asJsonObject.getAsJsonObject("settings")
    }

    @Test fun privateRunsOffIsUnlistedRunsOff() {
        val s = migrateAdr("""{"Private Runs":false}""")
        assertFalse(s["Unlisted Runs"].asBoolean)
        assertFalse(s.has("Private Runs"))
        assertEquals(true, s["Unlisted Runs Checked"].asBoolean)
    }

    @Test fun privateRunsOnIsUnlistedRunsOn() {
        assertEquals(true, migrateAdr("""{"Private Runs":true}""")["Unlisted Runs"].asBoolean)
    }

    @Test fun unlistedRunsAlreadySetIsKept() {
        val s = migrateAdr("""{"Private Runs":false,"Unlisted Runs":true}""")
        assertEquals(true, s["Unlisted Runs"].asBoolean)
        assertFalse(s.has("Unlisted Runs Checked"))
    }

    @Test fun zpewIsRenamedLegitZpewWithItsSettings() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"Zpew","enabled":true,"settings":{"Timeout":15}}]""")
        ConfigMigration.run(core)
        val m = JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }.first { it["name"].asString == "Legit Zpew" }
        assertEquals(true, m["enabled"].asBoolean)
        assertEquals(15, m.getAsJsonObject("settings")["Timeout"].asInt)
    }

    @Test fun zpewTeleportSplitsIntoAotvAndHyperion() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"Zpew","enabled":true,"settings":{"Teleport":false}}]""")
        ConfigMigration.run(core)
        val s = JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }.first { it["name"].asString == "Legit Zpew" }.getAsJsonObject("settings")
        assertEquals(false, s["AOTE / AOTV"].asBoolean)
        assertEquals(false, s["Hyperion"].asBoolean)
        assertFalse(s.has("Teleport"))
    }

    private fun zpewOutOfEtherwarp(etherwarpOn: Boolean): Pair<com.google.gson.JsonObject, com.google.gson.JsonObject> {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        val coreFile = core.resolve("adm-config.json")
        Files.writeString(file, "[]")
        Files.writeString(coreFile, """[{"name":"Etherwarp","enabled":$etherwarpOn,"settings":{"Show Guess":true,"Legit Zpew":true,"Etherwarp":false,"Hyperion":true,"In Ice Fill":true}}]""")
        ConfigMigration.run(core)
        ConfigMigration.run(core)
        fun read(f: java.nio.file.Path, name: String) = JsonParser.parseString(Files.readString(f)).asJsonArray.map { it.asJsonObject }.single { it["name"].asString == name }
        return read(file, "Legit Zpew") to read(coreFile, "Etherwarp")
    }

    @Test fun etherwarpsLegitZpewIsItsOwnModule() {
        val (zpew, etherwarp) = zpewOutOfEtherwarp(true)
        assertEquals(true, zpew["enabled"].asBoolean)
        val s = zpew.getAsJsonObject("settings")
        assertEquals(false, s["Etherwarp"].asBoolean)
        assertEquals(true, s["Hyperion"].asBoolean)
        assertEquals(true, s["In Puzzles"].asBoolean)
        assertEquals(setOf("Show Guess"), etherwarp.getAsJsonObject("settings").keySet())
    }

    @Test fun legitZpewStaysOffWhereEtherwarpWas() = assertEquals(false, zpewOutOfEtherwarp(false).first["enabled"].asBoolean)

    @Test fun terminalsSplitPreservesEverySettingAndIsIdempotent() {
        val core = Files.createTempDirectory("ec-terminals-split")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        val coreFile = core.resolve("adm-config.json")

        val preSplit = """
        [
          {
            "name": "Terminals",
            "enabled": false,
            "settings": {
              "Enable Solver": false,
              "Solver Style": "NOAMM",
              "Custom Size": 2.8,
              "Melody Size": 1.9,
              "Slot Gap": 4,
              "Roundness": 7.0,
              "Noamm Scale": 1.25,
              "Noamm Slot Gap": 2.5,
              "Noamm Padding": 5.0,
              "Noamm Slot Style": "BUTTON",
              "Noamm Border": "#112233FF",
              "Noamm Title": "#445566FF",
              "Soshimee Scale": 1.8,
              "Soshimee Title": false,
              "Vanilla Scale": 4,
              "Hide Items": false,
              "Rubix Mode": "LEAST_MOVEMENT",
              "Melody Solver": false,
              "Number Text": false,
              "Hide Numbers' Numbers": true,
              "Show Next Numbers": 3,
              "E as Right Click": true,
              "One Click Per Press": false,
              "Click Limit": false,
              "Open GUI Instantly": true,
              "Style": "MELODY",
              "Off in S1": "1,3",
              "Off in S2": "2",
              "Off in S3": "4",
              "Off in S4": "1",
              "Resync Timeout": 275,
              "Background": "#101010AA",
              "Panes": "#00FF00FF",
              "Select": "#11FF11FF",
              "Starts With": "#22FF22FF",
              "Rubix Text": "#FFFFFFFF",
              "Rubix 1": "#33FF33FF",
              "Rubix 2": "#44FF44FF",
              "Rubix -1": "#FF3333FF",
              "Rubix -2": "#FF4444FF",
              "Numbers Text": "#EEEEEEFF",
              "Numbers 1": "#55FF55FF",
              "Numbers 2": "#66FF66FF",
              "Numbers 3": "#77FF77FF",
              "Numbers 4": "#88FF88FF",
              "Melody Column": "#AA00AAFF",
              "Melody Pointer": "#00AA00FF",
              "Melody Background": "#222222FF",
              "Melody Wrong Button": "#AA0000FF",
              "Melody First Click Background": "#333333FF",
              "Next-Target Path Lines": true,
              "Highlight Next Target Only": true,
              "Hover Confirmation Outline": true,
              "Melody Countdown Metronome": true,
              "Melody Button Approach Bar": true,
              "High-Contrast Numbers Colors": true,
              "Rubix Direction Symbols (+/-)": true,
              "Rising Progress Click Pitch": true,
              "Dim Background Behind Terminal": true,
              "Click-Limit Budget Bar": true,
              "Enable Sounds": true,
              "Mute Click Sounds": true,
              "Click Sounds": false,
              "Click Sound": "block.amethyst_block.hit",
              "Click Sound Pitch": 1.35,
              "Click Sound Volume": 0.65,
              "Complete Sounds": true,
              "Completion Sound": "entity.player.levelup",
              "Completion Sound Pitch": 1.8,
              "Completion Sound Volume": 0.9,
              "Melody Click Alert": true,
              "Melody Alert Vignette": false,
              "Melody Vignette Color": "#00FF8888",
              "Melody Alert Repeat": 4,
              "Melody Alert Sound": "block.bell.use",
              "Melody Alert Sound Pitch": 1.2,
              "Melody Alert Sound Volume": 0.5,
              "Enable Terminal Open": false,
              "Custom Sound": true,
              "Terminal Open Sound": "block.anvil.land",
              "Terminal Open Sound Pitch": 0.75,
              "Terminal Open Sound Volume": 0.4,
              "Block Repeat Clicks": false,
              "Unlock Timeout": 2300,
              "Simulator Ping": 120,
              "Hover Terms": true,
              "Worst RNG": true,
              "Simulator Key": "key.keyboard.k",
              "TermsimPBs": {"PANES": 1.42},

              "Enable Times": false,
              "Chat Times": false,
              "Section Splits": false,
              "Real Time": false,
              "Two Decimals": true,
              "TerminalPBs": {"NUMBERS": 2.34},
              "Enable Progress": false,
              "Terminal Labels": false,
              "Label Size": 2.4,
              "Chat Melody": false,
              "Countdown": false,
              "Terminal Progress": {"enabled": false, "x": 111, "y": 222, "scale": 1.5},
              "Simon Says Progress": {"enabled": true, "x": 333, "y": 444, "scale": 1.2, "link": "Terminals/Terminal Progress"},
              "Enable Status": true,
              "Term Info": {"enabled": true, "x": 15, "y": 25, "scale": 1.1},
              "Current Section": {"enabled": false, "x": 800, "y": 500, "scale": 1.3},
              "Section Progress": {"enabled": true, "x": 410, "y": 190, "scale": 3.2},
              "Color Progress": false,
              "Waypoints": false,
              "Waypoints For": "Devices",
              "Waypoint Style": "Outline",
              "Waypoint Color": "#FFAA00FF",
              "Waypoints Through Walls": false,
              "Terminal Numbers": true,
              "Hide Default Names": false,
              "Enable Gate Warning": false,
              "Tasks Left": 3,
              "Warning Duration": 5.5,
              "Gate Warning HUD": {"enabled": true, "x": 390, "y": 140, "scale": 2.2},
              "Gate Warning Sound": false,
              "Gate Sound": "block.bell.resonate",
              "Gate Sound Pitch": 1.6,
              "Gate Sound Volume": 0.7,
              "Enable Done Warning": true,
              "Section 1": "T2",
              "Section 2": "T5",
              "Section 3": "Any",
              "Section 4": "T3",
              "Done Warning Duration": 4.0,
              "Done Warning HUD": {"enabled": false, "x": 405, "y": 175, "scale": 1.8},
              "Done Warning Sound": false,
              "Done Sound": "entity.arrow.hit_player",
              "Done Sound Pitch": 0.9,
              "Done Sound Volume": 0.55,
              "Enable Last Warning": true,
              "Last Warning Duration": 4.5,
              "Last Warning HUD": {"enabled": true, "x": 410, "y": 195, "scale": 2.1},
              "Last Warning Sound": false,
              "Last Sound": "block.note_block.bell",
              "Last Sound Pitch": 1.1,
              "Last Sound Volume": 0.8,
              "Enable Titles": true,
              "Self Only": true,
              "Hide Others": true,
              "Hide At Pre4": true,
              "Hide At SS": true,
              "Title Duration": 35,
              "Use Subtitle": false,
              "Replace Terminal": false,
              "Replace Lever": false,
              "Replace Device": false,
              "Replace Gate": true,
              "Phase Done": true,
              "Progress Color": true,
              "Custom Title": "&a{name} &7{current}/{total}",
              "Enable Hitboxes": false,
              "Section Aiming": "#010203FF",
              "Section In Range": "#040506FF",
              "Section Out Of Range": "#070809FF",
              "Other Section Aiming": "#0A0B0CFF",
              "Other Section In Range": "#0D0E0FFF",
              "Other Section Out Of Range": "#101112FF",
              "Terminal Fill": true,
              "Terminals Through Walls": false
            }
          },
          {
            "name": "Other Module",
            "enabled": true,
            "settings": {
              "Custom HUD": {"enabled": true, "x": 10, "y": 10, "scale": 1.0, "link": "Terminals/Term Info"}
            }
          }
        ]
        """.trimIndent()

        Files.writeString(file, preSplit)
        Files.writeString(coreFile, """[{"name":"CoreMod","enabled":true,"settings":{"CoreHud":{"enabled":true,"x":5,"y":5,"scale":1.0,"link":"Terminals/Gate Warning HUD"}}}]""")

        assertEquals(true, ConfigMigration.run(core))
        val afterFirst = Files.readString(file)
        val afterFirstCore = Files.readString(coreFile)
        // 2nd run must be no-op
        assertFalse(ConfigMigration.run(core))
        assertEquals(afterFirst, Files.readString(file))
        assertEquals(afterFirstCore, Files.readString(coreFile))

        val modules = JsonParser.parseString(afterFirst).asJsonArray.map { it.asJsonObject }
        assertFalse(modules.any { it["name"].asString == "Terminals" })

        val guisMod = modules.single { it["name"].asString == "Terminal GUIs" }
        val sectionMod = modules.single { it["name"].asString == "Terminal Section" }
        assertEquals(false, guisMod["enabled"].asBoolean)
        assertEquals(false, sectionMod["enabled"].asBoolean)

        val g = guisMod.getAsJsonObject("settings")
        val s = sectionMod.getAsJsonObject("settings")

        assertEquals(false, g["Enable Solver"].asBoolean)
        assertEquals("NOAMM", g["Solver Style"].asString)
        assertEquals(275, g["Resync Timeout"].asInt)
        assertEquals(2300, g["Unlock Timeout"].asInt)
        assertEquals(false, g["Enable Terminal Open"].asBoolean)
        assertEquals(false, g["Block Repeat Clicks"].asBoolean)
        assertEquals("block.anvil.land", g["Terminal Open Sound"].asString)
        assertEquals(0.75f, g["Terminal Open Sound Pitch"].asFloat)
        assertEquals(0.4f, g["Terminal Open Sound Volume"].asFloat)
        assertEquals("block.amethyst_block.hit", g["Click Sound"].asString)
        assertEquals("entity.player.levelup", g["Completion Sound"].asString)
        assertEquals("block.bell.use", g["Melody Alert Sound"].asString)
        assertEquals(true, g["Next-Target Path Lines"].asBoolean)
        assertEquals(true, g["Click-Limit Budget Bar"].asBoolean)
        assertEquals(120, g["Simulator Ping"].asInt)
        assertEquals(true, g["Worst RNG"].asBoolean)
        assertEquals(1.42f, g.getAsJsonObject("TermsimPBs")["PANES"].asFloat)

        assertEquals(false, s["Enable Times"].asBoolean)
        assertEquals(true, s["Two Decimals"].asBoolean)
        assertEquals(2.34f, s.getAsJsonObject("TerminalPBs")["NUMBERS"].asFloat)
        assertEquals(false, s["Enable Progress"].asBoolean)
        assertEquals(2.4f, s["Label Size"].asFloat)
        assertEquals(111, s.getAsJsonObject("Terminal Progress")["x"].asInt)
        assertEquals("Terminal Section/Terminal Progress", s.getAsJsonObject("Simon Says Progress")["link"].asString)
        assertEquals(true, s["Enable Status"].asBoolean)
        assertEquals("Devices", s["Waypoints For"].asString)
        assertEquals(false, s["Enable Gate Warning"].asBoolean)
        assertEquals(3, s["Tasks Left"].asInt)
        assertEquals(5.5f, s["Warning Duration"].asFloat)
        assertEquals("block.bell.resonate", s["Gate Sound"].asString)
        assertEquals(1.6f, s["Gate Sound Pitch"].asFloat)
        assertEquals(0.7f, s["Gate Sound Volume"].asFloat)
        assertEquals(true, s["Enable Done Warning"].asBoolean)
        assertEquals("T5", s["Section 2"].asString)
        assertEquals(4.0f, s["Done Warning Duration"].asFloat)
        assertEquals(405, s.getAsJsonObject("Done Warning HUD")["x"].asInt)
        assertEquals("entity.arrow.hit_player", s["Done Sound"].asString)
        assertEquals(0.9f, s["Done Sound Pitch"].asFloat)
        assertEquals(0.55f, s["Done Sound Volume"].asFloat)
        assertEquals(true, s["Terminal Numbers"].asBoolean)
        assertEquals(true, s["Enable Last Warning"].asBoolean)
        assertEquals(4.5f, s["Last Warning Duration"].asFloat)
        assertEquals(410, s.getAsJsonObject("Last Warning HUD")["x"].asInt)
        assertEquals("block.note_block.bell", s["Last Sound"].asString)
        assertEquals(true, s["Enable Titles"].asBoolean)
        assertEquals(35, s["Title Duration"].asInt)
        assertEquals("&a{name} &7{current}/{total}", s["Custom Title"].asString)
        assertEquals(false, s["Enable Hitboxes"].asBoolean)
        assertEquals("#010203FF", s["Section Aiming"].asString)
        assertEquals(true, s["Terminal Fill"].asBoolean)
        assertEquals(false, s["Terminals Through Walls"].asBoolean)

        val expectedSectionKeys = setOf(
            "Enable Times", "Chat Times", "Section Splits", "Real Time", "Two Decimals", "TerminalPBs",
            "Enable Progress", "Terminal Labels", "Label Size", "Chat Melody", "Countdown", "Terminal Progress", "Simon Says Progress",
            "Enable Status", "Term Info", "Current Section", "Section Progress", "Color Progress", "Waypoints", "Waypoints For",
            "Waypoint Style", "Waypoint Color", "Waypoints Through Walls", "Terminal Numbers", "Hide Default Names",
            "Enable Gate Warning", "Tasks Left", "Warning Duration", "Gate Warning HUD", "Gate Warning Sound",
            "Gate Sound", "Gate Sound Pitch", "Gate Sound Volume",
            "Enable Done Warning", "Section 1", "Section 2", "Section 3", "Section 4", "Done Warning Duration",
            "Done Warning HUD", "Done Warning Sound", "Done Sound", "Done Sound Pitch", "Done Sound Volume",
            "Enable Last Warning", "Last Warning Duration", "Last Warning HUD", "Last Warning Sound",
            "Last Sound", "Last Sound Pitch", "Last Sound Volume",
            "Enable Titles", "Self Only", "Hide Others", "Hide At Pre4", "Hide At SS", "Title Duration", "Use Subtitle",
            "Replace Terminal", "Replace Lever", "Replace Device", "Replace Gate", "Phase Done", "Progress Color", "Custom Title",
            "Enable Hitboxes", "Section Aiming", "Section In Range", "Section Out Of Range", "Other Section Aiming",
            "Other Section In Range", "Other Section Out Of Range", "Terminal Fill", "Terminals Through Walls",
        )
        assertEquals(expectedSectionKeys, s.keySet())
        assertEquals(89, g.size())
        assertFalse(g.keySet().any { it in expectedSectionKeys })

        val otherHud = modules.single { it["name"].asString == "Other Module" }.getAsJsonObject("settings").getAsJsonObject("Custom HUD")
        assertEquals("Terminal Section/Term Info", otherHud["link"].asString)
        val coreHud = JsonParser.parseString(afterFirstCore).asJsonArray.single().asJsonObject.getAsJsonObject("settings").getAsJsonObject("CoreHud")
        assertEquals("Terminal Section/Gate Warning HUD", coreHud["link"].asString)
    }

    @Test fun lastBreathSettingsKeepTheirValuesUnderNewNames() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        Files.writeString(core.resolve("addons").resolve("engineerclient.json"), "[]")
        val coreFile = core.resolve("adm-config.json")
        Files.writeString(coreFile, """[{"name":"Wither Dragons","enabled":true,"settings":{"Aim Target":false,"Release Ding":false,"Aim Marker":false}},
            {"name":"Storm Last Breath","enabled":true,"settings":{"Release Ding":false}}]""")
        ConfigMigration.run(core)
        val mods = JsonParser.parseString(Files.readString(coreFile)).asJsonArray.map { it.asJsonObject }
        val wd = mods.first { it["name"].asString == "Wither Dragons" }.getAsJsonObject("settings")
        assertFalse(wd["Terminator Aim Target"].asBoolean)
        assertFalse(wd["Last Breath Ding"].asBoolean)
        assertFalse(wd["Last Breath Aim Marker"].asBoolean)
        assertFalse(wd.has("Aim Target") || wd.has("Release Ding") || wd.has("Aim Marker"))
        assertFalse(mods.first { it["name"].asString == "Storm Last Breath" }.getAsJsonObject("settings")["Purple Release Ding"].asBoolean)
    }

    @Test fun partyArrowHitsIsDragonDamageLeaderboard() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        Files.writeString(core.resolve("addons").resolve("engineerclient.json"), "[]")
        val coreFile = core.resolve("adm-config.json")
        Files.writeString(coreFile, """[{"name":"Wither Dragons","enabled":true,"settings":{"Party Arrow Hits":true}}]""")
        ConfigMigration.run(core)
        val wd = JsonParser.parseString(Files.readString(coreFile)).asJsonArray.first().asJsonObject.getAsJsonObject("settings")
        assertEquals(true, wd["Dragon Damage Leaderboard"].asBoolean)
        assertFalse(wd.has("Party Arrow Hits"))
    }

    @Test fun spiritBearIsM4WithBearTimer() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        Files.writeString(core.resolve("addons").resolve("engineerclient.json"), "[]")
        val file = core.resolve("adm-config.json")
        Files.writeString(file, """[{"name":"Spirit Bear","enabled":true,"settings":{"Spirit Bear":{"enabled":true,"x":5},"Highlight Thorn":true,"Highlight Spirit Bow":true}}]""")
        ConfigMigration.run(core)
        val all = JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }
        fun m(name: String) = all.first { it["name"].asString == name }
        assertTrue(all.none { it["name"].asString == "M4" || it["name"].asString == "Spirit Bear" })
        assertEquals(5, m("Bear Timer").getAsJsonObject("settings").getAsJsonObject("Bear Timer")["x"].asInt)
        val h = m("M4 Highlight").getAsJsonObject("settings")
        assertEquals(true, h["Highlight Thorn"].asBoolean)
        assertFalse(h.has("Highlight Spirit Bow"))
    }

    @Test fun m4SplitsIntoFeatures() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        Files.writeString(core.resolve("addons").resolve("engineerclient.json"), "[]")
        val file = core.resolve("adm-config.json")
        Files.writeString(file, """[{"name":"M4","enabled":true,"settings":{"Mob Counter":{"x":3},"Overkill Counter":{"link":"M4/Mob Counter"},"Block Melee":false,"Hide Crowd":true,"Hide Animal Name Tags":false}},
            {"name":"Other","enabled":true,"settings":{"Hud":{"link":"M4/Stun Timer"}}}]""")
        ConfigMigration.run(core)
        val all = JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }
        fun m(name: String) = all.first { it["name"].asString == name }
        assertTrue(all.none { it["name"].asString == "M4" })
        val mobs = m("Mob Counter").getAsJsonObject("settings")
        assertEquals(3, mobs.getAsJsonObject("Mob Counter")["x"].asInt)
        assertEquals("Mob Counter/Mob Counter", mobs.getAsJsonObject("Overkill Counter")["link"].asString)
        assertEquals("Stun Timer/Stun Timer", m("Other").getAsJsonObject("settings").getAsJsonObject("Hud")["link"].asString)
        assertEquals(false, m("Block Overkill").getAsJsonObject("settings")["Block Melee"].asBoolean)
        assertTrue(m("Rabbits")["enabled"].asBoolean)
        assertTrue(m("Hide Crowd")["enabled"].asBoolean)
        assertFalse(m("Hide Spirit Tags")["enabled"].asBoolean)
    }

    private fun migrateRenderEngine(modules: String): com.google.gson.JsonObject {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, modules)
        ConfigMigration.run(core)
        return JsonParser.parseString(Files.readString(file)).asJsonArray.map { it.asJsonObject }.first { it["name"].asString == "Render Engine" }.getAsJsonObject("settings")
    }

    // entity audit: the deleted Monitor-Hz pacer setting is dropped, never renamed into an orphan "Monitor-Hz Mobs" key
    @Test fun monitorHzAnimationsIsDroppedNotRenamed() {
        val s = migrateRenderEngine("""[{"name":"Aeterna","enabled":true,"settings":{"Monitor-Hz Animations":true,"Mob Movement Delay":"VANILLA"}}]""")
        assertFalse(s.has("Monitor-Hz Animations"))
        assertFalse(s.has("Monitor-Hz Mobs"))
        assertEquals("VANILLA", s["Mob Smoothness"].asString)
    }

    @Test fun fasterMobSmoothnessModesBecomeServerRate() {
        for (old in listOf("BALANCED", "LOWEST", "Balanced", "Snappy")) {
            val s = migrateRenderEngine("""[{"name":"Render Engine","enabled":true,"settings":{"Mob Smoothness":"$old"}}]""")
            assertEquals("SERVER_RATE", s["Mob Smoothness"].asString, old)
        }
        val renamed = migrateRenderEngine("""[{"name":"Aeterna","enabled":true,"settings":{"Mob Movement Delay":"LOWEST"}}]""")
        assertEquals("SERVER_RATE", renamed["Mob Smoothness"].asString)
    }

    @Test fun smoothMobSmoothnessIsKept() {
        assertEquals("VANILLA", migrateRenderEngine("""[{"name":"Render Engine","enabled":true,"settings":{"Mob Smoothness":"VANILLA"}}]""")["Mob Smoothness"].asString)
    }

    @Test fun oldDirMovesWhenNewDirIsMissing() {
        val config = Files.createTempDirectory("config")
        val old = Files.createDirectories(config.resolve("engineerclient"))
        Files.writeString(old.resolve("chat-hider.json"), "{}")
        ConfigMigration.moveDir(old, config.resolve("adm"))
        assertFalse(Files.exists(old))
        assertEquals("{}", Files.readString(config.resolve("adm").resolve("chat-hider.json")))
    }

    @Test fun oldDirMergesIntoExistingNewDirWithoutOverwriting() {
        val config = Files.createTempDirectory("config")
        val old = Files.createDirectories(config.resolve("engineerclient"))
        val new = Files.createDirectories(config.resolve("adm"))
        Files.writeString(old.resolve("chat-hider.json"), "old rules")
        Files.createDirectories(old.resolve("adr")).let { Files.writeString(it.resolve("run.json"), "run") }
        Files.writeString(old.resolve("config.json"), "old")
        Files.writeString(new.resolve("config.json"), "new")
        ConfigMigration.moveDir(old, new)
        assertEquals("old rules", Files.readString(new.resolve("chat-hider.json")))
        assertEquals("run", Files.readString(new.resolve("adr").resolve("run.json")))
        assertEquals("new", Files.readString(new.resolve("config.json")))
        // The clashing file stays behind, so nothing is lost.
        assertEquals("old", Files.readString(old.resolve("config.json")))
    }

    @Test fun emptiedOldDirIsDeleted() {
        val config = Files.createTempDirectory("config")
        val old = Files.createDirectories(config.resolve("engineerclient"))
        val new = Files.createDirectories(config.resolve("adm"))
        Files.writeString(old.resolve("stats.json"), "{}")
        ConfigMigration.moveDir(old, new)
        assertFalse(Files.exists(old))
        assertTrue(Files.exists(new.resolve("stats.json")))
    }
}
