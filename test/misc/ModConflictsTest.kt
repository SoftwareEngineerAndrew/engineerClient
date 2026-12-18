package com.engineerclient.misc

import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class ModConflictsTest {
    @Test
    fun namesOnlyLoadedModsInOrder() {
        val loaded = setOf("catharsis", "sodium", "gnetum")
        assertEquals(listOf("Gnetum", "Catharsis"), ModConflicts.found { it in loaded })
        assertEquals(emptyList(), ModConflicts.found { false })

        val added = setOf(
            "noammaddons", "ixeris", "betterblockentities", "odin",
            "devonian", "lumen", "birdaddon", "blade-addons",
        )
        assertEquals(
            listOf("NoammAddons", "Ixeris", "Better Block Entities", "Odin", "Devonian", "Lumen", "Bird Addons", "Blade Addons"),
            ModConflicts.found { it in added },
        )
        assertEquals(listOf("Bird Addons", "Blade Addons"), ModConflicts.found { it == "birdaddons" || it == "bladeaddons" })
    }

    @Test
    fun manifestConflictsMatchList() {
        val json = JsonParser.parseString(Files.readString(Path.of("src/resources/fabric.mod.json"))).asJsonObject
        assertEquals(ModConflicts.MODS.keys, json.getAsJsonObject("conflicts").keySet())
    }

    @Test
    fun disablesOnlyJarsBesideEc() {
        val mods = Path.of("/game/mods")
        val jars = mapOf(
            "gnetum" to mods.resolve("gnetum-1.0.jar"),
            "catharsis" to Path.of("/elsewhere/catharsis.jar"),
            "exordium" to null,
        )
        assertEquals(mapOf("gnetum" to mods.resolve("gnetum-1.0.jar")), ModConflicts.sameFolder(mods.resolve("engineerclient.jar"), jars))
        assertEquals(emptyMap(), ModConflicts.sameFolder(Path.of("/dev/build/classes"), jars))
        assertEquals(mods.resolve("gnetum-1.0.jar.disabled"), ModConflicts.disabledName(mods.resolve("gnetum-1.0.jar")))
    }
}
