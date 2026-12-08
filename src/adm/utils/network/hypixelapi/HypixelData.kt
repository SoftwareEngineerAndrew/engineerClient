package com.adm.utils.network.hypixelapi

import com.adm.features.impl.render.ClickGUIModule.hypixelApiUrl; import com.adm.utils.calculateDungeonLevel; import com.adm.utils.magicalPower
import com.adm.utils.network.WebUtils; import com.adm.utils.network.WebUtils.fetchJson; import com.adm.utils.network.WebUtils.fetchReader
import com.adm.utils.skyblock.dungeon.DungeonClass; import com.adm.utils.startsWithOneOf
import com.google.gson.GsonBuilder; import com.google.gson.TypeAdapter; import com.google.gson.annotations.SerializedName
import com.google.gson.stream.JsonReader; import com.google.gson.stream.JsonToken; import com.google.gson.stream.JsonWriter
import net.minecraft.nbt.NbtAccounter; import net.minecraft.nbt.NbtIo; import java.util.concurrent.ConcurrentHashMap
import kotlin.io.encoding.Base64; import kotlin.jvm.optionals.getOrNull

object HypixelData {
    data class PlayerInfo(val profileData: ProfilesData, val uuid: String, val name: String) { val memberData: MemberData? by lazy { profileData.profiles.find { it.selected }?.members?.get(uuid) } }
    data class ProfilesData(val cause: String? = null, @SerializedName("profiles") private val profileList: List<Profiles>? = emptyList()) { val profiles get() = profileList.orEmpty() }
    data class Profiles(val members: Map<String, MemberData> = emptyMap(), val selected: Boolean = false)
    internal class Selected(val cause: String?, val anyProfiles: Boolean, val member: MemberData?)

    private val gson = GsonBuilder().registerTypeAdapter(Inventory::class.java, InventoryAdapter).create()

    internal fun readSelected(reader: JsonReader, uuid: String): Selected {
        var cause: String? = null; var any = false; var found = false; var member: MemberData? = null; reader.beginObject()
        while (reader.hasNext()) when (reader.nextName()) {
            "cause" -> cause = reader.nullOr { nextString() }
            "profiles" -> if (reader.peek() == JsonToken.NULL) reader.nextNull() else {
                reader.beginArray()
                while (reader.hasNext()) {
                    if (reader.peek() == JsonToken.NULL) { reader.nextNull(); continue }
                    any = true; var selected = false; var own: MemberData? = null; reader.beginObject()
                    while (reader.hasNext()) when (reader.nextName()) {
                        "selected" -> selected = reader.nullOr { nextBoolean() } ?: false
                        "members" -> if (found || reader.peek() == JsonToken.NULL) reader.skipValue() else {
                            reader.beginObject(); while (reader.hasNext()) if (reader.nextName() == uuid) own = reader.nullOr { gson.fromJson<MemberData>(this, MemberData::class.java) } else reader.skipValue(); reader.endObject()
                        }
                        else -> reader.skipValue()
                    }
                    reader.endObject(); if (selected && !found) { found = true; member = own?.slim() }
                }
                reader.endArray()
            }
            else -> reader.skipValue()
        }
        reader.endObject(); return Selected(cause, any, member)
    }

    private inline fun <T> JsonReader.nullOr(read: JsonReader.() -> T): T? = if (peek() == JsonToken.NULL) { nextNull(); null } else read()

    private object InventoryAdapter : TypeAdapter<Inventory>() {
        override fun write(out: JsonWriter, value: Inventory?) = throw UnsupportedOperationException()
        override fun read(reader: JsonReader): Inventory? {
            if (reader.peek() == JsonToken.NULL) { reader.nextNull(); return null }
            var enderChest = InventoryContents(); val bags = HashMap<String, InventoryContents>(2); reader.beginObject()
            while (reader.hasNext()) when (reader.nextName()) {
                "ender_chest_contents" -> enderChest = contents(reader)
                "bag_contents" -> if (reader.peek() == JsonToken.NULL) reader.nextNull() else {
                    reader.beginObject(); while (reader.hasNext()) { val bag = reader.nextName(); if (bag == "talisman_bag") bags[bag] = contents(reader) else reader.skipValue() }; reader.endObject()
                }
                else -> reader.skipValue()
            }
            reader.endObject(); return Inventory(enderChest, bags)
        }
        private fun contents(reader: JsonReader): InventoryContents {
            if (reader.peek() == JsonToken.NULL) { reader.nextNull(); return InventoryContents() }
            var data = ""; reader.beginObject(); while (reader.hasNext()) if (reader.nextName() == "data") data = reader.nullOr { nextString() } ?: "" else reader.skipValue(); reader.endObject()
            return InventoryContents(data)
        }
    }

