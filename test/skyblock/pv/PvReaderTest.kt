package com.engineerclient.skyblock.pv

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import java.io.StringReader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PvReaderTest {
    private val raw: JsonObject by lazy { PvFixture.stream().use { JsonParser.parseReader(it).asJsonObject } }
    private val player by lazy { PvFixture.reader().use { PvReader.read(it, PvFixture.UUID, "Tester").getOrThrow() } }

    private fun read(json: String, uuid: String = "u") = PvReader.read(JsonReader(StringReader(json)), uuid, "x")

    private fun rawMember(id: String) = raw.getAsJsonArray("profiles").map { it.asJsonObject }
        .first { it["profile_id"].asString == id }["members"].asJsonObject[PvFixture.UUID].asJsonObject

    @Test fun profileCount() {
        val expected = raw.getAsJsonArray("profiles").count { it.asJsonObject["members"].asJsonObject.has(PvFixture.UUID) }
        assertEquals(expected, player.profiles.size)
        assertEquals(PvFixture.UUID, player.uuid)
        assertEquals("Tester", player.name)
    }

    @Test fun selectedFirst() {
        assertTrue(player.profiles[0].selected)
        assertEquals(1, player.profiles.count { it.selected })
    }

    @Test fun memberFields() {
        val p = player.profiles[0]
        val m = rawMember(p.id)
        val prof = raw.getAsJsonArray("profiles").map { it.asJsonObject }.first { it["profile_id"].asString == p.id }
        assertEquals(prof["cute_name"].asString, p.cuteName)
        assertEquals(prof["banking"].asJsonObject["balance"].asDouble, p.bank)
        assertEquals(m["player_data"].asJsonObject["experience"].asJsonObject["SKILL_COMBAT"].asDouble, p.member.skillXp["SKILL_COMBAT"])
        assertEquals(m["currencies"].asJsonObject["coin_purse"].asDouble, p.member.purse)
        assertEquals(m["pets_data"].asJsonObject["pets"].asJsonArray.size(), p.member.pets.size)
        val inv = m["inventory"].asJsonObject
        assertEquals(inv["inv_contents"].asJsonObject["data"].asString, p.member.blobs[Blob.INV])
        assertEquals(inv["bag_contents"].asJsonObject["talisman_bag"].asJsonObject["data"].asString, p.member.blobs[Blob.TALISMAN])
        assertEquals(inv["backpack_contents"].asJsonObject.size(), p.member.backpacks.size)
        assertEquals(inv["backpack_contents"].asJsonObject["0"].asJsonObject["data"].asString, p.member.backpacks[0])
        assertEquals(m["fairy_soul"].asJsonObject["total_collected"].asInt, p.member.fairySouls)
        assertEquals(m["leveling"].asJsonObject["experience"].asInt, p.member.sbXp)
        assertEquals(m["accessory_bag_storage"].asJsonObject["selected_power"].asString, p.member.power)
        assertEquals(m["accessory_bag_storage"].asJsonObject["tuning"].asJsonObject["slot_0"].asJsonObject["critical_damage"].asInt, p.member.tunings["critical_damage"])
        assertEquals(m["nether_island_player_data"].asJsonObject["abiphone"].asJsonObject["active_contacts"].asJsonArray.size(), p.member.abiContacts)
        assertEquals(m["dungeons"].asJsonObject["dungeon_types"].asJsonObject["catacombs"].asJsonObject["experience"].asDouble, p.member.dungeons.dungeonTypes.catacombs.experience)
        val zombie = m["slayer"].asJsonObject["slayer_bosses"].asJsonObject["zombie"].asJsonObject
        assertEquals(zombie["xp"].asLong, p.member.slayers["zombie"]!!.xp)
        assertEquals(zombie["boss_kills_tier_0"].asInt, p.member.slayers["zombie"]!!.kills[0])
        val set1 = m["loadout"].asJsonObject["armor"].asJsonObject["1"].asJsonObject
        assertEquals(set1["HELMET"].asJsonObject["data"].asString, p.member.wardrobe[1]!!["HELMET"])
        assertTrue(p.member.inventoryApi)
    }

    @Test fun skillCaps() {
        val p = player.profiles[0]
        val m = rawMember(p.id)
        val farming = 50 + m["jacobs_contest"].asJsonObject["perks"].asJsonObject["farming_level_cap"].asInt
        val taming = minOf(60, 50 + m["pets_data"].asJsonObject["pet_care"].asJsonObject["pet_types_sacrificed"].asJsonArray.size())
        assertEquals(60, farming)
        assertEquals(60, taming)
        assertEquals(farming, p.member.farmingCap)
        assertEquals(taming, p.member.tamingCap)
        val bare = player.profiles.first {
            val r = rawMember(it.id)
            r["jacobs_contest"]?.asJsonObject?.get("perks")?.asJsonObject?.has("farming_level_cap") != true &&
                r["pets_data"]?.asJsonObject?.has("pet_care") != true
        }
        assertEquals(50, bare.member.farmingCap)
        assertEquals(50, bare.member.tamingCap)
    }

    @Test fun bagOnlyProfileHasApiOff() {
        val p = player.profiles.first { it.member.blobs.size == 0 && rawMember(it.id).has("inventory") }
        assertFalse(p.member.inventoryApi)
    }

    @Test fun nonMemberProfilesSkipped() {
        val r = read("""{"success":true,"profiles":[{"profile_id":"a","cute_name":"A","members":{"other":{}}},
            {"profile_id":"b","cute_name":"B","selected":true,"members":{"u":{"currencies":{"coin_purse":5.5}}}}]}""").getOrThrow()
        assertEquals(listOf("b"), r.profiles.map { it.id })
        assertEquals(5.5, r.profiles[0].member.purse)
    }

    @Test fun wornSet() {
        val p = player.profiles[0]
        val armor = rawMember(p.id)["loadout"].asJsonObject["armor"].asJsonObject
        assertEquals(armor["equipped_set"].asInt, p.member.worn)
        assertEquals(null, p.member.wardrobe[p.member.worn])
        assertEquals(3, read("""{"profiles":[{"profile_id":"a","selected":true,"members":{"u":{"inventory":{"wardrobe_equipped_slot":3}}}}]}""").getOrThrow().profiles[0].member.worn)
    }

    @Test fun malformed() {
        assertEquals("Couldn't read profile", read("""{"profiles":[{"members":{"u":{"currencies":{"coin_purse":"x"}}}}]}""").exceptionOrNull()?.message)
    }

    @Test fun profilesNull() {
        assertEquals("No SkyBlock profiles", read("""{"success":true,"profiles":null}""").exceptionOrNull()?.message)
        assertEquals("No SkyBlock profiles", read("""{"success":true,"profiles":[]}""").exceptionOrNull()?.message)
    }

    @Test fun cause() {
        assertEquals("Invalid API key", read("""{"success":false,"cause":"Invalid API key"}""").exceptionOrNull()?.message)
    }

    @Test fun inventoryApiOff() {
        val r = read("""{"profiles":[{"profile_id":"a","cute_name":"A","game_mode":"ironman","members":{"u":
            {"fairy_soul":{"total_collected":12},"player_data":{"experience":{"SKILL_MINING":3.0}},
            "pets_data":{"pets":[{"type":"BEE","tier":"RARE","exp":10.0,"heldItem":null,"active":true}]}}}}]}""").getOrThrow()
        val m = r.profiles[0].member
        assertFalse(m.inventoryApi)
        assertEquals("ironman", r.profiles[0].gameMode)
        assertEquals(12, m.fairySouls)
        assertEquals(3.0, m.skillXp["SKILL_MINING"])
        assertEquals(Pet("BEE", "RARE", 10.0, null, true, null), m.pets[0])
    }
}
