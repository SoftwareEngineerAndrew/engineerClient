package com.engineerclient.party

import com.engineerclient.EngineerClient
import com.engineerclient.terminals.TerminalTypes
import com.google.gson.*
import net.fabricmc.loader.api.FabricLoader
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

object PartySkill {
    private val file by lazy { FabricLoader.getInstance().configDir.resolve("engineerclient/party-skill.json") }
    @Volatile private var table: JsonObject? = null
    private var readAt = -1L
    private var checkedAt = 0L
    private val loading = AtomicBoolean(false)

    fun solveMs(name: String, type: TerminalTypes): Double? = own(name, "t", type) ?: everyone("types", type)
    fun firstMs(name: String, type: TerminalTypes): Double? = own(name, "f", type) ?: everyone("first", type)?.times(speed(name, type))
    fun clickMs(name: String, type: TerminalTypes): Double? = own(name, "c", type) ?: everyone("click", type)?.times(speed(name, type))
    fun pressMs(name: String): Double? = median(player(name)?.getAsJsonArray("press")) ?: median(load()?.getAsJsonArray("press"), 1)

    private fun speed(name: String, type: TerminalTypes): Double {
        val mine = own(name, "t", type) ?: return 1.0
        val all = everyone("types", type) ?: return 1.0
        return (mine / all).coerceIn(0.5, 2.0)
    }

    private fun player(name: String) = load()?.getAsJsonObject("players")?.getAsJsonObject(name.lowercase())
    private fun own(name: String, field: String, type: TerminalTypes) = median(player(name)?.getAsJsonObject(field)?.getAsJsonArray(type.name))
    private fun everyone(field: String, type: TerminalTypes) = median(load()?.getAsJsonObject(field)?.getAsJsonArray(type.name), 1)
    private fun median(a: JsonArray?, min: Int = 3) = a?.takeIf { it.size() >= 2 && !it[0].isJsonNull && it[1].asInt >= min }?.get(0)?.asDouble?.takeIf { it > 0 }

    private fun load(): JsonObject? {
        val now = System.currentTimeMillis()
        if (now - checkedAt >= 5000L && loading.compareAndSet(false, true)) {
            checkedAt = now
            CompletableFuture.runAsync {
                try {
                    EngineerClient.safely("party skill") {
                        val at = if (Files.exists(file)) Files.getLastModifiedTime(file).toMillis() else 0L
                        if (at != readAt) {
                            readAt = at
                            val parsed = if (at == 0L) null else JsonParser.parseString(Files.readString(file)).asJsonObject.takeIf { it["format"]?.asInt == 1 }
                            table = parsed
                            if (parsed != null) EngineerClient.logger.info("[ec] party skill: ${parsed.getAsJsonObject("players")?.size() ?: 0} players from ${parsed["runs"]} runs")
                        }
                    }
                } finally { loading.set(false) }
            }
        }
        return table
    }
}
