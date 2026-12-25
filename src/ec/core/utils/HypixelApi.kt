package adm.ec.utils.network.hypixelapi

import adm.ec.utils.network.WebUtils
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import java.util.concurrent.ConcurrentHashMap

object HypixelData {
    var apiBaseUrl: String = ""
    private val cache = ConcurrentHashMap<String, Pair<Long, JsonObject>>()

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
    private val secretCache = ConcurrentHashMap<String, Pair<Long, Int>>()

    suspend fun pullSecrets(playerName: String): Result<Int> {
        val base = HypixelData.apiBaseUrl.trimEnd('/')
        if (base.isEmpty()) return Result.failure(IllegalStateException("API URL not configured"))
        val now = System.currentTimeMillis()
        secretCache[playerName.lowercase()]?.let { (ts, count) ->
            if (now - ts < 30_000L) return Result.success(count)
        }
        return WebUtils.fetchJson("$base/secrets/$playerName").mapCatching { elem ->
            val obj = elem.asJsonObject
            val secrets = obj.get("secrets")?.asInt ?: obj.get("total")?.asInt ?: 0
            secretCache[playerName.lowercase()] = now to secrets
            secrets
        }
    }

    suspend fun fetchProfile(playerName: String): Result<JsonElement> {
        val base = HypixelData.apiBaseUrl.trimEnd('/')
        if (base.isEmpty()) return Result.failure(IllegalStateException("API URL not configured"))
        return WebUtils.fetchJson("$base/profile/$playerName")
    }
}
