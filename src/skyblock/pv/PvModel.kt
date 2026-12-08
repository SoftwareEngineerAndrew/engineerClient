package com.engineerclient.skyblock.pv

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.features.impl.render.ClickGUIModule.hypixelApiUrl
import com.adm.utils.network.WebUtils
import com.adm.utils.network.WebUtils.InputStreamException
import com.adm.utils.network.WebUtils.fetchReader
import com.adm.utils.network.hypixelapi.HypixelData
import com.adm.utils.network.hypixelapi.RequestUtils
import com.github.stivais.commodore.Commodore
import com.github.stivais.commodore.utils.GreedyString
import com.google.gson.JsonParser
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.launch
import net.fabricmc.loader.api.FabricLoader
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class PvPlayer(val uuid: String, val name: String, val profiles: List<PvProfile>)
class PvProfile(val id: String, val cuteName: String, val gameMode: String?, val selected: Boolean, val bank: Double?, val member: PvMember)
class PvMember(
    val purse: Double, val fairySouls: Int, val sbXp: Int, val skillXp: Map<String, Double>,
    val slayers: Map<String, Slayer>, val pets: List<Pet>, val dungeons: HypixelData.DungeonsData,
    val power: String?, val tunings: Map<String, Int>, val blobs: Map<Blob, String>,
    val backpacks: Map<Int, String>, val wardrobe: Map<Int, Map<String, String>>,
    val consumedPrism: Boolean, val abiContacts: Int, val farmingCap: Int = 50, val tamingCap: Int = 50, val worn: Int = 0,
) {
    val inventoryApi get() = !blobs[Blob.INV].isNullOrEmpty()
}

data class Slayer(val xp: Long, val kills: IntArray)
data class Pet(val type: String, val tier: String, val exp: Double, val held: String?, val active: Boolean, val skin: String?)
class PvError(msg: String) : Exception(msg)
enum class Blob { INV, ARMOR, EQUIPMENT, ENDER, VAULT, TALISMAN }
data class Level(val level: Int, val progress: Float, val maxed: Boolean)

object PvData {
    private val root = PvData::class.java.getResourceAsStream("/assets/engineerclient/pv/data.json")!!
        .use { JsonParser.parseString(it.readBytes().toString(Charsets.UTF_8)).asJsonObject }
    private fun intMap(name: String) = root.getAsJsonObject(name).entrySet().associate { it.key to it.value.asInt }
    val petLevels: IntArray = root.getAsJsonArray("petLevels").let { a -> IntArray(a.size()) { a[it].asInt } }
    val rarityOffset: Map<String, Int> = intMap("rarityOffset")
    val maxPetLevel: Map<String, Int> = intMap("maxLevel")
    val petTail: Map<String, Int> = intMap("tail")
    val slayerXp: Map<String, IntArray> = root.getAsJsonObject("slayerXp").entrySet().associate { (k, v) -> k to v.asJsonArray.let { a -> IntArray(a.size()) { a[it].asInt } } }
    private val textures = root.getAsJsonObject("petTextures")
    private val tiers = listOf("COMMON", "UNCOMMON", "RARE", "EPIC", "LEGENDARY", "MYTHIC")
    fun petTexture(type: String, tier: String): String? = tiers.indexOf(tier.uppercase()).takeIf { it >= 0 }?.let { textures.get("$type;$it")?.asString }
    fun warm() = Unit
}

object Levels {
    fun fromCumulative(xp: Double, table: IntArray, cap: Int = table.size): Level {
        val max = minOf(cap, table.size); var lvl = 0
        while (lvl < max && xp >= table[lvl]) lvl++
        if (lvl >= max) return Level(max, 0f, true)
        val base = if (lvl == 0) 0 else table[lvl - 1]
        return Level(lvl, ((xp - base) / (table[lvl] - base)).toFloat().coerceIn(0f, 1f), false)
    }

