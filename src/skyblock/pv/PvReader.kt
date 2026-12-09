package com.engineerclient.skyblock.pv

import com.adm.utils.network.hypixelapi.HypixelData
import com.google.gson.Gson
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken

object PvReader {
    private val gson = Gson()
    private val invBlobs = mapOf(
        "inv_contents" to Blob.INV,
        "inv_armor" to Blob.ARMOR,
        "equipment_contents" to Blob.EQUIPMENT,
        "ender_chest_contents" to Blob.ENDER,
        "personal_vault_contents" to Blob.VAULT,
    )

    fun read(reader: JsonReader, uuid: String, name: String): Result<PvPlayer> = runCatching {
        var cause: String? = null
        val profiles = ArrayList<PvProfile>(4)
        reader.obj { key ->
            when (key) {
                "cause" -> cause = nullOr { nextString() }
                "profiles" -> arr { profile(this, uuid)?.let(profiles::add) }
                else -> skipValue()
            }
        }
        cause?.let { throw PvError(it) }
        if (profiles.isEmpty()) throw PvError("No SkyBlock profiles")
        profiles.sortByDescending { it.selected }
        PvPlayer(uuid, name, profiles)
    }.recoverCatching { throw it as? PvError ?: PvError("Couldn't read profile") }

    private fun profile(r: JsonReader, uuid: String): PvProfile? {
        if (r.peek() == JsonToken.NULL) { r.nextNull(); return null }
        var id = ""
        var cute = ""
        var mode: String? = null
        var selected = false
        var bank: Double? = null
        var member: PvMember? = null
        r.obj { key ->
            when (key) {
                "profile_id" -> id = nullOr { nextString() } ?: ""
                "cute_name" -> cute = nullOr { nextString() } ?: ""
                "game_mode" -> mode = nullOr { nextString() }
                "selected" -> selected = nullOr { nextBoolean() } ?: false
                "banking" -> obj { if (it == "balance") bank = nullOr { nextDouble() } else skipValue() }
                "members" -> obj { if (it == uuid && peek() != JsonToken.NULL) member = member(this) else skipValue() }
                else -> skipValue()
            }
        }
        return member?.let { PvProfile(id, cute, mode, selected, bank, it) }
    }

    private fun member(r: JsonReader): PvMember {
        var purse = 0.0
        var souls = 0
        var sbXp = 0
        val skills = HashMap<String, Double>()
        val slayers = HashMap<String, Slayer>()
        val pets = ArrayList<Pet>()
        var dungeons = HypixelData.DungeonsData()
        var power: String? = null
        val tunings = HashMap<String, Int>()
        val blobs = HashMap<Blob, String>()
        val backpacks = HashMap<Int, String>()
        val wardrobe = HashMap<Int, Map<String, String>>()
        var prism = false
        var contacts = 0
        var farmingCap = 50
        var tamingCap = 50
        var wornSet = 0
        var wornSlot = 0
        val essence = HashMap<String, Int>()
        val kuudra = HashMap<String, Int>()
        var faction: String? = null
        val reputation = HashMap<String, Int>()
        val dojo = HashMap<String, Int>()
        val placed = HashMap<String, Int>()
        r.obj { key ->
            when (key) {
                "currencies" -> obj {
                    when (it) {
                        "coin_purse" -> purse = nullOr { nextDouble() } ?: 0.0
                        "essence" -> obj { type -> obj { f -> if (f == "current") essence[type] = int(this) else skipValue() } }
                        else -> skipValue()
                    }
                }
                "fairy_soul" -> obj { if (it == "total_collected") souls = nullOr { nextInt() } ?: 0 else skipValue() }
                "leveling" -> obj { if (it == "experience") sbXp = nullOr { nextDouble().toInt() } ?: 0 else skipValue() }
                "player_data" -> obj {
                    if (it == "experience") obj { s -> if (peek() == JsonToken.NUMBER) skills[s] = nextDouble() else skipValue() }
                    else skipValue()
                }
                "slayer" -> obj { if (it == "slayer_bosses") obj { boss -> slayer(this)?.let { s -> slayers[boss] = s } } else skipValue() }
                "pets_data" -> obj {
                    when (it) {
                        "pets" -> arr { pet(this)?.let(pets::add) }
                        "pet_care" -> obj { c -> if (c == "pet_types_sacrificed") tamingCap = minOf(60, 50 + count(this)) else skipValue() }
                        else -> skipValue()
                    }
                }
                "jacobs_contest" -> obj {
                    if (it == "perks") obj { k -> if (k == "farming_level_cap" && peek() == JsonToken.NUMBER) farmingCap = 50 + nextInt().coerceIn(0, 10) else skipValue() }
                    else skipValue()
                }
                "dungeons" -> dungeons = nullOr { gson.fromJson<HypixelData.DungeonsData>(this, HypixelData.DungeonsData::class.java) } ?: dungeons
                "accessory_bag_storage" -> obj {
                    when (it) {
                        "selected_power" -> power = nullOr { nextString() }
                        "tuning" -> obj { slot ->
                            if (slot == "slot_0") obj { stat -> if (peek() == JsonToken.NUMBER) tunings[stat] = nextInt() else skipValue() }
                            else skipValue()
                        }
                        else -> skipValue()
                    }
                }
                "inventory" -> obj {
                    when (it) {
                        in invBlobs -> data(this)?.let { d -> blobs[invBlobs.getValue(it)] = d }
                        "bag_contents" -> obj { bag -> if (bag == "talisman_bag") data(this)?.let { d -> blobs[Blob.TALISMAN] = d } else skipValue() }
                        "backpack_contents" -> obj { n -> val i = n.toIntOrNull(); data(this)?.let { d -> if (i != null) backpacks[i] = d } }
                        "wardrobe_equipped_slot" -> wornSlot = int(this)
                        else -> skipValue()
                    }
                }
                // worn set keeps only its id; its armor is in inv_armor
                "loadout" -> obj {
                    if (it == "armor") obj { n ->
                        if (n == "equipped_set") wornSet = int(this)
                        else {
                            val set = HashMap<String, String>(4)
                            obj { slot -> if (peek() == JsonToken.BEGIN_OBJECT) data(this)?.let { d -> set[slot] = d } else skipValue() }
                            val i = n.toIntOrNull()
                            if (i != null && set.isNotEmpty()) wardrobe[i] = set
                        }
                    } else skipValue()
                }
                "rift" -> obj { if (it == "access") obj { a -> if (a == "consumed_prism") prism = nullOr { nextBoolean() } ?: false else skipValue() } else skipValue() }
                "nether_island_player_data" -> obj {
                    when (it) {
                        "abiphone" -> obj { a -> if (a == "active_contacts") contacts = count(this) else skipValue() }
                        "kuudra_completed_tiers" -> obj { t -> if (t.startsWith("highest_wave")) skipValue() else kuudra[t] = int(this) }
                        "selected_faction" -> faction = nullOr { nextString() }
                        "mages_reputation", "barbarians_reputation" -> reputation[it.removeSuffix("_reputation")] = int(this)
                        "dojo" -> obj { d -> if (d.startsWith("dojo_points_")) dojo[d.removePrefix("dojo_points_")] = int(this) else skipValue() }
                        else -> skipValue()
                    }
                }
                "mining_core" -> obj {
                    if (it == "crystals") obj { c -> obj { f -> if (f == "total_placed") placed[c.removeSuffix("_crystal")] = int(this) else skipValue() } }
                    else skipValue()
                }
                else -> skipValue()
            }
        }
        return PvMember(purse, souls, sbXp, skills, slayers, pets, dungeons, power, tunings, blobs, backpacks, wardrobe, prism, contacts, farmingCap, tamingCap,
            (if (wornSet > 0) wornSet else wornSlot).coerceAtLeast(0), PvMisc(essence, kuudra, faction, reputation, dojo, placed))
    }