    private val mpRegex = Regex("§7§4☠ §cRequires §5.+§c.")

    data class MemberData(
        val rift: RiftData = RiftData(), @SerializedName("accessory_bag_storage") val accessoryBagStorage: AccessoryBagStorage = AccessoryBagStorage(),
        val dungeons: DungeonsData = DungeonsData(), @SerializedName("nether_island_player_data") val crimsonIsle: CrimsonIsle = CrimsonIsle(),
        @SerializedName("player_stats") val playerStats: PlayerStats = PlayerStats(), val inventory: Inventory? = Inventory(),
    ) {
        @Transient private var cachedMagicalPower: Int? = null; @Transient private var cachedInventoryApi: Boolean? = null
        val magicalPower: Int get() = cachedMagicalPower ?: calculateMagicalPower().also { cachedMagicalPower = it }
        val currentTunings: Map<String, Int> get() = accessoryBagStorage.tuning.currentTunings
        val inventoryApi get() = cachedInventoryApi ?: (inventory?.eChestContents?.data?.isNotEmpty() == true)
        val assumedMagicalPower get() = magicalPower.takeUnless { it == 0 } ?: (currentTunings.values.sum() * 10)
        internal fun slim(): MemberData { val mp = magicalPower; val api = inventoryApi; return copy(inventory = null).also { it.cachedMagicalPower = mp; it.cachedInventoryApi = api } }
        private fun calculateMagicalPower(): Int {
            val talismans = inventory?.bagContents?.get("talisman_bag")?.itemStacks ?: return 0; val best = HashMap<String, Int>()
            for (item in talismans) {
                if (item == null || item.lore.any { mpRegex.matches(it) }) continue
                best.merge(if (item.id.startsWithOneOf("PARTY_HAT", "BALLOON_HAT")) "PARTY_HAT" else item.id, item.magicalPower + if (item.id == "ABICASE") crimsonIsle.abiphone.activeContacts.size / 2 else 0, ::maxOf)
            }
            return best.values.sum() + if (rift.access.consumedPrism) 11 else 0
        }
    }

    data class PlayerStats(val kills: Map<String, Float> = emptyMap()) { val bloodMobKills get() = ((kills["watcher_summon_undead"] ?: 0f) + (kills["master_watcher_summon_undead"] ?: 0f)).toInt() }
    data class CrimsonIsle(val abiphone: Abiphone = Abiphone())
    data class Abiphone(@SerializedName("active_contacts") val activeContacts: List<String> = emptyList())
    data class RiftData(val access: RiftAccess = RiftAccess())
    data class RiftAccess(@SerializedName("consumed_prism") val consumedPrism: Boolean = false)

    data class DungeonsData(@SerializedName("dungeon_types") val dungeonTypes: DungeonTypes = DungeonTypes(), @SerializedName("player_classes") val classes: Map<String, ClassData> = emptyMap(), val secrets: Long = 0) {
        @Transient private var cachedClassLevels: List<ClassLevel>? = null
        val classLevels: List<ClassLevel> get() = cachedClassLevels ?: DungeonClass.entries.filter { it != DungeonClass.EMPTY }.map { val xp = classes[it.name.lowercase()]?.experience ?: 0.0; ClassLevel(it, xp, calculateDungeonLevel(xp)) }.also { cachedClassLevels = it }
        val classAverage get() = classLevels.map { it.level }.average(); val totalClassXp get() = classLevels.sumOf { it.xp }
        val totalRuns get() = dungeonTypes.catacombs.completions + dungeonTypes.mastermode.completions
        val avrSecrets get() = if (totalRuns > 0) secrets.toDouble() / totalRuns else 0.0
    }

    data class ClassLevel(val dungeonClass: DungeonClass, val xp: Double, val level: Double)
    data class DungeonTypes(val catacombs: DungeonTypeData = DungeonTypeData(), @SerializedName("master_catacombs") val mastermode: DungeonTypeData = DungeonTypeData())
    data class ClassData(val experience: Double = 0.0)

    data class DungeonTypeData(
        val experience: Double = 0.0, @SerializedName("tier_completions") val tierComps: Map<String, Float> = emptyMap(),
        @SerializedName("fastest_time") val fastestTimes: Map<String, Float> = emptyMap(), @SerializedName("watcher_kills") val watcherKills: Map<String, Float> = emptyMap(),
        @SerializedName("fastest_time_s_plus") val fastestTimeSPlus: Map<String, Double> = emptyMap(),
    ) {
        @Transient private var cachedLevel: Double? = null
        val level: Double get() = cachedLevel ?: calculateDungeonLevel(experience).also { cachedLevel = it }
        val completions get() = (1..7).sumOf { tierComps["$it"]?.toInt() ?: 0 }; val watcherKillCount get() = watcherKills.values.sum().toInt()
    }

