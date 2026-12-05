package com.engineerclient.party

import com.engineerclient.EngineerClient
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.engineerclient.terminals.TerminalTypes
import net.fabricmc.loader.api.FabricLoader
import java.nio.file.Files

// config/engineerclient/party-skill.json (tools/partyskill/build.py over ADR runs): per term type open->done ("t"),
// first click ("f"), click gap ("c"); SS first start->done + press gap ("press"). arrays = [median ms, count].
// own median if >= MIN_RUNS, else everyone's scaled by player speed on that type when known. reread on file change
object PartySkill {
    private const val MIN_RUNS = 3
    private val file by lazy { FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("party-skill.json") }
    @Volatile private var table: JsonObject? = null
    private var readAt = -1L
    // file mtime checked at most every CHECK_MS
    private var checkedAt = 0L
    private const val CHECK_MS = 5000L

    fun solveMs(name: String, type: TerminalTypes): Double? = own(name, "t", type) ?: everyone("types", type)

    fun firstMs(name: String, type: TerminalTypes): Double? = own(name, "f", type) ?: everyone("first", type)?.times(speed(name, type))

    fun clickMs(name: String, type: TerminalTypes): Double? = own(name, "c", type) ?: everyone("click", type)?.times(speed(name, type))

    fun pressMs(name: String): Double? = median(player(name)?.getAsJsonArray("press")) ?: median(load()?.getAsJsonArray("press"), 1)

    private fun speed(name: String, type: TerminalTypes): Double {
        val mine = own(name, "t", type) ?: return 1.0
        val all = everyone("types", type) ?: return 1.0
        return (mine / all).coerceIn(0.5, 2.0)
    }

    private fun player(name: String): JsonObject? = load()?.getAsJsonObject("players")?.getAsJsonObject(name.lowercase())
    private fun own(name: String, field: String, type: TerminalTypes) = median(player(name)?.getAsJsonObject(field)?.getAsJsonArray(type.name))
    private fun everyone(field: String, type: TerminalTypes) = median(load()?.getAsJsonObject(field)?.getAsJsonArray(type.name), 1)

    private fun median(a: JsonArray?, min: Int = MIN_RUNS): Double? {
        if (a == null || a.size() < 2 || a[0].isJsonNull || a[1].asInt < min) return null
        return a[0].asDouble.takeIf { it > 0 }
    }

    private fun load(): JsonObject? {
        val now = System.currentTimeMillis()
        if (now - checkedAt < CHECK_MS) return table
        checkedAt = now
        EngineerClient.safely("party skill") {
            val at = if (Files.exists(file)) Files.getLastModifiedTime(file).toMillis() else 0L
            if (at != readAt) {
                readAt = at
                table = if (at == 0L) null else JsonParser.parseString(Files.readString(file)).asJsonObject.takeIf { it["format"]?.asInt == 1 }
                if (table != null) EngineerClient.logger.info("[ec] party skill: ${table!!.getAsJsonObject("players")?.size() ?: 0} players from ${table!!["runs"]} runs")
            }
        }
        return table
    }
}
