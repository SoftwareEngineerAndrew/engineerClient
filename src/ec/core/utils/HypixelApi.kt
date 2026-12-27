package adm.ec.utils.network.hypixelapi

import adm.ec.features.impl.render.ClickGUIModule
import adm.ec.utils.network.WebUtils
import com.engineerclient.skyblock.pv.PvItems
import com.engineerclient.skyblock.pv.PvReader
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.stream.JsonReader
import java.io.Reader
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

object HypixelData {
    @Volatile var apiBaseUrl: String = ""
    @Volatile var apiKey: String = ""
    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

    fun effectiveProxyUrl(): String =
        apiBaseUrl.trim().ifEmpty { ClickGUIModule.hypixelApiUrl.trim() }

    fun isConfigured(): Boolean =
        effectiveProxyUrl().isNotEmpty() || apiKey.trim().isNotEmpty()

    fun getCached(key: String, maxAgeMs: Long = 60_000L): JsonObject? {
        val entry = cache[key] ?: return null
        return if (System.currentTimeMillis() - entry.first <= maxAgeMs) entry.second else null
    }

    fun putCached(key: String, data: JsonObject) {
        cache[key] = System.currentTimeMillis() to data
    }

    fun clear() = cache.clear()
}

object RequestUtils {
    data class ResolvedPlayer(val uuid: String, val name: String)

    data class PlayerSummary(
        val uuid: String,
        val name: String,
        val cataLevel: Double = 0.0,
        val secrets: Int = 0,
        val magicalPower: Int = 0,
        val pbByFloor: Map<String, Int> = emptyMap(),
        val apiDisabled: Boolean = false,
        val fetchedAtMs: Long = System.currentTimeMillis(),
    )

    private const val UUID_TTL_MS = 30 * 60 * 1000L
    private const val SUMMARY_TTL_MS = 5 * 60 * 1000L
    private const val SECRETS_TTL_MS = 30 * 1000L

    private val uuidCache = ConcurrentHashMap<String, Pair<Long, ResolvedPlayer>>()
    private val secretCache = ConcurrentHashMap<String, Pair<Long, Int>>()
    private val summaryCache = ConcurrentHashMap<String, PlayerSummary>()

    fun clearCaches() {
        uuidCache.clear()
        secretCache.clear()
        summaryCache.clear()
    }

    fun resolveProfileEndpoint(uuid: String): Pair<String, Map<String, String>>? {
        val proxy = HypixelData.effectiveProxyUrl().trimEnd('/')
        if (proxy.isNotEmpty()) {
            val url = when {
                proxy.contains('?') -> "$proxy&uuid=$uuid"
                proxy.endsWith("/profiles") -> "$proxy?uuid=$uuid"
                else -> "$proxy/get/$uuid"
            }
            return url to emptyMap()
        }
        val key = HypixelData.apiKey.trim()
        if (key.isNotEmpty()) {
            return "https://api.hypixel.net/v2/skyblock/profiles?uuid=$uuid" to mapOf("API-Key" to key)
        }
        return null
    }

    suspend fun resolveUuid(name: String): Result<ResolvedPlayer> {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return Result.failure(IllegalArgumentException("Empty username"))
        val key = trimmed.lowercase()
        val now = System.currentTimeMillis()
        uuidCache[key]?.let { (ts, resolved) ->
            if (now - ts < UUID_TTL_MS) return Result.success(resolved)
        }
        val enc = URLEncoder.encode(trimmed, Charsets.UTF_8)
        val urls = listOf(
            "https://api.mojang.com/users/profiles/minecraft/$enc",
            "https://api.minecraftservices.com/minecraft/profile/lookup/name/$enc",
        )
        var lastError: Throwable? = null
        for (url in urls) {
            val res = WebUtils.fetchJson(url)
            val obj = res.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            if (obj != null) {
                val id = obj.get("id")?.asString?.replace("-", "")?.lowercase()
                val canonical = obj.get("name")?.asString ?: trimmed
                if (!id.isNullOrEmpty()) {
                    val resolved = ResolvedPlayer(id, canonical)
                    uuidCache[key] = now to resolved
                    uuidCache[canonical.lowercase()] = now to resolved
                    return Result.success(resolved)
                }
            }
            val ex = res.exceptionOrNull()
            lastError = ex
            if (ex is WebUtils.InputStreamException && ex.statusCode in listOf(204, 400, 404)) {
                return Result.failure(ex)
            }
        }
        return Result.failure(lastError ?: IllegalStateException("Player not found"))
    }