    data class AccessoryBagStorage(val tuning: TuningData = TuningData())
    data class TuningData(@SerializedName("slot_0") val currentTunings: Map<String, Int> = emptyMap())
    data class Inventory(@SerializedName("ender_chest_contents") val eChestContents: InventoryContents = InventoryContents(), @SerializedName("bag_contents") val bagContents: Map<String, InventoryContents> = emptyMap())

    data class InventoryContents(val data: String = "") {
        val itemStacks: List<ItemData?> get() = with(data) {
            if (isEmpty()) return emptyList()
            val list = NbtIo.readCompressed(Base64.decode(this).inputStream(), NbtAccounter.unlimitedHeap()).getList("i").getOrNull() ?: return emptyList()
            list.indices.map { i ->
                val tag = list.getCompound(i).getOrNull()?.takeIf { it.size() > 0 }?.get("tag")?.asCompound()?.get() ?: return@map null
                ItemData(tag.get("ExtraAttributes")?.asCompound()?.get()?.get("id")?.asString()?.get() ?: "", tag.get("display")?.asCompound()?.get()?.get("Lore")?.asList()?.get()?.mapNotNull { it.asString().getOrNull() } ?: emptyList())
            }
        }
    }
    data class ItemData(val id: String, val lore: List<String>)
}

object RequestUtils {
    private class TtlCache<T : Any>(private val ttlMs: Long = 10 * 60 * 1000L) {
        private class Entry<T>(val value: T, val timestamp: Long = System.currentTimeMillis())
        private val entries = ConcurrentHashMap<String, Entry<T>>()
        operator fun get(name: String): T? { prune(); return entries[name.lowercase()]?.value }
        operator fun set(name: String, value: T) { prune(); entries[name.lowercase()] = Entry(value) }
        private fun prune() { val now = System.currentTimeMillis(); entries.values.removeIf { now - it.timestamp >= ttlMs } }
    }
    private val uuidCache = TtlCache<UuidData>(); private val playerCache = TtlCache<HypixelData.PlayerInfo>()
    private fun getServer(endpoint: EndPoint, uuid: String) = "$hypixelApiUrl${endpoint.name.lowercase()}/$uuid"

    suspend fun getProfile(name: String): Result<HypixelData.PlayerInfo> {
        playerCache[name]?.let { return Result.success(it) }; val uuidData = getUuid(name).getOrElse { return Result.failure(it) }
        return fetchReader(getServer(EndPoint.GET, uuidData.id)) { HypixelData.readSelected(JsonReader(it), uuidData.id) }.mapCatching { data ->
            data.cause?.let { throw Exception("Failed to get hypixel data: $it") }
            val kept = HypixelData.ProfilesData(profileList = data.member?.let { listOf(HypixelData.Profiles(mapOf(uuidData.id to it), true)) }.orEmpty())
            HypixelData.PlayerInfo(kept, uuidData.id, uuidData.name).also { if (data.anyProfiles) playerCache[name] = it }
        }
    }
    suspend fun getUuid(name: String): Result<UuidData> {
        uuidCache[name]?.let { return Result.success(it) }
        return (fetchJson<UuidData>("https://mowojang.seraph.si/users/profiles/minecraft/$name").takeIf { it.isSuccess }
            ?: fetchJson<UuidData>("https://api.minecraftservices.com/minecraft/profile/lookup/name/$name")).onSuccess { uuidCache[name] = it }
    }
    suspend fun prefetchUuids(names: Collection<String>) {
        for (chunk in names.filter { uuidCache[it] == null }.chunked(10)) {
            val found = WebUtils.postData("https://api.minecraftservices.com/minecraft/profile/lookup/bulk/byname", WebUtils.gson.toJson(chunk)).mapCatching { WebUtils.gson.fromJson(it, Array<UuidData>::class.java) }.getOrNull() ?: continue
            for (d in found) if (!(d.id as String?).isNullOrEmpty() && (d.name as String?) != null) uuidCache[d.name] = d
        }
    }
    suspend fun pullSecrets(name: String): Result<Long> = getUuid(name).getOrElse { return Result.failure(it) }.let { fetchJson(getServer(EndPoint.SECRETS, it.id)) }
    private enum class EndPoint { SECRETS, GET }
    data class UuidData(val name: String, val id: String)
}
