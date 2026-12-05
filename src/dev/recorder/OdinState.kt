package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.adm.clickgui.settings.Setting
import com.adm.clickgui.settings.RenderableSetting
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.LevelEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.ModuleManager
import com.adm.features.impl.dungeon.LeapMenu
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.WorldScan
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.ServerUtils
import com.adm.utils.skyblock.ActionBarListener
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.PartyUtils
import com.adm.utils.skyblock.dungeon.Blessing
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonPlayer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.terminals.TerminalUtils
import com.engineerclient.terminals.TerminalHandler
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket

// recorder state lines = Odin's dungeon view (score inputs, team + map pos, room grid/identity, doors, puzzles, open term,
// actionbar stats, location, party, modules+settings ours & Odin's). polled TickEvent.End, written only on change (Rec.changed).
// values copied to strings here; no Odin object reaches writer thread / PacketJson. tab parse (DungeonListener prio 0) runs on
// netty thread -> dungeon/team/puzzle snapshotted there at prio -1000 ("thr":"net").
// READ-ONLY: never call updateScore, inferLayout*, get1x1Rotation, updateViewableDoors, initClient, recordRoomCore, SpecialColumn*,
// getDungeonTeammates(ArrayList, List)
object OdinState {

    // Odin doesn't count per-player deaths from chat
    internal val GHOST = Regex("""☠ (\w{1,16}) .* and became a ghost\.""")
    private val COLOR = Regex("§.")
    // StringSetting names that may hold secrets; values never written
    internal val SECRET_NAME = Regex("key|token|webhook|url", RegexOption.IGNORE_CASE)

    private val deaths = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private val lastDead = HashMap<String, Boolean>()
    // identity hashes written last tick -> vanished room gets "gone" line
    private val lastRooms = HashSet<Int>()
    private var lastRoomsSnapshotMs = 0L
    private var termOpen = false

    // keyframe id while writing one: every line written regardless of change, tagged "kf"
    @Volatile private var forcing = 0L

    fun install() {
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder odin state") { tick() } }
        on<LevelEvent.Load> { deaths.clear(); lastDead.clear(); lastRooms.clear(); termOpen = false; entityParts.clear(); RoomKeys.reset() }

        // right after Odin tab-list parse (prio 0), netty thread
        onReceive<ClientboundPlayerInfoUpdatePacket>(priority = -1000) { if (Rec.active) DevgineerClient.safely("recorder odin net") { netSnapshot("player_info") } }
        onReceive<ClientboundSetPlayerTeamPacket>(priority = -1000) { if (Rec.active) DevgineerClient.safely("recorder odin net") { netSnapshot("team") } }

        // last -> sees cancels from all earlier listeners
        on<MessageEvent.Chat>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder odin chat") { chat(message, component, isCancelled) } }
        on<MessageEvent.Overlay>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder odin overlay") { overlay(message, component, isCancelled) } }

        Rec.onKeyframe("odin") { keyframe() }
        EventBus.subscribe(this)
    }

    private fun tick() {
        val now = System.currentTimeMillis()
        put("odin.dungeon", dungeon(), "tick")
        put("team", team(), "tick")
        deathTransitions()
        roomLines()
        put("doors", doors(), null)
        put("where", where(), null)
        term()
        put("sb", sb(), null)
        put("loc", loc(), null)
        if (Rec.tick % 20 == 0) put("modules", modules(), null)
        if (now - lastRoomsSnapshotMs >= 5 * 60_000) { lastRoomsSnapshotMs = now; Rec.emit("rooms", rooms()) }
    }

    private fun keyframe() {
        forcing = Rec.keyframeId
        try {
            put("odin.dungeon", dungeon(), "keyframe")
            put("team", team(), "keyframe")
            put("puzzles", puzzles(), "keyframe")
            roomLines()
            lastRoomsSnapshotMs = System.currentTimeMillis()
            Rec.emit("rooms", rooms() + kf())
            put("doors", doors(), null)
            put("where", where(), null)
            term()
            put("sb", sb(), null)
            put("loc", loc(), null)
            put("modules", modules(), null)
        } finally { forcing = 0L }
    }

