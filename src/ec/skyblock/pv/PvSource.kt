package com.engineerclient.skyblock.pv

import adm.ec.AdmMod
import adm.ec.AdmMod.mc
import adm.ec.features.impl.render.ClickGUIModule.hypixelApiUrl
import adm.ec.utils.network.WebUtils.InputStreamException
import adm.ec.utils.network.WebUtils.fetchJson
import adm.ec.utils.network.WebUtils.fetchReader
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
        val uuidRes = fetchJson("https://api.mojang.com/users/profiles/minecraft/$name")
        val obj = uuidRes.getOrNull()?.takeIf { it.isJsonObject }?.asJsonObject
            ?: return Result.failure(PvError(uuidError(uuidRes.exceptionOrNull())))
        val id = obj.get("id")?.asString ?: return Result.failure(PvError("Player not found"))
        val resolvedName = obj.get("name")?.asString ?: name
        val reader = fetchReader(hypixelApiUrl + "get/" + id)
            .getOrElse { return Result.failure(PvError(loadError(it))) }
        return reader.use { PvReader.read(JsonReader(it), id, resolvedName) }
            .recoverCatching { throw PvError(loadError(it)) }
    }

    internal fun uuidError(e: Throwable?): String =
        if (e == null || e is InputStreamException && e.statusCode in listOf(204, 400, 404)) "Player not found" else "Couldn't reach Mojang"

    internal fun loadError(e: Throwable): String = when (e) {
        is PvError -> e.message ?: "Couldn't read profile"
        is InputStreamException -> "Couldn't load profile (HTTP ${e.statusCode})"
        is IOException -> "Couldn't reach the profile API"
        else -> "Couldn't load profile"
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        cache.values.removeIf { now - it.at >= TTL }
    }
}