    private fun slayer(r: JsonReader): Slayer? {
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return null }
        var xp = 0L
        val kills = IntArray(5)
        r.obj { key ->
            when {
                key == "xp" -> xp = nullOr { nextDouble().toLong() } ?: 0L
                key.startsWith("boss_kills_tier_") -> {
                    val t = key.removePrefix("boss_kills_tier_").toIntOrNull()
                    if (t != null && t in kills.indices && peek() == JsonToken.NUMBER) kills[t] = nextInt() else skipValue()
                }
                else -> skipValue()
            }
        }
        return Slayer(xp, kills)
    }

    private fun pet(r: JsonReader): Pet? {
        if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); return null }
        var type = ""
        var tier = ""
        var exp = 0.0
        var held: String? = null
        var active = false
        var skin: String? = null
        r.obj { key ->
            when (key) {
                "type" -> type = nullOr { nextString() } ?: ""
                "tier" -> tier = nullOr { nextString() } ?: ""
                "exp" -> exp = nullOr { nextDouble() } ?: 0.0
                "heldItem" -> held = nullOr { nextString() }
                "active" -> active = nullOr { nextBoolean() } ?: false
                "skin" -> skin = nullOr { nextString() }
                else -> skipValue()
            }
        }
        return Pet(type, tier, exp, held, active, skin)
    }

    private fun data(r: JsonReader): String? {
        var data: String? = null
        r.obj { if (it == "data") data = nullOr { nextString() } else skipValue() }
        return data?.takeIf { it.isNotEmpty() }
    }

    private fun int(r: JsonReader): Int = if (r.peek() == JsonToken.NUMBER) r.nextInt() else { r.skipValue(); 0 }

    private fun count(r: JsonReader): Int {
        var n = 0
        r.arr { skipValue(); n++ }
        return n
    }

    private inline fun JsonReader.obj(field: JsonReader.(String) -> Unit) {
        if (peek() != JsonToken.BEGIN_OBJECT) { skipValue(); return }
        beginObject()
        while (hasNext()) field(nextName())
        endObject()
    }

    private inline fun JsonReader.arr(item: JsonReader.() -> Unit) {
        if (peek() != JsonToken.BEGIN_ARRAY) { skipValue(); return }
        beginArray()
        while (hasNext()) item()
        endArray()
    }

    private inline fun <T> JsonReader.nullOr(read: JsonReader.() -> T): T? =
        if (peek() == JsonToken.NULL) { nextNull(); null } else read()
}