    private fun netSnapshot(cause: String) {
        put("odin.dungeon", dungeon(), cause)
        put("team", team(), cause)
        put("puzzles", puzzles(), cause)
    }

    // writes on diff vs last of kind (or keyframe). cause/thread appended after compare -> same state from tick + netty written once
    private fun put(kind: String, state: String, cause: String?) {
        val changed = Rec.changed("odin:$kind", state)
        if (!changed && kfNow() == 0L) return
        val sb = StringBuilder(state.length + 48).append(state)
        if (cause != null) { sb.append(",\"cause\":"); PacketJson.str(sb, cause) }
        sb.append(",\"thr\":\"").append(thr()).append('"')
        sb.append(kf())
        Rec.emit(kind, sb.toString())
    }

    // game thread only; netty snapshots never part of keyframe
    private fun kfNow(): Long = if (forcing != 0L && Thread.currentThread() === Rec.gameThread) forcing else 0L

    private fun kf() = kfNow().let { if (it != 0L) ",\"kf\":$it" else "" }

    internal fun thr(): String = if (Thread.currentThread() === Rec.gameThread) "main" else "net"

    private fun dungeon(): String {
        val j = OdinJs(640)
        j.safe("floor") { OdinJs.str(it, DungeonListener.floor?.name) }
        j.safe("inDungeons") { it.append(DungeonUtils.inDungeons) }
        j.safe("inBoss") { it.append(DungeonListener.inBoss) }
        j.safe("inClear") { it.append(DungeonUtils.inClear) }
        // real mayor Paul (Odin field), not Clear Info Paul Score override; override -> togglePaul
        j.safe("paul") { it.append(com.engineerclient.lcm.PaulScore.real()?.toString() ?: "null") }
        j.safe("togglePaul") { OdinJs.str(it, com.engineerclient.lcm.PaulScore.label()) }
        j.safe("f7Phase") { OdinJs.str(it, DungeonUtils.getF7Phase().name) }
        // Odin replaces (not mutates) per update: read once
        j.safe("stats") { out ->
            val st = DungeonListener.dungeonStats
            val o = OdinJs(400)
            o.n("secretsFound", st.secretsFound).n("secretsPercent", st.secretsPercent).n("knownSecrets", st.knownSecrets)
                .n("crypts", st.crypts).n("openedRooms", st.openedRooms).n("completedRooms", st.completedRooms)
                .n("deaths", st.deaths).n("percentCleared", st.percentCleared).s("elapsed", st.elapsedTime)
                .b("mimic", st.mimicKilled).b("prince", st.princeKilled).b("bat", com.engineerclient.CoreCompat.batsKilled(st) > 0).n("batKills", com.engineerclient.CoreCompat.batsKilled(st))
                .s("doorOpener", st.doorOpener).b("bloodDone", st.bloodDone).n("puzzleCount", st.puzzleCount)
            out.append('{').append(o.sb).append('}')
        }
        j.safe("totalSecrets") { it.append(DungeonUtils.totalSecrets) }
        j.safe("totalRooms") { it.append(DungeonUtils.totalRooms) }
        j.safe("neededSecrets") { it.append(com.engineerclient.CoreCompat.neededSecretsAmount()) }
        j.safe("bonus") { it.append(com.engineerclient.CoreCompat.bonusScore()) }
        j.safe("score") { it.append(com.engineerclient.CoreCompat.score()) }
        return j.toString()
    }

    private fun teammates(): List<DungeonPlayer> = DungeonUtils.dungeonTeammates.toList()

    private fun team(): String {
        val j = OdinJs(1024)
        j.arr("players", teammates()) { out, p -> player(out, p) }
        j.arr("leap", DungeonUtils.leapTeammates.toList()) { out, p -> OdinJs.str(out, p.name) }
        j.safe("leapType") { it.append(LeapMenu.type) }
        j.arr("customOrder", DungeonUtils.customLeapOrder.toList()) { out, s -> OdinJs.str(out, s) }
        return j.toString()
    }

