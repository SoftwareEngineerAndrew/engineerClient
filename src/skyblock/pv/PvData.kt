package com.engineerclient.skyblock.pv

import com.google.gson.JsonObject
import com.google.gson.JsonParser

object PvData {
    private val root: JsonObject =
        PvData::class.java.getResourceAsStream("/assets/engineerclient/pv/data.json")!!
            .use { JsonParser.parseString(it.readBytes().toString(Charsets.UTF_8)).asJsonObject }

    private fun ints(name: String) = root.getAsJsonArray(name).let { a -> IntArray(a.size()) { a[it].asInt } }
    private fun obj(name: String) = root.getAsJsonObject(name)

    val petLevels: IntArray = ints("petLevels")
    val rarityOffset: Map<String, Int> = obj("rarityOffset").entrySet().associate { it.key to it.value.asInt }
    val maxPetLevel: Map<String, Int> = obj("maxLevel").entrySet().associate { it.key to it.value.asInt }
    val petTail: Map<String, Int> = obj("tail").entrySet().associate { it.key to it.value.asInt }
    val slayerXp: Map<String, IntArray> =
        obj("slayerXp").entrySet().associate { (k, v) -> k to v.asJsonArray.let { a -> IntArray(a.size()) { a[it].asInt } } }
    private val textures = obj("petTextures")
    private val tiers = listOf("COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC")

    fun petTexture(type: String, tier: String): String? {
        val i = tiers.indexOf(tier.uppercase()).takeIf { it >= 0 } ?: return null
        return textures.get("$type;$i")?.asString
    }

    fun warm() = Unit
}
