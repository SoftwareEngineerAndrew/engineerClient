package com.engineerclient

import com.google.gson.JsonParser
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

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

    @Test fun doneWarningHudHasItsOwnName() {
        val core = Files.createTempDirectory("odin")
        Files.createDirectories(core.resolve("addons"))
        val file = core.resolve("addons").resolve("engineerclient.json")
        Files.writeString(file, """[{"name":"Terminals","enabled":true,"settings":{"Done Warning":{"enabled":false,"x":12}}}]""")
        ConfigMigration.run(core)
        val t = JsonParser.parseString(Files.readString(file)).asJsonArray.first().asJsonObject.getAsJsonObject("settings")
        assertFalse(t.has("Done Warning"))
        assertEquals(12, t.getAsJsonObject("Done Warning HUD")["x"].asInt)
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
}