    // teammate entity members (eid, loaded, pos) from game thread (owns entities); netty snapshots reuse, never read live entity
    private val entityParts = java.util.concurrent.ConcurrentHashMap<String, String>()
    private const val NO_ENTITY = "\"eid\":null,\"loaded\":false,\"pos\":null"

    // one pos read -> x/y/z consistent
    private fun entityPart(p: DungeonPlayer): String {
        if (!DevgineerClient.mc.isSameThread) return entityParts[p.name] ?: NO_ENTITY
        val part = try {
            val e = p.entity
            if (e == null) NO_ENTITY else {
                val v = e.position()
                val sb = StringBuilder(96).append("\"eid\":").append(e.id).append(",\"loaded\":").append(!e.isRemoved).append(",\"pos\":")
                OdinJs.nums(sb, v.x, v.y, v.z)
                sb.toString()
            }
        } catch (t: Throwable) {
            val sb = StringBuilder("\"eid\":null,\"loaded\":null,\"pos\":"); PacketJson.error(sb, t); sb.toString()
        }
        entityParts[p.name] = part
        return part
    }

    private fun player(out: StringBuilder, p: DungeonPlayer) {
        val o = OdinJs(256)
        o.s("name", p.name)
        o.safe("clazz") { OdinJs.str(it, p.clazz.name) }
        o.n("clazzLvl", p.clazzLvl)
        o.b("isDead", p.isDead)
        o.n("deathsOdin", p.deaths)
        o.n("deaths", deaths[p.name] ?: 0)
        o.sb.append(',').append(entityPart(p))
        o.safe("map") { val m = p.mapPos; OdinJs.nums(it, m.x, m.z) }
        o.safe("mapWorld") {
            val m = p.mapPos
            OdinJs.nums(it, mapToWorld(m.x, DungeonScan.startX, DungeonScan.roomGap), mapToWorld(m.z, DungeonScan.startY, DungeonScan.roomGap))
        }
        o.n("yaw", p.yaw)
        out.append('{').append(o.sb).append('}')
    }

    // map px -> world block: 128px span centred on 0, 2px/map unit; start = grid corner (map units); roomGap = room+connector = 32 blocks
    internal fun mapToWorld(map: Int, start: Int, roomGap: Int): Double = ((map + 128) / 2.0 - start) * 32.0 / roomGap - 200

    // isDead true = death, false = revive (game thread, Odin tab list)
    private fun deathTransitions() {
        val seen = HashSet<String>()
        for (p in teammates()) {
            seen += p.name
            val was = lastDead.put(p.name, p.isDead)
            if (was == null || was == p.isDead) continue
            val j = OdinJs().s("name", p.name).s("src", "tab").n("deaths", deaths[p.name] ?: 0)
            j.safe("clazz") { OdinJs.str(it, p.clazz.name) }
            Rec.emit(if (p.isDead) "death" else "revive", j.toString())
        }
        lastDead.keys.retainAll(seen)
    }

    private fun roomId(r: DungeonRoom?): Int? = r?.let { System.identityHashCode(it) }

