package com.engineerclient.clearbreakdown

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

sealed interface Relayed {
    // candidates = who could've got it; exact = known finder.
    data class Secret(val key: String, val roomKey: String, val roomName: String, val candidates: List<String>, val exact: Boolean) : Relayed

    // roomKey "" = no room, null = no longer seen.
    data class Presence(val player: String, val roomKey: String?) : Relayed
}

// Clear Breakdown frames on ADR Online socket: send {"t":"cb","d":[...]}; site relays to sender's party + "from".
// Items: {"s":key,"r":roomKey,"n":roomName,"c":[names],"x":exact} secret; {"p":name,"r"?:roomKey} presence (no "r"=not seen).
// Site closes socket on frame >4096 chars -> maxChars margin.
object RelayCodec {
    fun frames(items: List<Relayed>, maxChars: Int = 3500): List<String> {
        val out = ArrayList<String>()
        var batch = JsonArray()
        var size = 0
        for (item in items) {
            val json = encode(item)
            val len = json.toString().length + 1
            if (batch.size() > 0 && FRAME_OVERHEAD + size + len > maxChars) {
                out += frame(batch); batch = JsonArray(); size = 0
            }
            batch.add(json); size += len
        }
        if (batch.size() > 0) out += frame(batch)
        return out
    }

    fun decode(text: String): Pair<String, List<Relayed>>? = try {
        val o = JsonParser.parseString(text).asJsonObject
        if (o.str("t") != "cb") null
        else {
            val from = o.str("from")
            val d = o.get("d")
            if (from == null || d == null || !d.isJsonArray) null
            else from to d.asJsonArray.mapNotNull { item(it) }
        }
    } catch (_: Exception) {
        null
    }

    private const val FRAME_OVERHEAD = 16

    private fun frame(batch: JsonArray) = JsonObject().apply { addProperty("t", "cb"); add("d", batch) }.toString()

    private fun encode(item: Relayed): JsonObject = JsonObject().apply {
        when (item) {
            is Relayed.Secret -> {
                addProperty("s", item.key); addProperty("r", item.roomKey); addProperty("n", item.roomName)
                add("c", JsonArray().apply { item.candidates.forEach { add(it) } }); addProperty("x", item.exact)
            }
            is Relayed.Presence -> { addProperty("p", item.player); item.roomKey?.let { addProperty("r", it) } }
        }
    }

    private fun item(e: JsonElement): Relayed? {
        if (!e.isJsonObject) return null
        val o = e.asJsonObject
        o.str("p")?.let { return Relayed.Presence(it, o.str("r")) }
        val key = o.str("s") ?: return null
        val room = o.str("r") ?: return null
        val name = o.str("n") ?: return null
        val c = o.get("c")?.takeIf { it.isJsonArray }?.asJsonArray ?: return null
        val x = o.get("x")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: return null
        return Relayed.Secret(key, room, name, c.mapNotNull { n -> n.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString }, x)
    }

    private fun JsonObject.str(k: String): String? = get(k)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString
}
