package com.devgineerclient.recorder
import com.adm.clickgui.settings.*
import com.adm.clickgui.settings.impl.StringSetting
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.*
import com.adm.features.impl.boss.*
import com.adm.features.impl.dungeon.LeapMenu
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.ServerUtils
import com.adm.utils.network.WebUtils
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.*
import com.devgineerclient.DevgineerClient
import com.engineerclient.CoreCompat
import com.engineerclient.adr.RoomKeys as AdrRoomKeys
import com.engineerclient.lcm.PaulScore
import com.engineerclient.terminals.*
import com.google.gson.*
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.core.*
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.Entity
import java.lang.reflect.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
private fun oq(s: String?) = RecorderFiles.q(s)
object OdinState {
    internal val GHOST = Regex("""☠ (\w{1,16}) .* and became a ghost\.""")
    private val COLOR = Regex("§."); internal val SECRET_NAME = Regex("key|token|webhook|url", RegexOption.IGNORE_CASE)
    private val COLOR_CODES = Regex("§[0-9a-fk-orA-FK-OR]")
    private val TELEPORTED = Regex("^You have teleported to (\\w{1,16})!")
    private val PARTY_LINE = Regex("^Party > (?:\\[[^]]*] )?(\\w{1,16}): (.*)$")
    private val LEAPED = Regex("^Leaped to (\\w{1,16})!")
    private val deaths = ConcurrentHashMap<String, Int>(); private val lastDead = HashMap<String, Boolean>()
    private val lastRooms = HashSet<Int>(); private var lastRoomsSnapshotMs = 0L; private var termOpen = false
    @Volatile private var forcing = 0L; private var lastModuleFingerprint = 0L; private var moduleScreenOpen = false
    private var sortedModulesCache: List<Module> = emptyList(); private var sortedModulesCount = -1
    private val entityParts = ConcurrentHashMap<String, String>(); private const val NO_ENTITY = "\"eid\":null,\"loaded\":false,\"pos\":null"
    private val gson = Gson()
    private val saving by lazy { runCatching { Class.forName("com.adm.clickgui.settings.Saving") }.getOrNull() }
    private val savingWrite by lazy { runCatching { saving?.getMethod("write", Gson::class.java) }.getOrNull() }
    private val mods by lazy { FabricLoader.getInstance().allMods.map { it.metadata.id to it.metadata.version.friendlyString }.sortedBy { it.first } }
    fun install() {
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder odin state") { tick() } }
        on<LevelEvent.Load> { deaths.clear(); lastDead.clear(); lastRooms.clear(); termOpen = false; entityParts.clear(); AdrRoomKeys.reset() }
        onReceive<ClientboundPlayerInfoUpdatePacket>(priority = -1000) { if (Rec.active) DevgineerClient.safely("recorder odin net") { netSnapshot("player_info") } }
        onReceive<ClientboundSetPlayerTeamPacket>(priority = -1000) { if (Rec.active) DevgineerClient.safely("recorder odin net") { netSnapshot("team") } }
        on<MessageEvent.Chat>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder odin chat") { chat(message, component, isCancelled) } }
        on<MessageEvent.Overlay>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder odin overlay") { overlay(message, component, isCancelled) } }
        Rec.onKeyframe("odin") { keyframe() }; EventBus.subscribe(this)
    }
    private fun modulesFingerprint(): Long {
        val all = ModuleManager.modules.values; var h = 1125899906842597L * 31 + all.size
        for (m in all) {
            h = h * 31 + if (m.enabled) 1231 else 1237
            for (s in m.settings.values) if (!hidden(s)) {
                val v = s.value
                h = h * 31 + when (v) { null -> 0; is Boolean -> if (v) 1231 else 1237; is Number, is Enum<*>, is String -> v.hashCode(); else -> System.identityHashCode(v) }
            }
        }
        return h
    }
    private fun tick() {
        val now = System.currentTimeMillis()
        put("odin.dungeon", dungeon(), "tick"); put("team", team(), "tick"); deathTransitions(); roomLines()
        put("doors", doors(), null); put("where", where(), null); term(); put("sb", sb(), null); put("loc", loc(), null)
        val open = DevgineerClient.mc.gui.screen() != null; val closed = moduleScreenOpen && !open; moduleScreenOpen = open
        if (closed || Rec.tick % 20 == 0) { val fp = modulesFingerprint(); if (closed || fp != lastModuleFingerprint || Rec.tick % 200 == 0) { lastModuleFingerprint = fp; put("modules", modules(), null) } }
        if (now - lastRoomsSnapshotMs >= 5 * 60_000) { lastRoomsSnapshotMs = now; Rec.emit("rooms", rooms()) }
    }
    private fun keyframe() {
        forcing = Rec.keyframeId
        try {
            put("odin.dungeon", dungeon(), "keyframe"); put("team", team(), "keyframe"); put("puzzles", puzzles(), "keyframe")
            roomLines(); lastRoomsSnapshotMs = System.currentTimeMillis(); Rec.emit("rooms", rooms() + kf())
            put("doors", doors(), null); put("where", where(), null); term(); put("sb", sb(), null); put("loc", loc(), null)
            lastModuleFingerprint = modulesFingerprint(); put("modules", modules(), null)
        } finally { forcing = 0L }
    }
    private fun netSnapshot(cause: String) { put("odin.dungeon", dungeon(), cause); put("team", team(), cause); put("puzzles", puzzles(), cause) }
    private fun put(kind: String, state: String, cause: String?) {
        if (!Rec.changed("odin:$kind", state) && kfNow() == 0L) return
        val sb = StringBuilder(state.length + 48).append(state)
        if (cause != null) { sb.append(",\"cause\":"); PacketJson.str(sb, cause) }
        Rec.emit(kind, sb.append(",\"thr\":\"").append(thr()).append('"').append(kf()).toString())
    }
    private fun kfNow() = if (forcing != 0L && Thread.currentThread() === Rec.gameThread) forcing else 0L
    private fun kf() = kfNow().let { if (it != 0L) ",\"kf\":$it" else "" }
    internal fun thr() = if (Thread.currentThread() === Rec.gameThread) "main" else "net"
    private fun dungeon() = J(640).safe("floor") { RichJson.str(it, DungeonListener.floor?.name) }.safe("inDungeons") { it.append(DungeonUtils.inDungeons) }
        .safe("inBoss") { it.append(DungeonListener.inBoss) }.safe("inClear") { it.append(DungeonUtils.inClear) }
        .safe("paul") { it.append(PaulScore.real()?.toString() ?: "null") }.safe("togglePaul") { RichJson.str(it, PaulScore.label()) }
        .safe("f7Phase") { RichJson.str(it, DungeonUtils.getF7Phase().name) }
        .safe("stats") { out ->
            val st = DungeonListener.dungeonStats
            out.append('{').append(J(400).n("secretsFound", st.secretsFound).n("secretsPercent", st.secretsPercent).n("knownSecrets", st.knownSecrets)
                .n("crypts", st.crypts).n("openedRooms", st.openedRooms).n("completedRooms", st.completedRooms).n("deaths", st.deaths)
                .n("percentCleared", st.percentCleared).s("elapsed", st.elapsedTime).b("mimic", st.mimicKilled).b("prince", st.princeKilled)
                .b("bat", CoreCompat.batsKilled(st) > 0).n("batKills", CoreCompat.batsKilled(st)).s("doorOpener", st.doorOpener)
                .b("bloodDone", st.bloodDone).n("puzzleCount", st.puzzleCount)).append('}')
        }.safe("totalSecrets") { it.append(DungeonUtils.totalSecrets) }.safe("totalRooms") { it.append(DungeonUtils.totalRooms) }
        .safe("neededSecrets") { it.append(CoreCompat.neededSecretsAmount()) }.safe("bonus") { it.append(CoreCompat.bonusScore()) }
        .safe("score") { it.append(CoreCompat.score()) }.toString()
    private fun teammates() = DungeonUtils.dungeonTeammates.toList()
    private fun team() = J(1024).arr("players", teammates()) { out, p ->
        val j = J(256).s("name", p.name).safe("clazz") { RichJson.str(it, p.clazz.name) }.n("clazzLvl", p.clazzLvl).b("isDead", p.isDead)
            .n("deathsOdin", p.deaths).n("deaths", deaths[p.name] ?: 0)
        j.sb.append(',').append(entityPart(p))
        j.safe("map") { val m = p.mapPos; RichJson.nums(it, m.x, m.z) }
            .safe("mapWorld") { val m = p.mapPos; RichJson.nums(it, mapToWorld(m.x, DungeonScan.startX, DungeonScan.roomGap), mapToWorld(m.z, DungeonScan.startY, DungeonScan.roomGap)) }
            .n("yaw", p.yaw); out.append('{').append(j.sb).append('}')
    }.arr("leap", DungeonUtils.leapTeammates.toList()) { out, p -> RichJson.str(out, p.name) }
        .safe("leapType") { it.append(LeapMenu.type) }.arr("customOrder", DungeonUtils.customLeapOrder.toList()) { out, s -> RichJson.str(out, s) }.toString()
    private fun entityPart(p: DungeonPlayer): String {
        if (!DevgineerClient.mc.isSameThread) return entityParts[p.name] ?: NO_ENTITY
        return (try { val e = p.entity; if (e == null) NO_ENTITY else e.position().let { v -> StringBuilder(96).append("\"eid\":").append(e.id).append(",\"loaded\":").append(!e.isRemoved).append(",\"pos\":").also { RichJson.nums(it, v.x, v.y, v.z) }.toString() } }
        catch (t: Throwable) { StringBuilder("\"eid\":null,\"loaded\":null,\"pos\":").also { PacketJson.error(it, t) }.toString() }).also { entityParts[p.name] = it }
    }
    internal fun mapToWorld(map: Int, start: Int, roomGap: Int) = ((map + 128) / 2.0 - start) * 32.0 / roomGap - 200
    private fun deathTransitions() {
        val seen = HashSet<String>()
        for (p in teammates()) {
            seen += p.name; val was = lastDead.put(p.name, p.isDead); if (was == null || was == p.isDead) continue
            Rec.emit(if (p.isDead) "death" else "revive", J().s("name", p.name).s("src", "tab").n("deaths", deaths[p.name] ?: 0).safe("clazz") { RichJson.str(it, p.clazz.name) }.toString())
        }
        lastDead.keys.retainAll(seen)
    }
    private fun roomId(r: DungeonRoom?) = r?.let { System.identityHashCode(it) }
    private fun room(r: DungeonRoom) = J(512).n("id", roomId(r)).safe("name") { RichJson.str(it, r.name) }.safe("type") { RichJson.str(it, r.type.name) }
        .safe("dtype") { RichJson.str(it, r.data?.type?.name) }.safe("shape") { RichJson.str(it, r.shape.name) }.safe("rot") { RichJson.str(it, r.rotation?.name) }
        .safe("rotKnown") { it.append(AdrRoomKeys.rotationKnown(r)) }.safe("clay") { val c = r.clayPos; if (c == null) it.append("null") else RichJson.nums(it, c.x, c.y, c.z) }
        .safe("highest") { RichJson.num(it, r.highestBlock) }.arr("tiles", r.tiles.toList()) { out, t -> RichJson.nums(out, t.x, t.z) }
        .safe("center") { val c = r.center; if (c == null) it.append("null") else RichJson.nums(it, c.x, c.z) }.safe("checkmark") { RichJson.str(it, r.checkmark.name) }
        .b("walkedInto", r.walkedInto).b("known1x1", r.isKnown1x1).safe("viewable") { it.append(r.isViewable) }.safe("found") { RichJson.num(it, r.foundSecrets) }
        .safe("max") { RichJson.num(it, r.data?.maxSecrets) }.safe("crypts") { RichJson.num(it, r.data?.crypts) }.safe("trapped") { RichJson.num(it, r.data?.trappedChests) }
        .arr("cores", r.data?.cores?.toList()) { out, c -> RichJson.num(out, c) }.safe("key") { RichJson.str(it, AdrRoomKeys.key(r)) }.toString()
    private fun roomLines() {
        val rooms = DungeonScan.rooms.toList(); val now = HashSet<Int>()
        for (r in rooms) {
            val id = System.identityHashCode(r); now += id
            val s = try { room(r) } catch (t: Throwable) { "\"id\":$id,\"@error\":${oq(t.toString())}" }
            if (Rec.changed("odin:room:$id", s) || kfNow() != 0L) Rec.emit("room", s + kf())
        }
        for (id in lastRooms) if (id !in now) { Rec.changed("odin:room:$id", "gone"); Rec.emit("room", "\"id\":$id,\"gone\":true") }
        lastRooms.clear(); lastRooms += now
    }
    private fun rooms() = J(8192).obj("grid") {
        safe("roomSize") { it.append(DungeonScan.roomSize) }; safe("startX") { it.append(DungeonScan.startX) }
        safe("startY") { it.append(DungeonScan.startY) }; safe("roomGap") { it.append(DungeonScan.roomGap) }; safe("connectionGap") { it.append(DungeonScan.connectionGap) }
    }.arr("tiles", DungeonScan.tiles.toList()) { out, t -> val p = t.position; out.append('[').append(p.x).append(',').append(p.z).append(','); RichJson.num(out, roomId(t.room)); out.append(']') }
        .arr("pathHints", DungeonScan.pathHints.toList()) { out, t -> val p = t.position; out.append('[').append(p.x).append(',').append(p.z).append(','); RichJson.num(out, roomId(t.room)); out.append(']') }
        .arr("rooms", DungeonScan.rooms.toList()) { out, r -> out.append('{').append(room(r)).append('}') }.toString()
    private fun door(out: StringBuilder, d: DungeonDoor, rgba: Int?) {
        out.append('[').append(d.worldX).append(',').append(d.worldZ).append(','); RichJson.str(out, d.type.name); out.append(','); RichJson.str(out, d.rotation.name)
        out.append(','); RichJson.num(out, rgba); out.append(',').append(d.originTileIndex).append(',').append(d.destinationTileIndex).append(']')
    }
    private fun doors() = J(1024).arr("doors", DungeonScan.doors.values.sortedWith(compareBy({ it.worldX }, { it.worldZ }))) { out, d -> door(out, d, runCatching { d.color.rgba }.getOrNull()) }
        .arr("viewable", DungeonScan.viewableDoors.toList()) { out, (d, c) -> door(out, d, c.rgba) }.toString()
    internal fun tileOf(bx: Int, bz: Int): Int? = ((bx + 201) shr 5).let { tx -> ((bz + 201) shr 5).let { tz -> if (tx in 0..5 && tz in 0..5) tx + tz * 6 else null } }
    private fun where(): String {
        val p = DevgineerClient.mc.player ?: return "\"none\":true"; val bp = p.blockPosition(); val tile = tileOf(bp.x, bp.z); val cur = WorldScan.currentRoom
        return J(256).safe("bp") { RichJson.nums(it, bp.x, bp.y, bp.z) }.n("tile", tile)
            .safe("tileRoom") { out ->
                val r = tile?.let { val tx = it % 6; val tz = it / 6; DungeonScan.rooms.firstOrNull { rm -> rm.tiles.any { t -> t.x == tx && t.z == tz } } }
                if (r == null) out.append("null") else { out.append('['); RichJson.num(out, roomId(r)); out.append(','); RichJson.str(out, r.name); out.append(']') }
            }
            .safe("odinRoom") { out -> if (cur == null) out.append("null") else { out.append('['); RichJson.num(out, roomId(cur)); out.append(','); RichJson.str(out, cur.name); out.append(']') } }
            .safe("rel") { relative(it, cur, bp) }.safe("rotKnown") { if (cur == null) it.append("null") else it.append(AdrRoomKeys.rotationKnown(cur)) }.toString()
    }
    internal fun relative(out: StringBuilder, room: DungeonRoom?, pos: BlockPos) {
        if (room == null || room.clayPos == null || room.rotation == null) { out.append("null"); return }; val r = room.getRelativeCoords(pos); RichJson.nums(out, r.x, r.y, r.z)
    }
    private fun puzzles() = J(512).safe("puzzles") { out ->
        RichJson.arr(out, DungeonListener.puzzles.toList()) { o, p -> o.append('{').append(J(128).s("name", p.name).s("display", p.displayName).s("status", p.status?.name).s("player", p.player).n("timeToBeat", p.timeToBeat)).append('}') }
    }.toString()
    private fun term() {
        val t: TerminalHandler? = TerminalUtils.currentTerm
        if (t == null) { if (termOpen) { termOpen = false; Rec.changed("odin:term", "closed"); Rec.emit("term", "\"open\":false") } else if (forcing != 0L) Rec.emit("term", "\"open\":false${kf()}"); return }
        termOpen = true; put("term", terminal(t), null)
    }
    internal fun terminal(t: TerminalHandler) = J(256).b("open", true).safe("type") { RichJson.str(it, t.type.name) }.safe("termName") { RichJson.str(it, t.type.termName) }
        .safe("windowSize") { it.append(t.type.windowSize) }.n("timeOpened", t.timeOpened).n("ticksOpened", t.ticksOpened)
        .arr("solution", t.solution.toList()) { out, s -> RichJson.num(out, s) }.arr("clickedSlots", t.clickedSlots.toList()) { out, (slot, button) -> RichJson.nums(out, slot, button) }
        .n("lastClickTime", t.lastClickTime).toString()
    private fun sb() = ActionBarListener.let { a ->
        J(400).safe("bar") { out ->
            out.append('{').append(J(256).n("hp", a.currentHealth).n("maxHp", a.maxHealth).n("mana", a.currentMana).n("maxMana", a.maxMana).n("overflow", a.overflowMana)
                .n("speed", a.currentSpeed).n("defense", a.currentDefense).n("ehp", a.effectiveHP).n("vitality", a.currentVitality).n("maxVitality", a.maxVitality).b("vitalityShown", a.isVitalityShown)).append('}')
        }.safe("blessings") { out -> out.append('{'); Blessing.entries.forEachIndexed { i, b -> if (i > 0) out.append(','); PacketJson.str(out, b.name); out.append(':').append(b.current) }; out.append('}') }
            .safe("tps") { RichJson.num(it, ServerUtils.averageTps) }.safe("ping") { it.append(ServerUtils.currentPing) }.safe("avgPing") { it.append(ServerUtils.averagePing) }.toString()
    }
    private fun loc() = J(256).safe("area") { RichJson.str(it, LocationUtils.currentArea.name) }.safe("areaName") { RichJson.str(it, LocationUtils.currentArea.displayName) }
        .safe("lobby") { RichJson.str(it, LocationUtils.lobbyId) }.safe("skyblock") { it.append(LocationUtils.isInSkyblock) }
        .arr("party", PartyUtils.members.toList()) { out, s -> RichJson.str(out, s) }.safe("leader") { RichJson.str(it, PartyUtils.partyLeader) }
        .safe("inParty") { it.append(PartyUtils.isInParty) }.safe("isLeader") { it.append(PartyUtils.isLeader()) }.toString()
    private fun hidden(s: Setting<*>) = (s as? RenderableSetting<*>)?.hidden ?: false
    private fun modules(): String {
        val all = ModuleManager.modules.values; if (all.size != sortedModulesCount) { sortedModulesCache = all.sortedBy { it.name }; sortedModulesCount = all.size }
        return J(32_768).arr("modules", sortedModulesCache) { out, m ->
            val o = J(512).s("name", m.name).b("enabled", m.enabled).safe("category") { RichJson.str(it, m.category.name) }.safe("settings") { so ->
                so.append('{'); var first = true
                for ((name, s) in m.settings) {
                    if (!first) so.append(','); first = false; PacketJson.str(so, name); so.append(':'); val mark = so.length
                    try {
                        when {
                            hidden(s) -> so.append("\"<hidden>\"")
                            s is StringSetting && SECRET_NAME.containsMatchIn(name) -> so.append("\"<redacted>\"")
                            saving?.isInstance(s) == true -> RichJson.json(so, savingWrite?.invoke(s, gson) as JsonElement?)
                            else -> RichJson.str(so, runCatching { s.value?.toString() }.getOrNull())
                        }
                    } catch (t: Throwable) { so.setLength(mark); PacketJson.error(so, t) }
                }
                so.append('}')
            }; out.append('{').append(o.sb).append('}')
        }.arr("mods", mods) { out, (id, v) -> out.append('['); RichJson.str(out, id); out.append(','); RichJson.str(out, v); out.append(']') }.toString()
    }
    private fun chat(text: String, c: Component, cancelled: Boolean) {
        val plain = COLOR.replace(text, "")
        if (Rec.privateText(plain)) { Rec.emit("odin.chat", "\"hidden\":\"private\",\"cancelled\":$cancelled,\"thr\":\"${thr()}\""); return }
        Rec.emit("odin.chat", J(128 + text.length * 2).s("text", text).safe("c") { RichJson.component(it, c) }.b("cancelled", cancelled).s("thr", thr()).toString())
        ghostDeath(plain)?.let { (name, asText) -> val n = deaths.merge(name, 1, Int::plus) ?: 1; Rec.emit("death", J().s("name", name).s("src", "chat").n("deaths", n).s("text", plain).apply { if (asText != name) s("as", asText) }.toString()) }
        leap(text); put("puzzles", puzzles(), "chat")
    }
    internal fun ghostDeath(plain: String, self: () -> String? = { DevgineerClient.mc.player?.name?.string }): Pair<String, String>? {
        val who = GHOST.find(plain)?.groupValues?.get(1) ?: return null; return (if (who == "You") self() ?: who else who) to who
    }
    private fun leap(text: String) {
        val clean = text.replace(COLOR_CODES, "").trim(); val tp = TELEPORTED.find(clean)?.groupValues?.get(1)
        val party = if (tp == null) PARTY_LINE.find(clean)?.groupValues else null; val to = tp ?: party?.let { LEAPED.find(it[2].trim())?.groupValues?.get(1) } ?: return
        val mates = teammates()
        Rec.emit("leap", J(256).s("via", if (tp != null) "teleported" else "party").s("from", party?.get(1) ?: DevgineerClient.mc.player?.name?.string)
            .s("to", to).arr("order", DungeonUtils.leapTeammates.toList()) { out, p -> RichJson.str(out, p.name) }
            .safe("self") { val p = DevgineerClient.mc.player; if (p == null) it.append("null") else RichJson.nums(it, p.x, p.y, p.z) }
            .safe("target") { val e = mates.firstOrNull { m -> m.name == to }?.entity; if (e == null) it.append("null") else RichJson.nums(it, e.x, e.y, e.z) }.s("thr", thr()).toString())
    }
    private fun overlay(text: String, c: Component, cancelled: Boolean) {
        if (!Rec.changed("odin:overlay", "$cancelled|$text")) return
        Rec.emit("odin.chat", J(128 + text.length * 2).b("overlay", true).s("text", text).safe("c") { RichJson.component(it, c) }.b("cancelled", cancelled).s("thr", thr()).toString())
    }
}
object OdinEvents {
    fun install() {
        on<RoomEnterEvent>(priority = Int.MIN_VALUE) { ev("RoomEnterEvent") { room(this, room) } }
        on<CheckmarkUpdateEvent>(priority = Int.MIN_VALUE) { ev("CheckmarkUpdateEvent") { room(this, room); s("check", checkmark.name) } }
        on<SecretsUpdateEvent>(priority = Int.MIN_VALUE) { ev("SecretsUpdateEvent") { room(this, room); n("found", foundSecrets) } }
        on<SecretPickupEvent.Item>(priority = Int.MIN_VALUE) { ev("SecretPickupEvent.Item") { val e = entity; n("eid", e.id).safe("item") { it.append(RichJson.itemNow(e.item)) }.vec("pos", e.x, e.y, e.z) } }
        on<SecretPickupEvent.Interact>(priority = Int.MIN_VALUE) { ev("SecretPickupEvent.Interact") { pos("pos", blockPos).s("block", blockState.toString()).safe("rel") { OdinState.relative(it, WorldScan.currentRoom, blockPos) } } }
        on<SecretPickupEvent.Bat>(priority = Int.MIN_VALUE) { ev("SecretPickupEvent.Bat") { val p = packet; safe("sound") { RichJson.str(it, p.sound.registeredName) }.s("source", p.source.name).vec("pos", p.x, p.y, p.z).n("volume", p.volume).n("pitch", p.pitch).n("seed", p.seed) } }
        on<ScoreUpdateEvent>(priority = Int.MIN_VALUE) { ev("ScoreUpdateEvent") { n("score", score) } }
        on<FloorEnterEvent>(priority = Int.MIN_VALUE) { ev("FloorEnterEvent") { s("floor", floor.name) } }
        on<LocationChangeEvent>(priority = Int.MIN_VALUE) { ev("LocationChangeEvent") { safe("area") { RichJson.str(it, LocationUtils.currentArea.name) }.safe("lobby") { RichJson.str(it, LocationUtils.lobbyId) } } }
        on<MapUpdateEvent>(priority = Int.MIN_VALUE) { ev("MapUpdateEvent") {} }
        on<PartyEvent.Leave>(priority = Int.MIN_VALUE) { ev("PartyEvent.Leave") { arr("members", members.toList()) { out, s -> RichJson.str(out, s) } } }
        on<TerminalEvent.Open>(priority = Int.MIN_VALUE) { ev("TerminalEvent.Open") { term(this, terminal) } }
        on<TerminalEvent.Close>(priority = Int.MIN_VALUE) { ev("TerminalEvent.Close") { term(this, terminal) } }
        on<TerminalEvent.Solve>(priority = Int.MIN_VALUE) { ev("TerminalEvent.Solve") { term(this, terminal) } }
        on<TerminalEvent.Click>(priority = Int.MIN_VALUE) { ev("TerminalEvent.Click") { safe("type") { RichJson.str(it, terminal.type.name) }.n("slot", slotIndex).n("button", button).arr("solution", solution.toList()) { out, x -> RichJson.num(out, x) } } }
        on<UseItemOnPostEvent>(priority = Int.MIN_VALUE) { ev("UseItemOnPostEvent") { val h = hitResult; s("hand", hand.name).pos("pos", h.blockPos).s("face", h.direction.name).vec("hit", h.location.x, h.location.y, h.location.z).b("inside", h.isInside).s("result", interactionResult.toString()) } }
        on<ScreenEvent.Open>(priority = Int.MIN_VALUE) { ev("ScreenEvent.Open", isCancelled) { s("class", screen.javaClass.name).safe("title") { RichJson.component(it, screen.title) } } }
        on<ScreenCloseEvent>(priority = Int.MIN_VALUE) { ev("ScreenCloseEvent") {} }
        on<EntityEvent.Event>(priority = Int.MIN_VALUE) { ev("EntityEvent.Event") { n("eid", entity.id).safe("type") { RichJson.str(it, BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString()) }.n("status", id) } }
        on<SetSlotEvent>(priority = Int.MIN_VALUE) { ev("SetSlotEvent") { n("slot", slotIndex).safe("item") { it.append(RichJson.itemNow(itemStack)) }.safe("menu") { RichJson.str(it, menu.javaClass.name) }.safe("containerId") { it.append(menu.containerId) } } }
        on<MessageSentEvent>(priority = Int.MIN_VALUE) { ev("MessageSentEvent", isCancelled) { sent(this, message) } }
        EventBus.subscribe(this)
    }
    private inline fun ev(name: String, cancelled: Boolean? = null, fill: J.() -> Unit) {
        if (!Rec.active) return
        DevgineerClient.safely("recorder odin event $name") {
            val j = J(256).s("e", name).s("thr", OdinState.thr()).apply { if (cancelled != null) b("cancelled", cancelled) }
            val mark = j.sb.length; try { j.fill() } catch (t: Throwable) { j.sb.setLength(mark); j.sb.append(",\"@error\":"); PacketJson.str(j.sb, t.toString()) }
            Rec.emit("ev", j.toString())
        }
    }
    private fun room(j: J, r: DungeonRoom?) { j.n("room", r?.let { System.identityHashCode(it) }).safe("name") { RichJson.str(it, r?.name) } }
    private fun term(j: J, t: TerminalHandler) { j.safe("type") { RichJson.str(it, t.type.name) }.n("ticksOpened", t.ticksOpened).arr("clicked", t.clickedSlots.toList()) { o, (s, b) -> RichJson.nums(o, s, b) }.arr("solution", t.solution.toList()) { o, x -> RichJson.num(o, x) } }
    internal fun sent(j: J, text: String) {
        when { Rec.typedAllowed(text, text.startsWith("/")) -> j.s("text", text); text.startsWith("/") -> j.s("command", text.drop(1).substringBefore(' ')).s("args", "<redacted>"); else -> j.b("redacted", true).n("len", text.length) }
    }
}
internal object Reflect {
    class Unavailable(val owner: String, val field: String) : RuntimeException("$owner.$field", null, false, false)
    private val NONE = Any(); private val classes = ConcurrentHashMap<String, Any>(); private val fields = ConcurrentHashMap<String, Any>()
    fun cls(name: String) = classes.getOrPut(name) { runCatching { Class.forName(name, false, Reflect::class.java.classLoader) }.getOrNull() ?: NONE } as? Class<*>
    fun fieldOf(className: String, name: String): Field = (fields.getOrPut("$className#$name") {
        var k: Class<*>? = cls(className); var found: Field? = null
        while (k != null && found == null) { found = runCatching { k.getDeclaredField(name) }.getOrNull(); k = k.superclass }
        found?.takeIf { runCatching { it.trySetAccessible() }.getOrDefault(false) } ?: NONE
    } as? Field) ?: throw Unavailable(className, name)
    fun field(className: String, name: String): Any? = fieldOf(className, name).let { f -> if (Modifier.isStatic(f.modifiers)) f.get(null) else f.get(instance(className) ?: throw Unavailable(className, "INSTANCE")) }
    fun field(obj: Any, name: String): Any? = fieldOf(obj.javaClass.name, name).get(obj)
    fun instance(className: String): Any? = runCatching { fieldOf(className, "INSTANCE").get(null) }.getOrNull()
    fun moduleEnabled(className: String): Boolean? = (instance(className) as? Module)?.let { runCatching { it.enabled }.getOrNull() }
}
object OdinInternals {
    private const val BOSS = "com.adm.features.impl.boss."; private const val DUNGEON = "com.adm.features.impl.dungeon."
    private const val PUZZLE = "com.adm.features.impl.dungeon.puzzlesolvers."; private const val TERM = "com.engineerclient.terminals."
    private const val DEV = "com.engineerclient.devices."; private const val DNG = "com.engineerclient.dungeon."
    internal class M(val name: String, val ticking: Boolean = false, val read: () -> Any?)
    internal class Probe(val kind: String, val mod: String, val module: String?, val members: List<M>)
    internal data class Part(val name: String, val json: String, val ticking: Boolean)
    private fun f(cls: String, name: String, ticking: Boolean = false) = M(name, ticking) { Reflect.field(cls, name) }
    private fun fields(cls: String, vararg names: String) = names.map { f(cls, it) }
    private val probes: List<Probe> = listOf(
        Probe("odin.solver", "QuizSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "QuizSolver", "timer", "triviaAnswers", "triviaOptions")),
        Probe("odin.solver", "BlazeSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "BlazeSolver", "blazes", "inBlazeRoom")),
        Probe("odin.solver", "BoulderSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "BoulderSolver", "currentPositions")),
        Probe("odin.solver", "IceFillSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "IceFillSolver", "currentPatterns")),
        Probe("odin.solver", "WeirdosSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "WeirdosSolver", "correctPos", "wrongPositions")),
        Probe("odin.solver", "BeamsSolver", PUZZLE + "PuzzleSolvers", fields(PUZZLE + "BeamsSolver", "currentLanternPairs", "scanned")),
        Probe("odin.solver", "PuzzleSolvers", PUZZLE + "PuzzleSolvers", listOf(M("puzzleTimersMap") { (Reflect.field(PUZZLE + "PuzzleSolvers", "puzzleTimersMap") as? Map<*, *>)?.entries?.toList()?.associate { (k, t) -> k.toString() to t?.let { mapOf("timeEntered" to Reflect.field(it, "timeEntered"), "sentMessage" to Reflect.field(it, "sentMessage")) } } })),
        Probe("odin.boss", "Boss", null, listOf(
            M("f7Phase") { DungeonUtils.getF7Phase() }, M("priorityDragon") { WitherDragons.priorityDragon?.name },
            M("dragons") { WitherDragonsEnum.entries.map { linkedMapOf("name" to it.name, "state" to it.state, "timeToSpawn" to it.timeToSpawn, "timesSpawned" to it.timesSpawned, "uuid" to it.entityUUID, "sprayed" to it.isSprayed, "spawnedTime" to it.spawnedTime) } },
            M("currentTick", true) { WitherDragons.currentTick }, M("dragonsOn") { Reflect.moduleEnabled(BOSS + "WitherDragons") },
            M("dragonHealth") { DragonCheck.dragonHealthMap.entries.toList().map { (u, p) -> listOf(u.toString(), (p.first as? Entity)?.id, p.second) } })),
        Probe("odin.priv", "TickTimers", DNG + "TickTimers", fields(DNG + "TickTimers", "phase", "maxorTicks", "stormTicks", "goldorTicks", "termStartLeft", "lightningAt", "gigaAt", "necronDpsAt", "fireFreezeTime")),
        Probe("odin.priv", "TerminalTimes", TERM + "TermTimes", fields(TERM + "TermTimes", "completed", "times", "gateBlown", "sectionTimer", "phaseTimer") + f(TERM + "TermTimes", "currentTick", true)),
        Probe("odin.priv", "Relics", DNG + "Relics", fields(DNG + "Relics", "currentRelic", "relicPlaceTick", "p5Ticks")),
        Probe("odin.priv", "LividSolver", BOSS + "LividSolver", listOf(M("currentLivid") { (Reflect.field(BOSS + "LividSolver", "currentLivid") as? Enum<*>)?.name }, M("lividEntity") { Reflect.field(BOSS + "LividSolver", "currentLivid")?.let { Reflect.field(it, "entity") } }, f(BOSS + "LividSolver", "invulnTime"))),
        Probe("odin.priv", "SpiritBear", BOSS + "SpiritBear", fields(BOSS + "SpiritBear", "timer", "kills")),
        Probe("odin.priv", "TerracottaTimer", BOSS + "TerracottaTimer", fields(BOSS + "TerracottaTimer", "terracottaSpawning")),
        Probe("odin.bloodcamp", "BloodCamp", DUNGEON + "BloodCamp", fields(DUNGEON + "BloodCamp", "currentWatcherEntity", "firstSpawns", "moveTimeSeconds", "startTime") + f(DUNGEON + "BloodCamp", "currentTickTime", true) + M("entityDataMap") {
            (Reflect.field(DUNGEON + "BloodCamp", "entityDataMap") as? Map<*, *>)?.entries?.toList()?.map { (e, d) ->
                linkedMapOf("eid" to (e as? Entity)?.id, "start" to d?.let { Reflect.field(it, "startVector") }, "last" to d?.let { Reflect.field(it, "lastPosition") }, "started" to d?.let { Reflect.field(it, "started") }, "firstSpawns" to d?.let { Reflect.field(it, "firstSpawns") }, "deltaHistory" to d?.let { Reflect.field(it, "deltaHistory") })
            }
        }),
        Probe("odin.p3", "ArrowAlign", DEV + "Devices", fields(DEV + "DevArrowAlign", "recentClickTimestamps", "clicksRemaining", "currentFrameRotations", "targetSolution")),
        Probe("odin.p3", "ArrowsDevice", DEV + "Devices", fields(DEV + "DevArrows", "markedPositions", "targetPosition", "isDeviceComplete", "optimalAimPositions")),
        Probe("odin.p3", "InactiveWaypoints", TERM + "TermStatus", fields(TERM + "TermStatus", "inactive", "section", "terminals", "levers", "device", "gate", "isComplete", "firstInSection", "lastCompleted")),
        Probe("odin.p3", "SimonSays", DEV + "Devices", fields(DEV + "DevSimonSays", "clickInOrder", "clickNeeded", "startClickCounter")),
        Probe("odin.p3", "BreakerDisplay", DNG + "Dungeonbreaker", fields(DNG + "Dungeonbreaker", "charges", "maxCharges")),
        Probe("odin.special", "SpecialColumn", null, listOf(M("openedSpecialRooms") { SpecialColumn.openedSpecialRooms.toList().map { runCatching { it.name }.getOrNull() ?: "?" } }, M("discoveredFullSpecialColumn") { SpecialColumn.discoveredFullSpecialColumn }, M("columnRoomCount") { SpecialColumn.columnRoomCount }, M("discovered1x1s") { SpecialColumn.discovered1x1s }, M("column") { SpecialColumn.column })),
        Probe("room.wp", "SecretClicked", DUNGEON + "SecretClicked", fields(DUNGEON + "SecretClicked", "clickedSecretsList")),
        Probe("odin.endstats", "ExtraStats", BOSS + "ExtraStats", fields(BOSS + "ExtraStats", "extraStats")),
    )
    @Volatile private var sessionSeen: RecorderSession? = null; private val unavailable = HashSet<String>(); private var clocksDue = true
    private var lastClocksMs = 0L; private var lastConnected: Boolean? = null; private var lastPaul: Boolean? = null; private val labels = HashMap<String, String>()
    private val on: Boolean get() = Rec.active && runCatching { DungeonRecorder.odinInternals }.getOrDefault(false)
    fun install() {
        on<TickEvent.End>(priority = Int.MIN_VALUE) { if (on) DevgineerClient.safely("recorder odin internals") { tick() } }
        on<LevelEvent.Load> { clocksDue = true }
        on<RoomEnterEvent>(priority = Int.MIN_VALUE) { if (on) DevgineerClient.safely("recorder odin sync room") { syncOut("room_enter", room) } }
        on<SecretsUpdateEvent>(priority = Int.MIN_VALUE) { if (on) DevgineerClient.safely("recorder odin sync secrets") { syncOut("secrets_update", room, foundSecrets) } }
        EventBus.subscribe(this)
    }
    private fun tick() {
        val s = Rec.session; if (s !== sessionSeen) { sessionSeen = s; unavailable.clear(); labels.clear(); lastConnected = null; lastPaul = null; clocksDue = true; roomDb() }
        for (p in probes) runProbe(p); splits(); roomWaypoints(); labels(); sync()
        val now = System.currentTimeMillis(); if (clocksDue || now - lastClocksMs >= 60_000) { clocksDue = false; lastClocksMs = now; clocks() }
    }
    private fun runProbe(p: Probe) {
        if (p.module != null && Reflect.moduleEnabled(p.module) == false) return
        val parts = p.members.mapNotNull { m ->
            try { Part(m.name, value(m.read()), m.ticking) }
            catch (u: Reflect.Unavailable) { missing(p.mod, u.field); null }
            catch (t: Throwable) { Part(m.name, StringBuilder().also { PacketJson.error(it, t) }.toString(), m.ticking) }
        }
        val (body, key) = compose(p.mod, parts); if (Rec.changed("odin.priv:${p.kind}:${p.mod}", key)) Rec.emit(p.kind, body)
    }
    private fun missing(mod: String, field: String) { if (unavailable.add("$mod.$field")) Rec.emit("odin.priv", "\"mod\":${oq(mod)},\"unavailable\":${oq(field)}") }
    private fun splits() {
        val rows = try { SplitsManager.currentRows().toList() } catch (_: Throwable) { missing("SplitsManager", "currentRows"); return }
        val key = rows.joinToString(",") { if (it.isCurrent) "${it.name}|cur" else "${it.name}|${it.time}|${it.tickTime}" }
        if (Rec.changed("odin.priv:splits", key)) Rec.emit("odin.splits", "\"rows\":${rows.joinToString(",", "[", "]") { "[${oq(it.name)},${it.time},${it.tickTime},${it.isCurrent}]" }},\"cols\":[\"name\",\"time\",\"tickTime\",\"current\"]")
    }
    private fun roomWaypoints() {
        for (r in runCatching { DungeonScan.rooms.toList() }.getOrNull() ?: return) {
            val wps = runCatching { r.waypoints.toList() }.getOrNull()?.takeIf { it.isNotEmpty() } ?: continue
            val name = runCatching { r.name }.getOrNull() ?: "?"
            val body = J(64 + wps.size * 48).s("room", name).s("core", r.topLeft.toString()).arr("wps", wps) { sb, w ->
                val mark = sb.length; try {
                    sb.append("{\"pos\":"); PacketJson.write(sb, w.blockPos, 0); sb.append(",\"title\":"); RichJson.str(sb, w.title)
                    sb.append(",\"type\":"); RichJson.str(sb, w.type?.name); sb.append(",\"clicked\":").append(w.isClicked).append(",\"secret\":").append(runCatching<Boolean> { w.isSecret }.getOrNull()).append('}')
                } catch (t: Throwable) { sb.setLength(mark); PacketJson.error(sb, t) }
            }.toString()
            if (Rec.changed("odin.priv:wp:$name:${r.topLeft}", body)) Rec.emit("room.wp", body)
        }
    }
    private fun labels() {
        fun label(key: String, eid: Int?, extra: String = "") { val v = "$eid$extra"; if (labels[key] != v) { labels[key] = v; Rec.emit("label", "\"by\":\"odin\",\"label\":${oq(key)},\"eid\":$eid$extra") } }
        runCatching { label("watcher", (Reflect.field(DUNGEON + "BloodCamp", "currentWatcherEntity") as? Entity)?.id) }
        runCatching { val livid = Reflect.field(BOSS + "LividSolver", "currentLivid"); label("livid", (livid?.let { Reflect.field(it, "entity") } as? Entity)?.id, ",\"livid\":${oq((livid as? Enum<*>)?.name)}") }
        runCatching { val h = DragonCheck.dragonHealthMap; for (d in WitherDragonsEnum.entries) { val u = d.entityUUID; label("dragon:${d.name}", u?.let { (h[it]?.first as? Entity)?.id }, ",\"uuid\":${oq(u?.toString())}") } }
    }
    private fun sync() {
        val socket = try { DungeonMap.syncSocket } catch (_: Throwable) { missing("DungeonMap", "syncSocket"); return }
        try { val cur = Reflect.field(socket, "onMessageFunc"); @Suppress("UNCHECKED_CAST") if (cur !is SyncTap) socket.onMessage(SyncTap(cur as? Function1<String, Unit>)) }
        catch (u: Reflect.Unavailable) { missing("WebSocketConnection", u.field) }
        runCatching { socket.connected }.getOrNull()?.let { c -> if (c != lastConnected) { lastConnected = c; Rec.emit("odin.sync.state", "\"connected\":$c") } }
        PaulScore.real()?.let { p -> if (p != lastPaul) { lastPaul = p; Rec.emit("odin.paul", "\"paul\":$p") } }
    }
    private class SyncTap(val inner: Function1<String, Unit>?) : (String) -> Unit {
        override fun invoke(msg: String) {
            try { if (on) Rec.emit("odin.sync", "\"dir\":\"in\",\"msg\":${oq(msg)}") } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder odin sync failed", t) }
            inner?.invoke(msg)
        }
    }
    private fun syncOut(ev: String, room: DungeonRoom?, found: Int? = null) {
        val json = room?.let { runCatching { WebUtils.gson.toJson(it) }.getOrElse { t -> "!$t" } }
        val conn = runCatching { DungeonMap.syncSocket.connected }.getOrNull()
        Rec.emit("odin.sync", J().s("dir", "out").s("ev", ev).b("connected", conn).apply { if (found != null) n("found", found) }.s("room", room?.let { runCatching { it.name }.getOrNull() ?: "?" }).s("msg", json).toString())
    }
    private fun roomDb() {
        val cores = runCatching { DungeonScan.roomCores.size }.getOrNull(); val session = Rec.session ?: return
        Thread({
            DevgineerClient.safely("recorder odin roomdb") {
                val path = FabricLoader.getInstance().getModContainer("engineerclient").flatMap { it.findPath("assets/engineerclient/rooms.json") }.orElse(null)
                val bytes = path?.let { runCatching { Files.readAllBytes(it) }.getOrNull() }
                val count = bytes?.let { runCatching { JsonParser.parseString(String(it, Charsets.UTF_8)).let { j -> if (j.isJsonArray) j.asJsonArray.size() else if (j.isJsonObject) j.asJsonObject.size() else null } }.getOrNull() }
                if (Rec.session === session) Rec.emit("odin.roomdb", "\"sha1\":${oq(bytes?.let { sha1(it) })},\"bytes\":${bytes?.size},\"count\":$count,\"cores\":$cores")
            }
        }, "dc-recorder-roomdb").apply { isDaemon = true }.start()
    }
    private fun clocks() {
        fun r(read: () -> Any?) = try { value(read()) } catch (_: Throwable) { "null" }
        Rec.emit("odin.clocks", "\"splits\":${r { Reflect.field("com.adm.utils.skyblock.SplitsManager", "tickCounter") }},\"terminalTimes\":${r { Reflect.field(TERM + "TermTimes", "currentTick") }},\"witherDragons\":${r { WitherDragons.currentTick }},\"bloodCamp\":${r { Reflect.field(DUNGEON + "BloodCamp", "currentTickTime") }}")
    }
    internal fun compose(mod: String, parts: List<Part>): Pair<String, String> {
        val body = StringBuilder(64).append("\"mod\":").append(oq(mod)); val key = StringBuilder(64)
        for (p in parts) { body.append(',').append(oq(p.name)).append(':').append(p.json); if (!p.ticking) key.append(p.name).append('=').append(p.json).append(';') }
        return body.toString() to key.toString()
    }
    internal fun value(v: Any?) = StringBuilder().also { value(it, v, 0) }.toString()
    private fun value(sb: StringBuilder, v: Any?, depth: Int) {
        if (depth > 12) { PacketJson.write(sb, v, depth); return }
        when (v) {
            null -> sb.append("null"); is Entity -> sb.append("{\"eid\":").append(v.id).append('}')
            is Map<*, *> -> { sb.append('{'); v.entries.toList().forEachIndexed { i, (k, x) -> if (i > 0) sb.append(','); PacketJson.str(sb, key(k)); sb.append(':'); element(sb, x, depth + 1) }; sb.append('}') }
            is Iterable<*> -> list(sb, v.toList(), depth); is Array<*> -> list(sb, v.toList(), depth)
            is Pair<*, *> -> list(sb, listOf(v.first, v.second), depth); is Triple<*, *, *> -> list(sb, listOf(v.first, v.second, v.third), depth)
            else -> PacketJson.write(sb, v, depth)
        }
    }
    private fun list(sb: StringBuilder, items: List<*>, depth: Int) = RichJson.arr(sb, items) { o, x -> element(o, x, depth + 1) }
    private fun element(sb: StringBuilder, v: Any?, depth: Int) { val m = sb.length; try { value(sb, v, depth) } catch (t: Throwable) { sb.setLength(m); PacketJson.error(sb, t) } }
    internal fun key(k: Any?) = when (k) { null -> "null"; is Entity -> k.id.toString(); is Vec3i -> "${k.x},${k.y},${k.z}"; is Enum<*> -> k.name; else -> k.toString() }
    internal fun sha1(b: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(b))
}