    // RoomKeys.key may read chunk: game thread only
    private fun room(r: DungeonRoom): String {
        val j = OdinJs(512)
        j.n("id", roomId(r))
        j.safe("name") { OdinJs.str(it, r.name) }
        j.safe("type") { OdinJs.str(it, r.type.name) }
        j.safe("dtype") { OdinJs.str(it, r.data?.type?.name) }
        j.safe("shape") { OdinJs.str(it, r.shape.name) }
        j.safe("rot") { OdinJs.str(it, r.rotation?.name) }
        j.safe("rotKnown") { it.append(RoomKeys.rotationKnown(r)) }
        j.safe("clay") { val c = r.clayPos; if (c == null) it.append("null") else OdinJs.nums(it, c.x, c.y, c.z) }
        j.safe("highest") { OdinJs.num(it, r.highestBlock) }
        j.arr("tiles", r.tiles.toList()) { out, t -> OdinJs.nums(out, t.x, t.z) }
        j.safe("center") { val c = r.center; if (c == null) it.append("null") else OdinJs.nums(it, c.x, c.z) }
        j.safe("checkmark") { OdinJs.str(it, r.checkmark.name) }
        j.b("walkedInto", r.walkedInto)
        j.b("known1x1", r.isKnown1x1)
        j.safe("viewable") { it.append(r.isViewable) }
        j.safe("found") { OdinJs.num(it, r.foundSecrets) }
        j.safe("max") { OdinJs.num(it, r.data?.maxSecrets) }
        j.safe("crypts") { OdinJs.num(it, r.data?.crypts) }
        j.safe("trapped") { OdinJs.num(it, r.data?.trappedChests) }
        j.arr("cores", r.data?.cores?.toList()) { out, c -> OdinJs.num(out, c) }
        j.safe("key") { OdinJs.str(it, RoomKeys.key(r)) }
        return j.toString()
    }

    private fun roomLines() {
        val rooms = DungeonScan.rooms.toList()
        val now = HashSet<Int>()
        for (r in rooms) {
            val id = System.identityHashCode(r)
            now += id
            val s = try { room(r) } catch (t: Throwable) { "\"id\":$id,\"@error\":${RecorderFiles.q(t.toString())}" }
            putRoom(id, s)
        }
        for (id in lastRooms) if (id !in now) {
            Rec.changed("odin:room:$id", "gone")
            Rec.emit("room", "\"id\":$id,\"gone\":true")
        }
        lastRooms.clear(); lastRooms += now
    }

    private fun putRoom(id: Int, state: String) {
        if (!Rec.changed("odin:room:$id", state) && kfNow() == 0L) return
        Rec.emit("room", state + kf())
    }

    // full grid; written at keyframes + every 5min
    private fun rooms(): String {
        val j = OdinJs(8192)
        j.obj("grid") {
            safe("roomSize") { it.append(DungeonScan.roomSize) }
            safe("startX") { it.append(DungeonScan.startX) }
            safe("startY") { it.append(DungeonScan.startY) }
            safe("roomGap") { it.append(DungeonScan.roomGap) }
            safe("connectionGap") { it.append(DungeonScan.connectionGap) }
        }
        // tiles in Odin array order: [x, z, roomId|null]
        j.arr("tiles", DungeonScan.tiles.toList()) { out, t ->
            val p = t.position; out.append('['); out.append(p.x).append(',').append(p.z).append(','); OdinJs.num(out, roomId(t.room)); out.append(']')
        }
        j.arr("pathHints", DungeonScan.pathHints.toList()) { out, t ->
            val p = t.position; out.append('['); out.append(p.x).append(',').append(p.z).append(','); OdinJs.num(out, roomId(t.room)); out.append(']')
        }
        j.arr("rooms", DungeonScan.rooms.toList()) { out, r -> out.append('{').append(room(r)).append('}') }
        return j.toString()
    }

    private fun door(out: StringBuilder, d: DungeonDoor, rgba: Int?) {
        out.append('[').append(d.worldX).append(',').append(d.worldZ).append(',')
        OdinJs.str(out, d.type.name); out.append(','); OdinJs.str(out, d.rotation.name); out.append(',')
        OdinJs.num(out, rgba); out.append(',').append(d.originTileIndex).append(',').append(d.destinationTileIndex).append(']')
    }

    // [worldX,worldZ,type,rotation,rgba,from,to], sorted by pos (Odin map unordered)
    private fun doors(): String {
        val j = OdinJs(1024)
        j.arr("doors", DungeonScan.doors.values.sortedWith(compareBy({ it.worldX }, { it.worldZ }))) { out, d -> door(out, d, runCatching { d.color.rgba }.getOrNull()) }
        j.arr("viewable", DungeonScan.viewableDoors.toList()) { out, (d, c) -> door(out, d, c.rgba) }
        return j.toString()
    }

