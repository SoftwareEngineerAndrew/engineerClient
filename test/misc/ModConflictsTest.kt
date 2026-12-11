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
    }

    @Test
    fun manifestConflictsMatchList() {
        val json = JsonParser.parseString(Files.readString(Path.of("src/resources/fabric.mod.json"))).asJsonObject
        assertEquals(ModConflicts.MODS.keys, json.getAsJsonObject("conflicts").keySet())
    }
}
