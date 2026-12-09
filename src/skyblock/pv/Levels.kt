package com.engineerclient.skyblock.pv

import com.adm.utils.network.WebUtils
import com.google.gson.JsonParser

data class Level(val level: Int, val progress: Float, val maxed: Boolean)

object Levels {
    fun fromCumulative(xp: Double, table: IntArray, cap: Int = table.size): Level {
        val max = minOf(cap, table.size)
        var lvl = 0
        while (lvl < max && xp >= table[lvl]) lvl++
        if (lvl >= max) return Level(max, 0f, true)
        val base = if (lvl == 0) 0 else table[lvl - 1]
        return Level(lvl, ((xp - base) / (table[lvl] - base)).toFloat().coerceIn(0f, 1f), false)
    }

    fun pet(exp: Double, tier: String, type: String): Level {
        val off = PvData.rarityOffset[tier.uppercase()] ?: 0
        val max = PvData.maxPetLevel[type] ?: 100
        val tail = PvData.petTail[type] ?: 0
        var sum = 0
        val cum = IntArray(max - 1) { i ->
            sum += if (i < 99) PvData.petLevels[off + i] else tail
            sum
        }
        return fromCumulative(exp, cum).let { it.copy(level = it.level + 1) }
    }

    fun slayer(xp: Long, boss: String): Level {
        val table = PvData.slayerXp[boss] ?: return Level(0, 0f, false)
        return fromCumulative(xp.toDouble(), table)
    }
}

object Skills {
    val averaged = listOf("farming", "mining", "combat", "foraging", "fishing", "enchanting", "alchemy", "taming", "carpentry")
    val order = averaged + listOf("runecrafting", "social", "hunting")

    fun level(m: PvMember, skill: String, tables: Map<String, IntArray>): Level? {
        val table = tables[skill] ?: return null
        val cap = when (skill) { "farming" -> m.farmingCap; "taming" -> m.tamingCap; else -> table.size }
        return Levels.fromCumulative(m.skillXp["SKILL_" + skill.uppercase()] ?: 0.0, table, cap)
    }

    fun average(m: PvMember, tables: Map<String, IntArray>) = averaged.map { level(m, it, tables)?.level ?: 0 }.average()

    private const val URL = "https://api.hypixel.net/v2/resources/skyblock/skills"
    @Volatile private var cached: Map<String, IntArray>? = null

    suspend fun tables(): Map<String, IntArray> {
        cached?.let { return it }
        val body = WebUtils.fetchString(URL).getOrNull() ?: return emptyMap()
        val parsed = runCatching {
            JsonParser.parseString(body).asJsonObject.getAsJsonObject("skills").entrySet().associate { (k, v) ->
                val s = v.asJsonObject
                val max = s.get("maxLevel").asInt
                val lv = s.getAsJsonArray("levels").take(max)
                k.lowercase() to IntArray(lv.size) { lv[it].asJsonObject.get("totalExpRequired").asInt }
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() } ?: return emptyMap()
        cached = parsed
        return parsed
    }
}