    // 6x6 tile index x+6z; null outside grid
    internal fun tileOf(bx: Int, bz: Int): Int? {
        val tx = (bx + 201) shr 5
        val tz = (bz + 201) shr 5
        return if (tx in 0..5 && tz in 0..5) tx + tz * 6 else null
    }

    private fun where(): String {
        val p = DevgineerClient.mc.player ?: return "\"none\":true"
        val bp = p.blockPosition()
        val j = OdinJs(256)
        j.safe("bp") { OdinJs.nums(it, bp.x, bp.y, bp.z) }
        val tile = tileOf(bp.x, bp.z)
        j.n("tile", tile)
        j.safe("tileRoom") { out ->
            val tx = tile?.rem(6); val tz = tile?.div(6)
            val r = if (tile == null) null else DungeonScan.rooms.firstOrNull { room -> room.tiles.any { it.x == tx && it.z == tz } }
            if (r == null) out.append("null") else { out.append('['); OdinJs.num(out, roomId(r)); out.append(','); OdinJs.str(out, r.name); out.append(']') }
        }
        val cur = WorldScan.currentRoom
        j.safe("odinRoom") { out -> if (cur == null) out.append("null") else { out.append('['); OdinJs.num(out, roomId(cur)); out.append(','); OdinJs.str(out, cur.name); out.append(']') } }
        j.safe("rel") { out -> relative(out, cur, bp) }
        j.safe("rotKnown") { out -> if (cur == null) out.append("null") else out.append(RoomKeys.rotationKnown(cur)) }
        return j.toString()
    }

    // pos in room coords (rotated to north, from clay corner); null until both known
    internal fun relative(out: StringBuilder, room: DungeonRoom?, pos: BlockPos) {
        if (room == null || room.clayPos == null || room.rotation == null) { out.append("null"); return }
        val r = room.getRelativeCoords(pos)
        OdinJs.nums(out, r.x, r.y, r.z)
    }

    private fun puzzles(): String {
        val j = OdinJs(512)
        // Odin mutates on netty thread: copy may throw -> `safe` writes @error
        j.safe("puzzles") { out ->
            val list = DungeonListener.puzzles.toList()
            OdinJs.array(out, list) { o, p ->
                val x = OdinJs(128).s("name", p.name).s("display", p.displayName).s("status", p.status?.name).s("player", p.player).n("timeToBeat", p.timeToBeat)
                o.append('{').append(x.sb).append('}')
            }
        }
        return j.toString()
    }

    private fun term() {
        val t: TerminalHandler? = TerminalUtils.currentTerm
        if (t == null) {
            if (termOpen) { termOpen = false; Rec.changed("odin:term", "closed"); Rec.emit("term", "\"open\":false") }
            else if (forcing != 0L) Rec.emit("term", "\"open\":false" + kf())
            return
        }
        termOpen = true
        put("term", terminal(t), null)
    }

    internal fun terminal(t: TerminalHandler): String {
        val j = OdinJs(256)
        j.b("open", true)
        j.safe("type") { OdinJs.str(it, t.type.name) }
        j.safe("termName") { OdinJs.str(it, t.type.termName) }
        j.safe("windowSize") { it.append(t.type.windowSize) }
        j.n("timeOpened", t.timeOpened)
        j.n("ticksOpened", t.ticksOpened)
        j.arr("solution", t.solution.toList()) { out, s -> OdinJs.num(out, s) }
        j.arr("clickedSlots", t.clickedSlots.toList()) { out, (slot, button) -> OdinJs.nums(out, slot, button) }
        j.n("lastClickTime", t.lastClickTime)
        return j.toString()
    }

