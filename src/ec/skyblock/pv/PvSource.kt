package com.engineerclient.skyblock.pv

import adm.ec.AdmMod
import adm.ec.AdmMod.mc
import adm.ec.utils.network.WebUtils.InputStreamException
import adm.ec.utils.network.hypixelapi.HypixelData
import adm.ec.utils.network.hypixelapi.RequestUtils
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

object PvSource {
    private const val TTL = 10 * 60 * 1000L

    private class Entry(val player: PvPlayer) {
        val at = System.currentTimeMillis()
        val items = player.profiles.associateWith { PvItems(it.member) }
    }

    private val cache = ConcurrentHashMap<String, Entry>()
    private val inFlight = ConcurrentHashMap<String, CopyOnWriteArrayList<(Result<PvPlayer>) -> Unit>>()

    fun load(name: String, done: (Result<PvPlayer>) -> Unit) {
        val key = name.trim().lowercase()
        prune()
        cache[key]?.let { e -> mc.execute { done(Result.success(e.player)) }; return }
        val waiters = inFlight[key]
        if (waiters != null) {
            waiters.add(done)
            return
        }
        val list = CopyOnWriteArrayList<(Result<PvPlayer>) -> Unit>().apply { add(done) }
        if (inFlight.putIfAbsent(key, list) != null) {
            inFlight[key]?.add(done)
            return
        }
        AdmMod.scope.launch {
            try { PvData.warm() } catch (_: Throwable) {}
            val result = fetch(name).onSuccess {
                val entry = Entry(it)
                cache[key] = entry
                cache[it.name.lowercase()] = entry
            }
            val callbacks = inFlight.remove(key).orEmpty()
            mc.execute { for (cb in callbacks) cb(result) }
        }
    }

    // Cached profiles keep their decoded items across reopens.
    fun items(profile: PvProfile): PvItems =
        cache.values.firstNotNullOfOrNull { it.items[profile] } ?: PvItems(profile.member)

    private suspend fun fetch(name: String): Result<PvPlayer> {
        if (!HypixelData.isConfigured()) {
            return Result.failure(PvError("Profile API not set — run /adm api url <proxy> or /adm api key <key>"))
        }
        val resolved = RequestUtils.resolveUuid(name)
            .getOrElse { return Result.failure(PvError(uuidError(it))) }
        val reader = RequestUtils.fetchProfilesReader(resolved.uuid)
            .getOrElse { return Result.failure(PvError(loadError(it))) }
        return reader.use { PvReader.read(JsonReader(it), resolved.uuid, resolved.name) }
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
