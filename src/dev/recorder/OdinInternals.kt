package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.adm.events.LevelEvent
import com.adm.events.RoomEnterEvent
import com.adm.events.SecretsUpdateEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.features.Module
import com.adm.features.impl.boss.DragonCheck
import com.adm.features.impl.boss.WitherDragons
import com.adm.features.impl.boss.WitherDragonsEnum
import com.adm.features.impl.dungeon.map.DungeonMap
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.SpecialColumn
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.network.WebUtils
import com.adm.utils.skyblock.SplitsManager
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.Vec3i
import net.minecraft.world.entity.Entity
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

// Odin solver/boss state lives in private Kotlin-object fields (statics); reached by name, cached; missing (other Odin version) -> throws Unavailable.
internal object Reflect {

    class Unavailable(val owner: String, val field: String) : RuntimeException("$owner.$field", null, false, false)

    private val NONE = Any()
    private val classes = ConcurrentHashMap<String, Any>()
    private val fields = ConcurrentHashMap<String, Any>()

    fun cls(name: String): Class<*>? = classes.getOrPut(name) {
        runCatching { Class.forName(name, false, Reflect::class.java.classLoader) }.getOrNull() ?: NONE
    } as? Class<*>

    fun fieldOf(className: String, name: String): Field {
        val f = fields.getOrPut("$className#$name") {
            var k: Class<*>? = cls(className)
            var found: Field? = null
            while (k != null && found == null) {
                found = runCatching { k.getDeclaredField(name) }.getOrNull()
                k = k.superclass
            }
            found?.takeIf { runCatching { it.trySetAccessible() }.getOrDefault(false) } ?: NONE
        }
        return f as? Field ?: throw Unavailable(className, name)
    }

    fun field(className: String, name: String): Any? {
        val f = fieldOf(className, name)
        return if (Modifier.isStatic(f.modifiers)) f.get(null) else f.get(instance(className) ?: throw Unavailable(className, "INSTANCE"))
    }

    fun field(obj: Any, name: String): Any? = fieldOf(obj.javaClass.name, name).get(obj)

    fun instance(className: String): Any? = runCatching { fieldOf(className, "INSTANCE").get(null) }.getOrNull()

    fun moduleEnabled(className: String): Boolean? = (instance(className) as? Module)?.let { runCatching { it.enabled }.getOrNull() }
}

// Odin private state (solvers, bosses, blood camp, P3 helpers, splits, map-sync WS, room lib, special column, end stats, clocks) for recordings.
// Read on game thread at tick end, frozen to strings; group line emitted only on change. ticking members (Odin tick counters) written
// but excluded from change key; odin.clocks anchors them at world load + every min. Only pure public getters called.
// Missing field -> one {"k":"odin.priv","mod",..,"unavailable"} per recording, rest of group still written.
object OdinInternals {

    private const val BOSS = "com.adm.features.impl.boss."
    private const val DUNGEON = "com.adm.features.impl.dungeon."
    private const val PUZZLE = "com.adm.features.impl.dungeon.puzzlesolvers."

    internal class M(val name: String, val ticking: Boolean = false, val read: () -> Any?)

    // One line per Probe: kind, "mod":mod, members; gated on Odin module class (null = always).
    internal class Probe(val kind: String, val mod: String, val module: String?, val members: List<M>)

    private fun f(cls: String, name: String, ticking: Boolean = false) = M(name, ticking) { Reflect.field(cls, name) }

    private fun fields(cls: String, vararg names: String) = names.map { f(cls, it) }