    private fun sb(): String {
        val a = ActionBarListener
        val j = OdinJs(400)
        j.safe("bar") { out ->
            val o = OdinJs(256).n("hp", a.currentHealth).n("maxHp", a.maxHealth).n("mana", a.currentMana).n("maxMana", a.maxMana)
                .n("overflow", a.overflowMana).n("speed", a.currentSpeed).n("defense", a.currentDefense).n("ehp", a.effectiveHP)
                .n("vitality", a.currentVitality).n("maxVitality", a.maxVitality).b("vitalityShown", a.isVitalityShown)
            out.append('{').append(o.sb).append('}')
        }
        j.safe("blessings") { out ->
            out.append('{')
            Blessing.entries.forEachIndexed { i, b -> if (i > 0) out.append(','); PacketJson.str(out, b.name); out.append(':').append(b.current) }
            out.append('}')
        }
        j.safe("tps") { OdinJs.num(it, ServerUtils.averageTps) }
        j.safe("ping") { it.append(ServerUtils.currentPing) }
        j.safe("avgPing") { it.append(ServerUtils.averagePing) }
        return j.toString()
    }

    private fun loc(): String {
        val j = OdinJs(256)
        j.safe("area") { OdinJs.str(it, LocationUtils.currentArea.name) }
        j.safe("areaName") { OdinJs.str(it, LocationUtils.currentArea.displayName) }
        j.safe("lobby") { OdinJs.str(it, LocationUtils.lobbyId) }
        j.safe("skyblock") { it.append(LocationUtils.isInSkyblock) }
        j.arr("party", PartyUtils.members.toList()) { out, s -> OdinJs.str(out, s) }
        j.safe("leader") { OdinJs.str(it, PartyUtils.partyLeader) }
        j.safe("inParty") { it.append(PartyUtils.isInParty) }
        j.safe("isLeader") { it.append(PartyUtils.isLeader()) }
        return j.toString()
    }

    private val gson = com.google.gson.Gson()

    // Odin Saving iface is Kotlin-internal: public in bytecode, via reflection
    private val saving: Class<*>? by lazy { runCatching { Class.forName("com.adm.clickgui.settings.Saving") }.getOrNull() }
    private val savingWrite by lazy { runCatching { saving?.getMethod("write", com.google.gson.Gson::class.java) }.getOrNull() }

    private val mods by lazy { FabricLoader.getInstance().allMods.map { it.metadata.id to it.metadata.version.friendlyString }.sortedBy { it.first } }

    private fun hidden(s: Setting<*>): Boolean = (s as? RenderableSetting<*>)?.hidden ?: false

    // all modules (Odin's + ours, registered via Odin) + settings' saved form, then loaded mods + versions.
    // excluded: SECRET_NAME string settings, settings hidden from Odin GUI (internal data)
    private fun modules(): String {
        val j = OdinJs(32_768)
        j.arr("modules", ModuleManager.modules.values.sortedBy { it.name }) { out, m ->
            val o = OdinJs(512).s("name", m.name).b("enabled", m.enabled)
            o.safe("category") { OdinJs.str(it, m.category.name) }
            o.safe("settings") { so ->
                so.append('{')
                var first = true
                for ((name, s) in m.settings) {
                    if (!first) so.append(',')
                    first = false
                    PacketJson.str(so, name); so.append(':')
                    val mark = so.length
                    try { settingValue(so, s, name) } catch (t: Throwable) { so.setLength(mark); PacketJson.error(so, t) }
                }
                so.append('}')
            }
            out.append('{').append(o.sb).append('}')
        }
        j.arr("mods", mods) { out, (id, v) ->
            out.append('['); OdinJs.str(out, id); out.append(','); OdinJs.str(out, v); out.append(']')
        }
        return j.toString()
    }

    private fun settingValue(out: StringBuilder, s: Setting<*>, name: String) {
        when {
            hidden(s) -> out.append("\"<hidden>\"")
            s is StringSetting && SECRET_NAME.containsMatchIn(name) -> out.append("\"<redacted>\"")
            saving?.isInstance(s) == true -> RichJson.json(out, savingWrite?.invoke(s, gson) as com.google.gson.JsonElement?)
            else -> OdinJs.str(out, runCatching { s.value?.toString() }.getOrNull())
        }
    }

