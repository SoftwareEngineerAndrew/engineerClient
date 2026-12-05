package com.engineerclient.p3sim

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path

// ADS world dim type = Hypixel dungeon worlds: overworld type, y 0..255 (16 sections; boss arena + dungeon captured there), no sky light (Hypixel sends 0 everywhere; vanilla -64..319 lit roof-gap rooms in sim).
// Dim type = registry entry sent by id (direct holder unencodable in login) -> data pack written to world `datapacks` before creation, listed in world data config. One file minecraft:overworld
// copied from game's own w/ few values changed -> new game fields still load. Sim world rebuilt every open -> pack never outlives it. Pure/headless; MC side: SimWorld.installEnvPack.
object WorldEnv {
    const val PACK_NAME = "ads-env"

    // game names world-folder packs `file/<folder>`
    const val PACK_ID = "file/$PACK_NAME"

    const val MIN_Y = 0
    const val HEIGHT = 256

    // no sky light -> every enclosed room "dark" -> cave mood sound (ambient.cave), which Hypixel never plays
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

    // fits running game exactly: min_format major.minor .. any minor of major (SharedConstants...packVersion(SERVER_DATA))
    fun packMetaJson(major: Int, minor: Int): String {
        val pack = JsonObject()
        pack.addProperty("description", "ADS world settings")
        pack.add("min_format", GSON.toJsonTree(intArrayOf(major, minor)))
        pack.addProperty("max_format", major)
        val root = JsonObject()
        root.add("pack", pack)
        return GSON.toJson(root)
    }

    // -> <worldDir>/datapacks/ads-env/{pack.mcmeta, data/minecraft/dimension_type/overworld.json}; worldDir need not exist; replaces existing; returns pack dir
    fun installPack(worldDir: Path, vanillaDimensionJson: String, packMajor: Int, packMinor: Int): Path {
        val root = worldDir.resolve("datapacks").resolve(PACK_NAME)
        // built before any write: bad file leaves no half pack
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