    private val probes: List<Probe> = listOf(
        Probe("odin.solver", "QuizSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "QuizSolver", "timer", "triviaAnswers", "triviaOptions")),
        Probe("odin.solver", "BlazeSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "BlazeSolver", "blazes", "inBlazeRoom")),
        Probe("odin.solver", "BoulderSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "BoulderSolver", "boxes")),
        Probe("odin.solver", "IceFillSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "IceFillSolver", "line")),
        Probe("odin.solver", "WeirdosSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "WeirdosSolver", "correctPos", "wrongPositions")),
        Probe("odin.solver", "BeamsSolver", PUZZLE + "PuzzleSolvers", listOf(M("state") { com.adm.features.impl.dungeon.puzzlesolvers.BeamsSolver.probeState() })),
        Probe("odin.solver", "PuzzleSolvers", PUZZLE + "PuzzleSolvers", listOf(M("puzzleTimersMap") {
            (Reflect.field(PUZZLE + "PuzzleSolvers", "puzzleTimersMap") as? Map<*, *>)?.entries?.toList()?.associate { (k, t) ->
                k.toString() to t?.let { mapOf("timeEntered" to Reflect.field(it, "timeEntered"), "sentMessage" to Reflect.field(it, "sentMessage")) }
            }
        })),

        Probe("odin.boss", "Boss", null, listOf(
            M("f7Phase") { DungeonUtils.getF7Phase() },
            M("dragons") { dragons() },
            M("priorityDragon") { WitherDragons.priorityDragon?.name },
            M("currentTick", ticking = true) { WitherDragons.currentTick },
            M("dragonHealth") { DragonCheck.dragonHealthMap.entries.toList().map { (u, p) -> listOf(u.toString(), (p.first as? Entity)?.id, p.second) } },
            M("dragonsOn") { Reflect.moduleEnabled(BOSS + "WitherDragons") },
        )),
        Probe("odin.priv", "TickTimers", "com.engineerclient.dungeon.TickTimers", fields("com.engineerclient.dungeon.TickTimers", "phase", "maxorTicks", "stormTicks",
            "goldorTicks", "termStartLeft", "lightningAt", "gigaAt", "necronDpsAt", "fireFreezeTime")),
        Probe("odin.priv", "TerminalTimes", "com.engineerclient.terminals.TermTimes", fields("com.engineerclient.terminals.TermTimes", "completed", "times", "gateBlown", "sectionTimer", "phaseTimer") +
            f("com.engineerclient.terminals.TermTimes", "currentTick", ticking = true)),
        Probe("odin.priv", "Relics", "com.engineerclient.dungeon.Relics", fields("com.engineerclient.dungeon.Relics", "currentRelic", "relicPlaceTick", "p5Ticks")),
        Probe("odin.priv", "LividSolver", BOSS + "LividSolver", listOf(
            M("currentLivid") { (Reflect.field(BOSS + "LividSolver", "currentLivid") as? Enum<*>)?.name },
            M("lividEntity") { Reflect.field(BOSS + "LividSolver", "currentLivid")?.let { Reflect.field(it, "entity") } },
            f(BOSS + "LividSolver", "invulnTime"),
        )),
        Probe("odin.priv", "SpiritBear", BOSS + "SpiritBear", fields(BOSS + "SpiritBear", "timer", "kills")),
        Probe("odin.priv", "TerracottaTimer", BOSS + "TerracottaTimer", fields(BOSS + "TerracottaTimer", "terracottaSpawning")),

        // EntityData package-private.
        Probe("odin.bloodcamp", "BloodCamp", DUNGEON + "BloodCamp", fields(DUNGEON + "BloodCamp", "currentWatcherEntity", "firstSpawns", "moveTimeSeconds", "startTime") +
            f(DUNGEON + "BloodCamp", "currentTickTime", ticking = true) + M("entityDataMap") {
                (Reflect.field(DUNGEON + "BloodCamp", "entityDataMap") as? Map<*, *>)?.entries?.toList()?.map { (e, d) ->
                    linkedMapOf("eid" to (e as? Entity)?.id, "start" to d?.let { Reflect.field(it, "startVector") }, "last" to d?.let { Reflect.field(it, "lastPosition") },
                        "started" to d?.let { Reflect.field(it, "started") }, "firstSpawns" to d?.let { Reflect.field(it, "firstSpawns") },
                        "deltaHistory" to d?.let { Reflect.field(it, "deltaHistory") })
                }
            }),

        Probe("odin.p3", "ArrowAlign", "com.engineerclient.devices.Devices", fields("com.engineerclient.devices.DevArrowAlign", "recentClickTimestamps", "clicksRemaining", "currentFrameRotations", "targetSolution")),
        Probe("odin.p3", "ArrowsDevice", "com.engineerclient.devices.Devices", fields("com.engineerclient.devices.DevArrows", "markedPositions", "targetPosition", "isDeviceComplete", "optimalAimPositions")),
        // State now in TermStatus; line keeps "InactiveWaypoints" name.
        Probe("odin.p3", "InactiveWaypoints", "com.engineerclient.terminals.TermStatus", fields("com.engineerclient.terminals.TermStatus", "inactive", "section", "terminals", "levers", "device",
            "gate", "isComplete", "firstInSection", "lastCompleted")),
        Probe("odin.p3", "SimonSays", "com.engineerclient.devices.Devices", fields("com.engineerclient.devices.DevSimonSays", "clickInOrder", "clickNeeded", "startClickCounter")),
        Probe("odin.p3", "BreakerDisplay", "com.engineerclient.dungeon.Dungeonbreaker", fields("com.engineerclient.dungeon.Dungeonbreaker", "charges", "maxCharges")),

        // colorGuessForUnknown not known pure -> never called.
        Probe("odin.special", "SpecialColumn", null, listOf(
            M("openedSpecialRooms") { SpecialColumn.openedSpecialRooms.toList().map { roomName(it) } },
            M("discoveredFullSpecialColumn") { SpecialColumn.discoveredFullSpecialColumn },
            M("columnRoomCount") { SpecialColumn.columnRoomCount },
            M("discovered1x1s") { SpecialColumn.discovered1x1s },
            M("column") { SpecialColumn.column },
        )),
        Probe("room.wp", "SecretClicked", DUNGEON + "SecretClicked", fields(DUNGEON + "SecretClicked", "clickedSecretsList")),

        // Parsed after "> EXTRA STATS <"; emitted as parsed.
        Probe("odin.endstats", "ExtraStats", BOSS + "ExtraStats", fields(BOSS + "ExtraStats", "extraStats")),
    )

    private fun dragons(): List<Map<String, Any?>> = WitherDragonsEnum.entries.map {
        linkedMapOf("name" to it.name, "state" to it.state, "timeToSpawn" to it.timeToSpawn, "timesSpawned" to it.timesSpawned,
            "uuid" to it.entityUUID, "sprayed" to it.isSprayed, "spawnedTime" to it.spawnedTime)
    }

    private fun roomName(r: DungeonRoom): String = runCatching { r.name }.getOrNull() ?: "?"

    @Volatile private var sessionSeen: RecorderSession? = null
    private val unavailable = HashSet<String>()
    private var clocksDue = true
    private var lastClocksMs = 0L
    private var lastConnected: Boolean? = null
    private var lastPaul: Boolean? = null
    private val labels = HashMap<String, String>()

    private val on: Boolean get() = Rec.active && runCatching { DungeonRecorder.odinInternals }.getOrDefault(false)

    fun install() {
        on<TickEvent.End>(priority = Int.MIN_VALUE) { if (on) DevgineerClient.safely("recorder odin internals") { tick() } }
        on<LevelEvent.Load> { clocksDue = true }
        on<RoomEnterEvent>(priority = Int.MIN_VALUE) { if (on) DevgineerClient.safely("recorder odin sync room") { syncOut("room_enter", room) } }
        on<SecretsUpdateEvent>(priority = Int.MIN_VALUE) { if (on) DevgineerClient.safely("recorder odin sync secrets") { syncOut("secrets_update", room, foundSecrets) } }
        EventBus.subscribe(this)
    }

    private fun tick() {
        val s = Rec.session
        if (s !== sessionSeen) {
            // New recording: report everything afresh (Rec.changed resets too).
            sessionSeen = s
            unavailable.clear(); labels.clear()
            lastConnected = null; lastPaul = null
            clocksDue = true
            roomDb()
        }
        for (p in probes) runProbe(p)
        splits()
        roomWaypoints()
        labels()
        sync()
        val now = System.currentTimeMillis()
        if (clocksDue || now - lastClocksMs >= 60_000) { clocksDue = false; lastClocksMs = now; clocks() }
    }

    private fun runProbe(p: Probe) {
        if (p.module != null && Reflect.moduleEnabled(p.module) == false) return
        val parts = ArrayList<Part>(p.members.size)
        for (m in p.members) {
            val json = try {
                value(m.read())
            } catch (u: Reflect.Unavailable) {
                missing(p.mod, u.field); continue
            } catch (t: Throwable) {
                StringBuilder().also { PacketJson.error(it, t) }.toString()
            }
            parts += Part(m.name, json, m.ticking)
        }
        val (body, key) = compose(p.mod, parts)
        if (Rec.changed("odin.priv:${p.kind}:${p.mod}", key)) Rec.emit(p.kind, body)
    }

    private fun missing(mod: String, field: String) {
        if (unavailable.add("$mod.$field")) Rec.emit("odin.priv", "\"mod\":${RecorderFiles.q(mod)},\"unavailable\":${RecorderFiles.q(field)}")
    }

    // Current row's live time written, not a change.
    private fun splits() {
        val rows = try { SplitsManager.currentRows().toList() } catch (t: Throwable) { missing("SplitsManager", "currentRows"); return }
        val all = rows.joinToString(",", "[", "]") { "[${RecorderFiles.q(it.name)},${it.time},${it.tickTime},${it.isCurrent}]" }
        val key = rows.joinToString(",") { if (it.isCurrent) "${it.name}|cur" else "${it.name}|${it.time}|${it.tickTime}" }
        if (Rec.changed("odin.priv:splits", key)) Rec.emit("odin.splits", "\"rows\":$all,\"cols\":[\"name\",\"time\",\"tickTime\",\"current\"]")
    }

    private fun roomWaypoints() {
        val rooms = try { DungeonScan.rooms.toList() } catch (t: Throwable) { return }
        for (r in rooms) {
            val wps = try { r.waypoints.toList() } catch (t: Throwable) { continue }
            if (wps.isEmpty()) continue
            val name = roomName(r)
            val sb = StringBuilder(64 + wps.size * 48)
            sb.append("\"room\":").append(RecorderFiles.q(name)).append(",\"core\":").append(RecorderFiles.q(r.topLeft.toString())).append(",\"wps\":[")
            wps.forEachIndexed { i, w ->
                if (i > 0) sb.append(',')
                val mark = sb.length
                try {
                    sb.append("{\"pos\":"); PacketJson.write(sb, w.blockPos, 0)
                    sb.append(",\"title\":").append(RecorderFiles.q(w.title))
                    sb.append(",\"type\":").append(RecorderFiles.q(w.type?.name))
                    sb.append(",\"clicked\":").append(w.isClicked)
                    sb.append(",\"secret\":").append(runCatching<Boolean> { w.isSecret }.getOrNull()).append('}')
                } catch (t: Throwable) { sb.setLength(mark); PacketJson.error(sb, t) }
            }
            sb.append(']')
            val body = sb.toString()
            if (Rec.changed("odin.priv:wp:$name:${r.topLeft}", body)) Rec.emit("room.wp", body)
        }
    }

    private fun labels() {
        fun label(key: String, eid: Int?, extra: String = "") {
            val v = "$eid$extra"
            if (labels[key] == v) return
            labels[key] = v
            Rec.emit("label", "\"by\":\"odin\",\"label\":${RecorderFiles.q(key)},\"eid\":$eid$extra")
        }
        runCatching { label("watcher", (Reflect.field(DUNGEON + "BloodCamp", "currentWatcherEntity") as? Entity)?.id) }
        runCatching {
            val livid = Reflect.field(BOSS + "LividSolver", "currentLivid")
            label("livid", (livid?.let { Reflect.field(it, "entity") } as? Entity)?.id, ",\"livid\":${RecorderFiles.q((livid as? Enum<*>)?.name)}")
        }
        runCatching {
            val health = DragonCheck.dragonHealthMap
            for (d in WitherDragonsEnum.entries) {
                val uuid: UUID? = d.entityUUID
                val eid = uuid?.let { (health[it]?.first as? Entity)?.id }
                label("dragon:${d.name}", eid, ",\"uuid\":${RecorderFiles.q(uuid?.toString())}")
            }
        }
    }

    // Re-wraps if Odin replaces handler; also emits connection + Paul flips.
    private fun sync() {
        val socket = try { DungeonMap.syncSocket } catch (t: Throwable) { missing("DungeonMap", "syncSocket"); return }
        try {
            val cur = Reflect.field(socket, "onMessageFunc")
            if (cur !is SyncTap) {
                @Suppress("UNCHECKED_CAST")
                socket.onMessage(SyncTap(cur as? Function1<String, Unit>))
            }
        } catch (u: Reflect.Unavailable) { missing("WebSocketConnection", u.field) }
        val c = runCatching { socket.connected }.getOrNull()
        if (c != null && c != lastConnected) { lastConnected = c; Rec.emit("odin.sync.state", "\"connected\":$c") }
        // Real mayor Paul, not Clear Info's Paul Score override.
        val paul = com.engineerclient.lcm.PaulScore.real()
        if (paul != null && paul != lastPaul) { lastPaul = paul; Rec.emit("odin.paul", "\"paul\":$paul") }
    }

    // Runs on WS thread -> only queues the string; Odin's handler called outside guard, unchanged.
    private class SyncTap(val inner: Function1<String, Unit>?) : (String) -> Unit {
        override fun invoke(msg: String) {
            try {
                if (on) Rec.emit("odin.sync", "\"dir\":\"in\",\"msg\":${RecorderFiles.q(msg)}")
            } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder odin sync failed", t) }
            inner?.invoke(msg)
        }
    }

    private fun syncOut(ev: String, room: DungeonRoom?, found: Int? = null) {
        val json = room?.let { runCatching { WebUtils.gson.toJson(it) }.getOrElse { t -> "!" + t } }
        val connected = runCatching { DungeonMap.syncSocket.connected }.getOrNull()
        Rec.emit("odin.sync", "\"dir\":\"out\",\"ev\":${RecorderFiles.q(ev)},\"connected\":$connected" +
            (found?.let { ",\"found\":$it" } ?: "") + ",\"room\":${room?.let { RecorderFiles.q(roomName(it)) } ?: "null"},\"msg\":${RecorderFiles.q(json)}")
    }

    // Once per recording: sha1/bytes/count of bundled rooms.json (hashed off game thread) + learned cores.
    private fun roomDb() {
        val cores = runCatching { DungeonScan.roomCores.size }.getOrNull()
        val session = Rec.session ?: return
        Thread({
            DevgineerClient.safely("recorder odin roomdb") {
                val path = net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("engineerclient").flatMap { it.findPath("assets/engineerclient/rooms.json") }.orElse(null)
                val bytes = path?.let { runCatching { java.nio.file.Files.readAllBytes(it) }.getOrNull() }
                val count = bytes?.let { runCatching { com.google.gson.JsonParser.parseString(String(it, Charsets.UTF_8)).let { j -> if (j.isJsonArray) j.asJsonArray.size() else if (j.isJsonObject) j.asJsonObject.size() else null } }.getOrNull() }
                if (Rec.session === session) Rec.emit("odin.roomdb", "\"sha1\":${RecorderFiles.q(bytes?.let { sha1(it) })},\"bytes\":${bytes?.size},\"count\":$count,\"cores\":$cores")
            }
        }, "dc-recorder-roomdb").apply { isDaemon = true }.start()
    }

    private fun clocks() {
        fun r(read: () -> Any?): String = try { value(read()) } catch (t: Throwable) { "null" }
        Rec.emit("odin.clocks", "\"splits\":${r { Reflect.field("com.adm.utils.skyblock.SplitsManager", "tickCounter") }}" +
            ",\"terminalTimes\":${r { Reflect.field("com.engineerclient.terminals.TermTimes", "currentTick") }}" +
            ",\"witherDragons\":${r { WitherDragons.currentTick }}" +
            ",\"bloodCamp\":${r { Reflect.field(DUNGEON + "BloodCamp", "currentTickTime") }}")
    }

    internal data class Part(val name: String, val json: String, val ticking: Boolean)

    internal fun compose(mod: String, parts: List<Part>): Pair<String, String> {
        val body = StringBuilder(64).append("\"mod\":").append(RecorderFiles.q(mod))
        val key = StringBuilder(64)
        for (p in parts) {
            body.append(',').append(RecorderFiles.q(p.name)).append(':').append(p.json)
            if (!p.ticking) key.append(p.name).append('=').append(p.json).append(';')
        }
        return body.toString() to key.toString()
    }

    // Entities -> {"eid":id} (position would change every tick); collections copied; Pair/Triple -> arrays; rest PacketJson.write.
    internal fun value(v: Any?): String = StringBuilder().also { value(it, v, 0) }.toString()

    private fun value(sb: StringBuilder, v: Any?, depth: Int) {
        if (depth > 12) { PacketJson.write(sb, v, depth); return }
        when (v) {
            null -> sb.append("null")
            is Entity -> sb.append("{\"eid\":").append(v.id).append('}')
            is Map<*, *> -> {
                val entries = v.entries.toList()
                sb.append('{')
                entries.forEachIndexed { i, (k, x) -> if (i > 0) sb.append(','); PacketJson.str(sb, key(k)); sb.append(':'); element(sb, x, depth + 1) }
                sb.append('}')
            }
            is Iterable<*> -> list(sb, v.toList(), depth)
            is Array<*> -> list(sb, v.toList(), depth)
            is Pair<*, *> -> list(sb, listOf(v.first, v.second), depth)
            is Triple<*, *, *> -> list(sb, listOf(v.first, v.second, v.third), depth)
            else -> PacketJson.write(sb, v, depth)
        }
    }

    private fun list(sb: StringBuilder, items: List<*>, depth: Int) {
        sb.append('[')
        items.forEachIndexed { i, x -> if (i > 0) sb.append(','); element(sb, x, depth + 1) }
        sb.append(']')
    }

    private fun element(sb: StringBuilder, v: Any?, depth: Int) {
        val mark = sb.length
        try { value(sb, v, depth) } catch (t: Throwable) { sb.setLength(mark); PacketJson.error(sb, t) }
    }

    // Map key: entity id, "x,y,z" for BlockPos, enum name.
    internal fun key(k: Any?): String = when (k) {
        null -> "null"
        is Entity -> k.id.toString()
        is Vec3i -> "${k.x},${k.y},${k.z}"
        is Enum<*> -> k.name
        else -> k.toString()
    }

    internal fun sha1(b: ByteArray): String = java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(b))
}