    // chat after all Odin listeners: text, component, cancelled. also counts ghost deaths, leaps;
    // puzzle snapshot since Odin updates puzzles from chat/tab on netty thread
    private fun chat(text: String, c: net.minecraft.network.chat.Component, cancelled: Boolean) {
        val plain = COLOR.replace(text, "")
        if (Rec.privateText(plain)) {
            Rec.emit("odin.chat", "\"hidden\":\"private\",\"cancelled\":$cancelled,\"thr\":\"${thr()}\"")
            return
        }
        val sb = StringBuilder(128 + text.length * 2)
        sb.append("\"text\":"); PacketJson.str(sb, text)
        sb.append(",\"c\":"); val mark = sb.length
        try { RichJson.component(sb, c) } catch (t: Throwable) { sb.setLength(mark); PacketJson.error(sb, t) }
        sb.append(",\"cancelled\":").append(cancelled).append(",\"thr\":\"").append(thr()).append('"')
        Rec.emit("odin.chat", sb.toString())

        ghostDeath(plain)?.let { (name, asText) ->
            val n = deaths.merge(name, 1, Int::plus) ?: 1
            val j = OdinJs().s("name", name).s("src", "chat").n("deaths", n).s("text", plain)
            if (asText != name) j.s("as", asText)
            Rec.emit("death", j.toString())
        }
        leap(text)
        put("puzzles", puzzles(), "chat")
    }

    // -> (player, word used; "You" for self)
    internal fun ghostDeath(plain: String, self: () -> String? = { DevgineerClient.mc.player?.name?.string }): Pair<String, String>? {
        val m = GHOST.find(plain) ?: return null
        val who = m.groupValues[1]
        val name = if (who == "You") self() ?: who else who
        return name to who
    }

    private val COLOR_CODES = Regex("§[0-9a-fk-orA-FK-OR]")
    private val TELEPORTED = Regex("^You have teleported to (\\w{1,16})!")
    // "Party > [MVP++] Player: Leaped to x!"; rank bracket absent if unranked
    private val PARTY_LINE = Regex("^Party > (?:\\[[^]]*] )?(\\w{1,16}): (.*)$")
    private val LEAPED = Regex("^Leaped to (\\w{1,16})!")

    // own: Hypixel "You have teleported to X!"; teammate: Odin party "Leaped to X!"
    private fun leap(text: String) {
        val clean = text.replace(COLOR_CODES, "").trim()
        val tp = TELEPORTED.find(clean)?.groupValues?.get(1)
        val party = if (tp == null) PARTY_LINE.find(clean)?.groupValues else null
        val to = tp ?: party?.let { LEAPED.find(it[2].trim())?.groupValues?.get(1) } ?: return
        val mates = teammates()
        val j = OdinJs(256).s("via", if (tp != null) "teleported" else "party").s("from", party?.get(1) ?: DevgineerClient.mc.player?.name?.string).s("to", to)
        j.arr("order", DungeonUtils.leapTeammates.toList()) { out, p -> OdinJs.str(out, p.name) }
        j.safe("self") { val p = DevgineerClient.mc.player; if (p == null) it.append("null") else OdinJs.nums(it, p.x, p.y, p.z) }
        j.safe("target") { val e = mates.firstOrNull { m -> m.name == to }?.entity; if (e == null) it.append("null") else OdinJs.nums(it, e.x, e.y, e.z) }
        j.s("thr", thr())
        Rec.emit("leap", j.toString())
    }

    // written only on change; Hypixel resends actionbar every 1s
    private fun overlay(text: String, c: net.minecraft.network.chat.Component, cancelled: Boolean) {
        if (!Rec.changed("odin:overlay", "$cancelled|$text")) return
        val sb = StringBuilder(128 + text.length * 2)
        sb.append("\"overlay\":true,\"text\":"); PacketJson.str(sb, text)
        sb.append(",\"c\":"); val mark = sb.length
        try { RichJson.component(sb, c) } catch (t: Throwable) { sb.setLength(mark); PacketJson.error(sb, t) }
        sb.append(",\"cancelled\":").append(cancelled).append(",\"thr\":\"").append(thr()).append('"')
        Rec.emit("odin.chat", sb.toString())
    }
}
