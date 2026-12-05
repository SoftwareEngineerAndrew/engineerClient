package com.engineerclient.p3sim

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path

// Hypixel's dungeon worlds are 0-255 with sky light 0 everywhere; on a vanilla overworld, rooms with roof gaps were lit in the sim.
// The dimension type is a registry entry sent by id, so it's changed through a data pack written into the world before it's
// created, copied from the game's own file so fields a game update adds still load.
object WorldEnv {
    const val PACK_NAME = "ads-env"

    // The game names a pack found in a world folder `file/<folder>`.
    const val PACK_ID = "file/$PACK_NAME"

    const val MIN_Y = 0
    const val HEIGHT = 256

    // With no sky light every enclosed room counts as dark for the cave mood sound, which Hypixel never plays.
    private const val AMBIENT_SOUNDS_KEY = "minecraft:audio/ambient_sounds"

    fun dimensionTypeJson(vanilla: String): String {
        val o = JsonParser.parseString(vanilla).asJsonObject
        o.addProperty("has_skylight", false)
        o.addProperty("has_ceiling", false)
        o.addProperty("min_y", MIN_Y)
        o.addProperty("height", HEIGHT)
        o.addProperty("logical_height", HEIGHT)
        o.addProperty("ambient_light", 0.0)
        (o.get("attributes") as? JsonObject)?.remove(AMBIENT_SOUNDS_KEY)
        return GSON.toJson(o)
    }

    fun packMetaJson(major: Int, minor: Int): String {
        val pack = JsonObject()
        pack.addProperty("description", "ADS world settings")
        pack.add("min_format", GSON.toJsonTree(intArrayOf(major, minor)))
        pack.addProperty("max_format", major)
        val root = JsonObject()
        root.add("pack", pack)
        return GSON.toJson(root)
    }

    fun installPack(worldDir: Path, vanillaDimensionJson: String, packMajor: Int, packMinor: Int): Path {
        val root = worldDir.resolve("datapacks").resolve(PACK_NAME)
        // Built before anything is written, so a bad file leaves no half pack for the game to trip over.
        val dimension = dimensionTypeJson(vanillaDimensionJson)
        val meta = packMetaJson(packMajor, packMinor)
        val dimFile = root.resolve("data").resolve("minecraft").resolve("dimension_type").resolve("overworld.json")
        Files.createDirectories(dimFile.parent)
        Files.writeString(root.resolve("pack.mcmeta"), meta)
        Files.writeString(dimFile, dimension)
        return root
    }

    private val GSON = GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create()
}
