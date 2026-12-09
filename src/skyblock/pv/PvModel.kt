package com.engineerclient.skyblock.pv

import com.adm.utils.network.hypixelapi.HypixelData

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
    val dungeons: HypixelData.DungeonsData,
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
