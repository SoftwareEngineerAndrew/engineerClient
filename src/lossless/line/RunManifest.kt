package adm.line

import com.google.gson.GsonBuilder
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

// Zero-overhead per-dungeon-run metadata collector that writes <base>.manifest.json beside <base>.admp.xz (or .admlog) on Log.end().
object RunManifest {
    private val GSON = GsonBuilder().setPrettyPrinting().serializeNulls().create()
    private val FLOOR_RE = Regex("""The\s+Catacombs\s*\(([EFM]\d*)\)""", RegexOption.IGNORE_CASE)
    private val TAB_PARTY_RE = Regex(
        """^\[\d+]\s+(?:\[[^\]]+]\s+)?([A-Za-z0-9_]{1,16})(?:\s+[^(]+)?\s+\((Healer|Mage|Berserk|Archer|Tank|DEAD|EMPTY)(?:\s+([IVXLCDM]+|\d+))?\)$"""
    )

    data class PartyMember(
        val uuid: String?,
        val username: String,
        val dungeon_class: String?,
        val class_level: Int?,
    )

    data class CompleteInfo(
        val reached_mort: Boolean,
        val reached_maxor: Boolean,
        val reached_necron_defeat: Boolean,
        val necron_defeat_tick: Int?,
    )

    data class RttStats(
        val count: Int,
        val p10: Int?,
        val p50: Int?,
        val p90: Int?,
    )

    data class ClientEnv(
        val mouse_sensitivity: Double,
        val raw_mouse_input: Boolean?,
        val fov: Int,
        val gui_scale: Int,
        val fps_cap: Int,
    )

    data class ModInfo(
        val id: String,
        val version: String,
    )

    data class Payload(
        val format_version: Int,
        val mc_version: String,
        val protocol_version: Int,
        val server_address: String?,
        val hypixel_instance_id: String?,
        val start_utc_ms: Long,
        val end_utc_ms: Long,
        val floor: String?,
        val party_roster: List<PartyMember>,
        val party_size: Int,
        val is_solo: Boolean,
        val complete: CompleteInfo,
        val client_ticks: Int,
        val server_ticks: Int,
        val rtt_ms: RttStats,
        val client_env: ClientEnv?,
        val installed_mods: List<ModInfo>?,
        val raw_bytes: Long,
        val packed_bytes: Long?,
        val sha256: String,
        val raw_sha256: String? = null,
        val compression: String? = null,
    )

    private class RosterEntry(
        val username: String,
        var dungeonClass: String? = null,
        var classLevel: Int? = null,
    )

    var active = false
        private set

    private var instanceId: String? = null
    private var serverAddress: String? = null
    private var baseTick = 0
    private var startUtcMs = 0L
    private var floor: String? = null
    private val roster = LinkedHashMap<String, RosterEntry>()
    // Session-level cache of real player usernames -> UUIDs (populated from ADD_PLAYER even before Rooms.on).
    private val recentUuids = HashMap<String, UUID>()
    private var reachedMort = false
    private var reachedMaxor = false
    private var reachedNecronDefeat = false
    private var necronDefeatTick: Int? = null
    private var clientTicks = 0
    private var serverTicks = 0
    private var rttSamples = IntArray(256)
    private var rttCount = 0

    fun reset() {
        active = false
        instanceId = null
        serverAddress = null
        baseTick = 0
        startUtcMs = 0L
        floor = null
        roster.clear()
        reachedMort = false
        reachedMaxor = false
        reachedNecronDefeat = false
        necronDefeatTick = null
        clientTicks = 0
        serverTicks = 0
        rttCount = 0
    }

    fun clearSessionCache() {
        recentUuids.clear()
    }

    fun begin(server: String, tick: Int, startMs: Long) {
        reset()
        active = true
        instanceId = server
        serverAddress = if (Encoder.live) {
            if (Encoder.async) Encoder.liveServerIp else Encoder.mc.currentServer?.ip
        } else "hypixel.net"
        baseTick = tick
        startUtcMs = startMs
    }

    fun recordClientTick() {
        if (active) clientTicks++
    }

    fun recordServerTick() {
        if (active) serverTicks++
    }

    fun recordRtt(ms: Int) {
        if (!active) return
        if (rttCount == rttSamples.size) rttSamples = rttSamples.copyOf(rttSamples.size * 2)
        rttSamples[rttCount++] = ms
    }