    fun pet(exp: Double, tier: String, type: String): Level {
        val off = PvData.rarityOffset[tier.uppercase()] ?: 0; val max = PvData.maxPetLevel[type] ?: 100; val tail = PvData.petTail[type] ?: 0
        var sum = 0; val cum = IntArray(max - 1) { i -> sum += if (i < 99) PvData.petLevels[off + i] else tail; sum }
        return fromCumulative(exp, cum).let { it.copy(level = it.level + 1) }
    }

    fun slayer(xp: Long, boss: String): Level = PvData.slayerXp[boss]?.let { fromCumulative(xp.toDouble(), it) } ?: Level(0, 0f, false)
}

object Skills {
    @Volatile private var cached: Map<String, IntArray>? = null
    suspend fun tables(): Map<String, IntArray> {
        cached?.let { return it }
        val body = WebUtils.fetchString("https://api.hypixel.net/v2/resources/skyblock/skills").getOrNull() ?: return emptyMap()
        return runCatching {
            JsonParser.parseString(body).asJsonObject.getAsJsonObject("skills").entrySet().associate { (k, v) ->
                val s = v.asJsonObject; val lv = s.getAsJsonArray("levels").take(s.get("maxLevel").asInt)
                k.lowercase() to IntArray(lv.size) { lv[it].asJsonObject.get("totalExpRequired").asInt }
            }
        }.getOrNull()?.takeIf { it.isNotEmpty() }?.also { cached = it } ?: emptyMap()
    }
}

object PvSource {
    private class Entry(val player: PvPlayer) { val at = System.currentTimeMillis(); val items = player.profiles.associateWith { PvItems(it.member) } }
    private val cache = ConcurrentHashMap<String, Entry>()

    fun load(name: String, done: (Result<PvPlayer>) -> Unit) {
        val key = name.lowercase(); val now = System.currentTimeMillis()
        cache.values.removeIf { now - it.at >= 600_000L }
        cache[key]?.let { e -> mc.execute { done(Result.success(e.player)) }; return }
        AdmMod.scope.launch {
            runCatching { PvData.warm() }
            val result = fetch(name).onSuccess { cache[key] = Entry(it) }
            mc.execute { done(result) }
        }
    }

    fun items(profile: PvProfile): PvItems = cache.values.firstNotNullOfOrNull { it.items[profile] } ?: PvItems(profile.member)

    private suspend fun fetch(name: String): Result<PvPlayer> {
        val r = RequestUtils.getUuid(name); val id = r.getOrNull() ?: return Result.failure(PvError(uuidError(r.exceptionOrNull())))
        return fetchReader(hypixelApiUrl + "get/" + id.id) { PvReader.read(JsonReader(it), id.id, id.name) }
            .mapCatching { it.getOrThrow() }.recoverCatching { throw PvError(loadError(it)) }
    }

    internal fun uuidError(e: Throwable?): String =
        if (e == null || e is InputStreamException && e.status in intArrayOf(204, 400, 404)) "Player not found" else "Couldn't reach Mojang"

    internal fun loadError(e: Throwable): String = when (e) {
        is PvError -> e.message ?: "Couldn't read profile"
        is InputStreamException -> "Couldn't load profile (HTTP ${e.status})"
        is IOException -> "Couldn't reach the profile API"
        else -> "Couldn't load profile"
    }
}

object PvCommand {
    val commands: List<Commodore> = listOfNotNull(
        Commodore("admpv") { runs { name: GreedyString? -> open(name) } },
        if (!FabricLoader.getInstance().isModLoaded("skyblockpv")) Commodore("pv") { runs { name: GreedyString? -> open(name) } } else null,
    )
    private fun open(arg: GreedyString?) {
        val name = arg?.string?.trim()?.takeIf { it.isNotEmpty() } ?: mc.user.name
        mc.schedule { mc.setScreenAndShow(PvScreen(name)) }
    }
}
