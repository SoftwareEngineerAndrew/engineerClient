package com.engineerclient.skyblock.pv

import adm.ec.skyblock.DungeonClass
import com.google.gson.annotations.SerializedName

class PvPlayer(val uuid: String, val name: String, val profiles: List<PvProfile>)

class PvProfile(
    val id: String,
    val cuteName: String,
    val gameMode: String?,
    val selected: Boolean,
    val bank: Double?,
    val member: PvMember,
)

class PvMember(
    val purse: Double,
    val fairySouls: Int,
    val sbXp: Int,
    val skillXp: Map<String, Double>,
    val slayers: Map<String, Slayer>,
    val pets: List<Pet>,
    val dungeons: PvDungeonsData,
    val power: String?,
    val tunings: Map<String, Int>,
    val blobs: Map<Blob, String>,
    val backpacks: Map<Int, String>,
    val wardrobe: Map<Int, Map<String, String>>,
    val consumedPrism: Boolean,
    val abiContacts: Int,
    val farmingCap: Int = 50,
    val tamingCap: Int = 50,
    val worn: Int = 0,
    val misc: PvMisc = PvMisc(),
) {
    val inventoryApi get() = blobs[Blob.INV].isNullOrEmpty().not()
}

data class PvClassLevel(val dungeonClass: DungeonClass, val level: Double)

data class PvDungeonTypeData(
    val experience: Double = 0.0,
    @SerializedName("tier_completions") val tierCompletions: Map<String, Double> = emptyMap(),
    @SerializedName("watcher_kills") val watcherKills: Map<String, Double> = emptyMap(),
    @SerializedName("fastest_time_s_plus") val fastestTimeSPlus: Map<String, Double> = emptyMap(),
    @SerializedName("fastest_time_s") val fastestTimeS: Map<String, Double> = emptyMap(),
    @SerializedName("fastest_time") val fastestTime: Map<String, Double> = emptyMap(),
) {
    val level: Double get() = catacombsLevel(experience)
    val watcherKillCount: Int get() = watcherKills.values.sum().toInt()
    val totalRuns: Int get() = tierCompletions.filterKeys { it != "total" }.values.sum().toInt()
}

data class PvDungeonTypes(
    val catacombs: PvDungeonTypeData = PvDungeonTypeData(),
    @SerializedName("master_catacombs") val mastermode: PvDungeonTypeData = PvDungeonTypeData(),
)

data class PvClassExperience(val experience: Double = 0.0)

data class PvDungeonsData(
    @SerializedName("dungeon_types") val dungeonTypes: PvDungeonTypes = PvDungeonTypes(),
    @SerializedName("player_classes") val playerClasses: Map<String, PvClassExperience> = emptyMap(),
    val secrets: Int = 0,
) {
    val classLevels: List<PvClassLevel>
        get() = listOf(
            "healer" to DungeonClass.HEALER,
            "mage" to DungeonClass.MAGE,
            "berserk" to DungeonClass.BERSERK,
            "archer" to DungeonClass.ARCHER,
            "tank" to DungeonClass.TANK,
        ).map { (key, clazz) ->
            PvClassLevel(clazz, catacombsLevel(playerClasses[key]?.experience ?: 0.0))
        }

    val classAverage: Double
        get() = classLevels.map { it.level }.average().takeIf { !it.isNaN() } ?: 0.0

    val totalRuns: Int
        get() = dungeonTypes.catacombs.totalRuns + dungeonTypes.mastermode.totalRuns

    val avrSecrets: Double
        get() = if (totalRuns > 0) secrets.toDouble() / totalRuns.toDouble() else 0.0
}

private val CATA_XP = doubleArrayOf(
    50.0, 75.0, 110.0, 160.0, 230.0, 330.0, 470.0, 670.0, 950.0, 1340.0,
    1890.0, 2665.0, 3760.0, 5260.0, 7380.0, 10300.0, 14400.0, 20000.0, 27600.0, 38000.0,
    52500.0, 71500.0, 97000.0, 132000.0, 180000.0, 243000.0, 328000.0, 445000.0, 600000.0, 800000.0,
    1065000.0, 1410000.0, 1900000.0, 2500000.0, 3300000.0, 4300000.0, 5600000.0, 7200000.0, 9200000.0, 12000000.0,
    15000000.0, 19000000.0, 24000000.0, 30000000.0, 38000000.0, 48000000.0, 60000000.0, 75000000.0, 93000000.0, 116250000.0,
)

private fun catacombsLevel(xp: Double): Double {
    var rem = xp.coerceAtLeast(0.0)
    var lvl = 0
    for (req in CATA_XP) {
        if (rem < req) return lvl + rem / req
        rem -= req
        lvl++
    }
    return lvl + rem / 200_000_000.0
}

class PvMisc(
    val essence: Map<String, Int> = emptyMap(),
    val kuudra: Map<String, Int> = emptyMap(),
    val faction: String? = null,
    val reputation: Map<String, Int> = emptyMap(),
    val dojo: Map<String, Int> = emptyMap(),
    val crystalsPlaced: Map<String, Int> = emptyMap(),
)

data class Slayer(val xp: Long, val kills: IntArray)

data class Pet(val type: String, val tier: String, val exp: Double, val held: String?, val active: Boolean, val skin: String?)

class PvError(msg: String) : Exception(msg)

enum class Blob { INV, ARMOR, EQUIPMENT, ENDER, VAULT, TALISMAN }