    fun onTeam(p: ClientboundSetPlayerTeamPacket) {
        if (!active || floor != null) return
        val par = p.getParameters().orElse(null) ?: return
        val combined = stripFormatting(par.playerPrefix().string + par.playerSuffix().string)
        val m = FLOOR_RE.find(combined) ?: return
        floor = m.groupValues[1].uppercase()
    }

    fun onChat(tick: Int, content: Component) {
        if (!active) return
        val raw = content.string
        if (raw.isEmpty()) return
        val text = stripFormatting(raw).trim()
        if (!reachedMort && text.startsWith("[NPC] Mort:")) {
            reachedMort = true
        }
        if (!reachedMaxor && text.startsWith("[BOSS] Maxor:")) {
            reachedMaxor = true
        }
        if (!reachedNecronDefeat && (
                (text.contains("Defeated ") && text.contains("Necron")) ||
                    text.startsWith("[BOSS] Necron: All this, for nothing")
                )
        ) {
            reachedNecronDefeat = true
            necronDefeatTick = (tick - baseTick).coerceAtLeast(0)
        }
    }

    fun onPlayerInfo(p: ClientboundPlayerInfoUpdatePacket) {
        val actions = p.actions()
        val hasAdd = actions.contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)
        val hasDisp = active && Rooms.on && actions.contains(ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME)
        if (!hasAdd && !hasDisp) return
        for (e in p.entries()) {
            if (hasAdd) {
                val g = e.profile()
                if (g != null) {
                    val name = g.name()
                    if (name.isNotEmpty() && name[0] != '!') {
                        val key = name.lowercase()
                        val id = g.id()
                        val existing = recentUuids[key]
                        if (existing == null || id.version() == 4) {
                            if (recentUuids.size >= 512 && existing == null) recentUuids.clear()
                            recentUuids[key] = id
                        }
                    }
                }
            }
            if (hasDisp) {
                val disp = e.displayName() ?: continue
                parseTabDisplay(disp.string)
            }
        }
    }

    internal fun parseTabDisplay(raw: String) {
        if (raw.isEmpty() || '(' !in raw || '[' !in raw) return
        val clean = stripFormatting(raw).trim()
        val m = TAB_PARTY_RE.matchEntire(clean) ?: return
        val username = m.groupValues[1]
        val cls = m.groupValues[2]
        val lvlStr = m.groupValues[3]
        val key = username.lowercase()
        val entry = roster.getOrPut(key) { RosterEntry(username) }
        if (cls != "DEAD" && cls != "EMPTY") {
            entry.dungeonClass = cls
            entry.classLevel = if (lvlStr.isNotEmpty()) parseRomanOrInt(lvlStr) else null
        }
    }

    private val cachedInstalledMods: List<ModInfo>? by lazy {
        runCatching {
            FabricLoader.getInstance().allMods
                .map { ModInfo(it.metadata.id, it.metadata.version.friendlyString) }
                .sortedBy { it.id }
        }.getOrNull()
    }

    fun snapshotAndReset(): Payload? {
        if (!active) return null
        val endMs = System.currentTimeMillis()
        if (Encoder.live) {
            if (Encoder.async) {
                val n = Encoder.livePlayerName
                val u = Encoder.livePlayerUuid
                if (n != null && u != null) recentUuids.putIfAbsent(n.lowercase(), u)
            } else {
                val livePlayer = runCatching { Encoder.mc.player }.getOrNull()
                if (livePlayer != null) {
                    val gp = livePlayer.gameProfile
                    recentUuids.putIfAbsent(gp.name().lowercase(), gp.id())
                }
            }
        }
        val members = roster.entries.map { (key, e) ->
            PartyMember(
                uuid = recentUuids[key]?.toString(),
                username = e.username,
                dungeon_class = e.dungeonClass,
                class_level = e.classLevel,
            )
        }
        val rtt = if (rttCount == 0) {
            RttStats(0, null, null, null)
        } else {
            val sorted = rttSamples.copyOf(rttCount)
            sorted.sort()
            RttStats(
                count = rttCount,
                p10 = percentile(sorted, 10),
                p50 = percentile(sorted, 50),
                p90 = percentile(sorted, 90),
            )
        }
        val clientEnv = if (Encoder.live) {
            if (Encoder.async) Encoder.liveClientEnv else collectClientEnvNow()
        } else null
        val installedMods = if (Encoder.live) cachedInstalledMods else null
        val payload = Payload(
            format_version = Log.VERSION,
            mc_version = SharedConstants.getCurrentVersion().name(),
            protocol_version = SharedConstants.getProtocolVersion(),
            server_address = serverAddress,
            hypixel_instance_id = instanceId,
            start_utc_ms = startUtcMs,
            end_utc_ms = endMs,
            floor = floor,
            party_roster = members,
            party_size = members.size,
            is_solo = members.size <= 1,
            complete = CompleteInfo(
                reached_mort = reachedMort,
                reached_maxor = reachedMaxor,
                reached_necron_defeat = reachedNecronDefeat,
                necron_defeat_tick = necronDefeatTick,
            ),
            client_ticks = clientTicks,
            server_ticks = serverTicks,
            rtt_ms = rtt,
            client_env = clientEnv,
            installed_mods = installedMods,
            raw_bytes = 0L,
            packed_bytes = null,
            sha256 = "",
            raw_sha256 = null,
            compression = null,
        )
        reset()
        return payload
    }

    fun writeAtomic(
        manifestPath: Path,
        snapshot: Payload,
        rawBytes: Long,
        rawSha256: String,
        packedBytes: Long?,
        sha256: String,
        compression: String?,
    ) {
        val finalPayload = snapshot.copy(
            raw_bytes = rawBytes,
            packed_bytes = packedBytes,
            sha256 = sha256,
            raw_sha256 = rawSha256,
            compression = compression,
        )
        val tmpPath = manifestPath.resolveSibling(manifestPath.fileName.toString() + ".tmp")
        Files.writeString(tmpPath, GSON.toJson(finalPayload) + "\n")
        Log.atomicMove(tmpPath, manifestPath)
    }

    fun finishAndWrite(admlogPath: Path, rawBytes: Long, sha256Hex: String) {
        val snap = snapshotAndReset() ?: return
        val fileName = admlogPath.fileName.toString()
        val manifestName = if (fileName.endsWith(".admlog")) {
            fileName.removeSuffix(".admlog") + ".manifest.json"
        } else {
            "$fileName.manifest.json"
        }
        val manifestPath = admlogPath.resolveSibling(manifestName)
        try {
            writeAtomic(
                manifestPath = manifestPath,
                snapshot = snap,
                rawBytes = rawBytes,
                rawSha256 = sha256Hex,
                packedBytes = null,
                sha256 = sha256Hex,
                compression = null,
            )
        } catch (_: Throwable) {}
    }

    internal fun collectClientEnvNow(): ClientEnv? = runCatching {
        val opts = Encoder.mc.options
        val rawMouse = runCatching {
            opts.javaClass.getMethod("rawMouseInput").invoke(opts)?.let { opt ->
                opt.javaClass.getMethod("get").invoke(opt) as? Boolean
            }
        }.getOrNull()
        ClientEnv(
            mouse_sensitivity = opts.sensitivity().get(),
            raw_mouse_input = rawMouse,
            fov = opts.fov().get(),
            gui_scale = opts.guiScale().get(),
            fps_cap = opts.framerateLimit().get(),
        )
    }.getOrNull()

    private fun percentile(sorted: IntArray, p: Int): Int {
        val idx = ((p * (sorted.size - 1) + 50) / 100).coerceIn(0, sorted.size - 1)
        return sorted[idx]
    }

    private fun stripFormatting(s: String): String {
        if ('§' !in s) return s
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '§' && i + 1 < s.length) i += 2
            else { sb.append(s[i]); i++ }
        }
        return sb.toString()
    }

    internal fun parseRomanOrInt(s: String): Int? {
        s.toIntOrNull()?.let { return it }
        var total = 0
        var prev = 0
        for (i in s.length - 1 downTo 0) {
            val v = when (s[i]) {
                'I', 'i' -> 1
                'V', 'v' -> 5
                'X', 'x' -> 10
                'L', 'l' -> 50
                'C', 'c' -> 100
                'D', 'd' -> 500
                'M', 'm' -> 1000
                else -> return null
            }
            if (v < prev) total -= v else { total += v; prev = v }
        }
        return if (total > 0) total else null
    }
}