    suspend fun fetchProfilesReader(uuid: String): Result<Reader> {
        val cleanUuid = uuid.replace("-", "").lowercase()
        val (url, headers) = resolveProfileEndpoint(cleanUuid)
            ?: return Result.failure(IllegalStateException("Profile API not configured"))
        return WebUtils.fetchReader(url, headers)
    }

    suspend fun fetchPlayerSummary(playerName: String): Result<PlayerSummary> {
        val key = playerName.trim().lowercase()
        val now = System.currentTimeMillis()
        summaryCache[key]?.let { cached ->
            if (now - cached.fetchedAtMs < SUMMARY_TTL_MS) return Result.success(cached)
        }
        val resolved = resolveUuid(playerName).getOrElse { return Result.failure(it) }
        val reader = fetchProfilesReader(resolved.uuid).getOrElse { return Result.failure(it) }
        return runCatching {
            val player = reader.use { PvReader.read(JsonReader(it), resolved.uuid, resolved.name) }
                .getOrThrow()
            val profile = player.profiles.firstOrNull { it.selected } ?: player.profiles.first()
            val m = profile.member
            val d = m.dungeons
            val mp = runCatching {
                val items = PvItems(m) { task -> task() }
                items.magicalPower() ?: 0
            }.getOrDefault(0)
            val pbs = HashMap<String, Int>()
            d.dungeonTypes.catacombs.fastestTimeSPlus.forEach { (k, ms) ->
                val sec = (ms / 1000.0).toInt()
                if (sec > 0) pbs[if (k == "0") "E" else "F$k"] = sec
            }
            d.dungeonTypes.mastermode.fastestTimeSPlus.forEach { (k, ms) ->
                val sec = (ms / 1000.0).toInt()
                if (sec > 0) pbs["M$k"] = sec
            }
            PlayerSummary(
                uuid = resolved.uuid,
                name = resolved.name,
                cataLevel = d.dungeonTypes.catacombs.level,
                secrets = d.secrets,
                magicalPower = mp,
                pbByFloor = pbs,
                apiDisabled = !m.inventoryApi,
                fetchedAtMs = System.currentTimeMillis(),
            ).also {
                summaryCache[key] = it
                summaryCache[resolved.name.lowercase()] = it
                secretCache[key] = it.fetchedAtMs to it.secrets
            }
        }
    }

    suspend fun pullSecrets(playerName: String): Result<Int> {
        val key = playerName.trim().lowercase()
        val now = System.currentTimeMillis()
        secretCache[key]?.let { (ts, count) ->
            if (now - ts < SECRETS_TTL_MS) return Result.success(count)
        }
        val proxy = HypixelData.effectiveProxyUrl().trimEnd('/')
        if (proxy.isNotEmpty() && !proxy.contains('?') && !proxy.endsWith("/profiles")) {
            val resolved = resolveUuid(playerName).getOrNull()
            val target = resolved?.uuid ?: playerName.trim()
            val res = WebUtils.fetchJson("$proxy/secrets/$target")
            val obj = res.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            if (obj != null && (obj.has("secrets") || obj.has("total"))) {
                val secrets = obj.get("secrets")?.asInt ?: obj.get("total")?.asInt ?: 0
                secretCache[key] = now to secrets
                return Result.success(secrets)
            }
        }
        return fetchPlayerSummary(playerName).map { it.secrets }
    }

    suspend fun fetchProfile(playerName: String): Result<JsonElement> {
        val resolved = resolveUuid(playerName).getOrElse { return Result.failure(it) }
        val (url, headers) = resolveProfileEndpoint(resolved.uuid)
            ?: return Result.failure(IllegalStateException("Profile API not configured"))
        return WebUtils.fetchJson(url, headers)
    }
}
