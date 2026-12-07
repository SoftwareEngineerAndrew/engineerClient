package com.engineerclient.skyblock.pv

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.features.impl.render.ClickGUIModule.hypixelApiUrl
import com.adm.utils.network.WebUtils.InputStreamException
import com.adm.utils.network.WebUtils.fetchReader
import com.adm.utils.network.apikeys.ApiKeys
import com.adm.utils.network.hypixelapi.RequestUtils
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

object PvSource {
    private const val TTL = 10 * 60 * 1000L

    private class Entry(val player: PvPlayer) {
        val at = System.currentTimeMillis()
        val items = player.profiles.associateWith { PvItems(it.member) }
    }

    private val cache = ConcurrentHashMap<String, Entry>()

    fun load(name: String, done: (Result<PvPlayer>) -> Unit) {
        val key = name.lowercase()
        prune()
        cache[key]?.let { e -> mc.execute { done(Result.success(e.player)) }; return }
        AdmMod.scope.launch {
            try { PvData.warm() } catch (_: Throwable) {}
            val result = fetch(name).onSuccess { cache[key] = Entry(it) }
            mc.execute { done(result) }
        }
    }

    // Cached profiles keep their decoded items across reopens.
    fun items(profile: PvProfile): PvItems =
        cache.values.firstNotNullOfOrNull { it.items[profile] } ?: PvItems(profile.member)

    private suspend fun fetch(name: String): Result<PvPlayer> {
        val r = RequestUtils.getUuid(name)
        val id: RequestUtils.UuidData = r.getOrNull() ?: return Result.failure(PvError(uuidError(r.exceptionOrNull())))
        val url = hypixelApiUrl + "get/" + id.id
        return ApiKeys.withKey { lease ->
            fetchReader(ApiKeys.decorate(url, lease), ApiKeys.headersFor(lease)) {
                PvReader.read(JsonReader(it), id.id, id.name)
            }
        }.mapCatching { it.getOrThrow() }
            .recoverCatching { throw PvError(loadError(it)) }
    }

    internal fun uuidError(e: Throwable?): String =
        if (e == null || e is InputStreamException && e.status in listOf(204, 400, 404)) "Player not found" else "Couldn't reach Mojang"

    internal fun loadError(e: Throwable): String = when (e) {
        is PvError -> e.message ?: "Couldn't read profile"
        is InputStreamException -> "Couldn't load profile (HTTP ${e.status})"
        is IOException -> "Couldn't reach the profile API"
        else -> "Couldn't load profile"
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        cache.values.removeIf { now - it.at >= TTL }
    }
}
