package com.engineerclient.cleargallery

import com.google.gson.*

data class SavedRoom(val name: String, val type: String, val shape: String, val rotation: String,
                     val checkmark: String, val tiles: List<List<Int>>, val core: Int?, val found: Int? = null)
data class SavedDoor(val x: Int, val z: Int, val rotation: String, val type: String, val color: Int)
data class Clear(
    val recording: String, val floor: String, val startMs: Long, val timeMs: Long, val paul: Boolean,
    val players: List<String>, val skipped: List<String>, val rooms: List<SavedRoom>, val doors: List<SavedDoor>,
    val lobby: String?, val gameTime: Long, val viewer: String?,
) { val size get() = players.size }

object ClearFile {
    private const val VERSION = 1

    fun write(c: Clear): String = JsonObject().apply {
        addProperty("v", VERSION); addProperty("recording", c.recording); addProperty("floor", c.floor)
        addProperty("startMs", c.startMs); addProperty("timeMs", c.timeMs); addProperty("paul", c.paul)
        add("players", strings(c.players)); add("skipped", strings(c.skipped))
        add("rooms", JsonArray().also { a -> for (r in c.rooms) a.add(JsonObject().apply {
            addProperty("name", r.name); addProperty("type", r.type); addProperty("shape", r.shape)
            addProperty("rotation", r.rotation); addProperty("checkmark", r.checkmark)
            add("tiles", JsonArray().also { t -> r.tiles.forEach { p -> t.add(JsonArray().also { xy -> p.forEach(xy::add) }) } })
            r.core?.let { addProperty("core", it) }; r.found?.let { addProperty("found", it) }
        }) })
        add("doors", JsonArray().also { a -> for (d in c.doors) a.add(JsonObject().apply {
            addProperty("x", d.x); addProperty("z", d.z); addProperty("rotation", d.rotation); addProperty("type", d.type); addProperty("color", d.color)
        }) })
        c.lobby?.let { addProperty("lobby", it) }; addProperty("gameTime", c.gameTime); c.viewer?.let { addProperty("viewer", it) }
    }.toString()

    fun read(text: String): Clear? = runCatching {
        val o = JsonParser.parseString(text).asJsonObject
        if (o["v"].asInt != VERSION) return null
        Clear(
            o["recording"].asString, o["floor"].asString, o["startMs"].asLong, o["timeMs"].asLong, o["paul"].asBoolean,
            o["players"].asJsonArray.map { it.asString }, o["skipped"].asJsonArray.map { it.asString },
            o["rooms"].asJsonArray.map { e ->
                val r = e.asJsonObject
                SavedRoom(r["name"].asString, r["type"].asString, r["shape"].asString, r["rotation"].asString, r["checkmark"].asString,
                    r["tiles"].asJsonArray.map { t -> t.asJsonArray.map { it.asInt }.also { require(it.size == 2) } }, r["core"]?.asInt, r["found"]?.asInt)
            },
            o["doors"].asJsonArray.map { e -> e.asJsonObject.let { d -> SavedDoor(d["x"].asInt, d["z"].asInt, d["rotation"].asString, d["type"].asString, d["color"].asInt) } },
            o["lobby"]?.asString, o["gameTime"].asLong, o["viewer"]?.asString,
        )
    }.getOrNull()

    private fun strings(list: List<String>) = JsonArray().also { a -> list.forEach(a::add) }
}
