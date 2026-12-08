package com.engineerclient.pov

import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.terminals.*
import com.google.gson.*
import net.minecraft.client.Minecraft
import net.minecraft.client.player.LocalPlayer
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.item.*
import net.minecraft.world.phys.Vec3
import java.net.*
import java.net.http.*
import java.nio.ByteBuffer
import java.time.Duration
import java.util.*
import java.util.concurrent.*

object PoseShare {
    private const val SITE = "undonecoffee.com"; private const val TICK_NS = 50_000_000L
    private const val D_TICK = PoseWire.D_TICK; private const val D_LOOK = PoseWire.D_LOOK
    private const val R_DATA = 5; private const val R_ACK = 6; private const val R_RESEND_MS = 100L; private const val R_GIVE_UP_MS = 750L
    private const val STALE_NS = PoseTrack.STALE_NS; private const val GUI_STALE_NS = 3_000_000_000L
    private val LOBBY = Regex("[A-Za-z0-9]{1,24}"); private val CHALLENGE = Regex("[0-9a-f]{40}")
    private val STARTS_WITH = Regex("^What starts with: '([A-Za-z])'\\?$"); private val SELECT = Regex("^Select all the ([\\w ]+) items!$")

    private val mc get() = Minecraft.getInstance()
    private val http: HttpClient = HttpClient.newHttpClient()
    @Volatile var frameNs = 16_666_666L; @Volatile var watching = false; @Volatile var sharing = true
    @Volatile var optimize = true; @Volatile var skipTiny = true; @Volatile var debug = false

    @Volatile private var socket: WebSocket? = null; @Volatile private var ready = false; @Volatile private var wanted = false; @Volatile private var connecting = false
    private var sending: CompletableFuture<*> = CompletableFuture.completedFuture(null)
    private var room: String? = null; @Volatile private var retryAt = 0L; private var backoff = 2_000L; private var seq = 0
    @Volatile private var sentParty: List<String> = emptyList(); private var sentEntries: List<String> = emptyList()
    @Volatile private var partyAt = 0L; private var lastPing = 0L; private var wasSwinging = false
    private var guiFrame: ByteArray? = null; private var guiAt = 0L; private var sentWatch = false; private var watchAt = 0L
    private val own = PoseWire.Sender(); private var wasWanted = false; @Volatile private var mySlot = 0; @Volatile private var relayExtras: Set<Int> = emptySet()

    private val turn = TurnLink({ s, k, b -> EngineerClient.safely("pose turn") { direct(s, k, b) } }, { EngineerClient.logger.info("[pose share] $it") },
        anyOrder = setOf(D_TICK, D_LOOK, R_DATA, R_ACK))
    @Volatile private var turnOffered = false; @Volatile private var creds: Pair<String, String>? = null
    private var credsAskedAt = 0L; private var turnAddr = ""; private var sentAddr = ""; private var addrAt = 0L; @Volatile private var colo = ""
    private val viaTurn = ConcurrentHashMap<Int, Boolean>(); @Volatile private var fastSlots: Set<Int> = emptySet()
    private val quick = ConcurrentHashMap<Int, PoseWire.Route>(); private val roster = ConcurrentHashMap<Int, String>()
    private val subjects = ConcurrentHashMap<Int, String>(); @Volatile private var teammates: Set<String> = emptySet()
    private val pings = ConcurrentHashMap<Int, Long>(); @Volatile var rttMs = -1.0; private set

    val sharingCount get() = roster.size; val linkedCount get() = roster.size; val linkedNames: Collection<String> get() = roster.values; val connected get() = ready
    fun relayTakes(kind: Int) = kind in relayExtras
    private fun isExtra(kind: Int) = kind == 7 || kind == 8 || kind in 13..15

    class Gui(val type: TerminalTypes, val extra: Int, val solution: IntArray, val at: Long)
    class Grid(val rows: Int, val cols: Int, val startRow: Int, val startCol: Int, val maxCells: Int) {
        operator fun contains(slot: Int) = (slot / 9 - startRow) in 0 until rows && (slot % 9 - startCol) in 0 until cols
    }
    val GRIDS = mapOf(
        TerminalTypes.PANES to Grid(3, 5, 1, 2, 15), TerminalTypes.RUBIX to Grid(3, 3, 1, 3, 9),
        TerminalTypes.NUMBERS to Grid(2, 7, 1, 1, 14), TerminalTypes.STARTS_WITH to Grid(3, 7, 1, 1, 10),
        TerminalTypes.SELECT to Grid(4, 7, 1, 1, 14), TerminalTypes.MELODY to Grid(5, 9, 0, 0, 3),
    )

    private val tracks = ConcurrentHashMap<String, PoseTrack>()
    class Pose(val pos: Vec3, val yaw: Float, val pitch: Float, val item: ItemStack, val swingAt: Long, val sneaking: Boolean, val via: String?, val direct: Boolean, val delayMs: Int, val bufferNs: Long, val timed: Boolean)

    fun pose(name: String, now: Long): Pose? {
        val d = tracks[name.lowercase()]?.drawn(now) ?: return null
        val item = BuiltInRegistries.ITEM.byId(d.item).takeIf { d.item != 0 && it !== Items.AIR }?.let { ItemStack(it) } ?: ItemStack.EMPTY
        return Pose(d.pos, d.yaw, d.pitch, item, d.swingAt, d.sneaking, d.via, d.direct, d.delayMs + (if (!d.direct && rttMs > 0) (rttMs / 2).toInt() else 0), d.bufferNs, d.timed)
    }
    fun gui(name: String, now: Long) = tracks[name.lowercase()]?.gui?.takeIf { now - it.at < GUI_STALE_NS }

    fun tick() {
        val lobby = LocationUtils.lobbyId?.takeIf { DungeonUtils.inDungeons && LOBBY.matches(it) }; val me = mc.player
        val team = DungeonUtils.dungeonTeammates
        if (team.isEmpty()) { if (teammates.isNotEmpty()) teammates = emptySet() }
        else if (team.size != teammates.size || team.any { it.name.lowercase() !in teammates }) teammates = team.mapTo(HashSet(team.size * 2)) { it.name.lowercase() }
        ids = idsNow()
        if (lobby == null || me == null) { if (room != null || socket != null) close(); return }
        if (lobby != room) { close(); room = lobby }
        if (socket == null) { if (!connecting && System.currentTimeMillis() >= retryAt) connect(lobby); return }
        if (!ready) return
        seq++; val nowMs = System.currentTimeMillis(); val now = System.nanoTime()
        if (debug && nowMs - dbgLogAt > 10_000) debugLines()

        val party = partyNow()
        if (party.map { it.second } != sentEntries && nowMs - partyAt > 2100) {
            sendText(JsonObject().apply { addProperty("t", "p"); add("p", JsonArray().apply { party.forEach { add(it.second) } }) }.toString())
            sentParty = party.map { it.first }; sentEntries = party.map { it.second }; partyAt = nowMs
        }
        if (watching) watchAt = nowMs
        val watch = watching || nowMs - watchAt < 1500
        if (watch != sentWatch) { sentWatch = watch; sendBinary(byteArrayOf(5, if (watch) 1 else 0)) }
        turnTick(nowMs); reliableTick(nowMs)
        if (nowMs - lastPing > (if (wanted || watch) 2000 else 30_000)) {
            lastPing = nowMs; val n = (nowMs and 0x7FFFFFFF).toInt(); pings[n] = now; sendBinary(ByteBuffer.allocate(5).put(0).putInt(n).array())
        }
        val swung = me.isSwinging && !wasSwinging; wasSwinging = me.isSwinging
        if (sharing && seq % 10 == 0) shareRooms(nowMs)

        val term = TerminalUtils.currentTerm; val grid = term?.let { GRIDS[it.type] }
        if (sharing && term != null && grid != null && me.containerMenu !== me.inventoryMenu) {
            val title = mc.gui.screen()?.title?.string ?: ""
            val extra = when (term.type) {
                TerminalTypes.STARTS_WITH -> STARTS_WITH.find(title)?.groupValues?.get(1)?.uppercase()?.get(0)?.minus('A') ?: 0
                TerminalTypes.SELECT -> SELECT.find(title)?.groupValues?.get(1)?.replace("SILVER", "LIGHT GRAY", ignoreCase = true)
                    ?.let { c -> DyeColor.entries.find { it.name.replace("_", " ").equals(c, true) }?.ordinal } ?: 0
                else -> 0
            }
            val sol = solutionFor(term.type, grid, term.solution)
            val f = ByteArray(4 + sol.size).apply { this[0] = 3; this[1] = term.type.ordinal.toByte(); this[2] = extra.toByte(); this[3] = sol.size.toByte(); sol.forEachIndexed { i, s -> this[4 + i] = s.toByte() } }
            if (!f.contentEquals(guiFrame) || nowMs - guiAt > 1000) { guiFrame = f; guiAt = nowMs; sendDual(f, true) }
        } else if (guiFrame != null) { guiFrame = null; sendDual(byteArrayOf(4), true) }

        if (!wanted || !sharing) { wasWanted = false; return }
        if (!wasWanted) { wasWanted = true; own.selfAt = 0L; guiAt = 0L }
        val flags = (if (swung) 1 else 0) or (if (me.isShiftKeyDown) 2 else 0)
        val frame = pose(1, -1, 0, me.x, me.y, me.z, me.yRot, me.xRot, flags, me.mainHandItem)
        val fast = fastSlots; val direct = if (fast.isNotEmpty()) tickDirect(me, flags, now, fast) else emptySet()
        for (f in own.relayFrames(frame, now, !direct.containsAll(roster.keys))) sendBinary(f)

        val sharers = roster.values.toSet(); val level = mc.level ?: return
        for ((i, name) in sentParty.withIndex()) if (name !in sharers) {
            val p = level.players().firstOrNull { it.gameProfile.name().equals(name, ignoreCase = true) } ?: continue
            sendBinary(pose(2, i, 0, p.x, p.y, p.z, p.yHeadRot, p.xRot, if (PosePov.swungSince(p.id, now - TICK_NS)) 1 else 0, p.mainHandItem))
        }
    }

    fun frameSafely() = EngineerClient.safely("pose share frame") { frame() }
    fun frame() {
        if (!ready || !wanted || !sharing || !turn.ready) return; val fast = fastSlots; if (fast.isEmpty()) return
        val me = mc.player ?: return; val bodies = own.look(System.nanoTime(), msNow(), me.yRot, me.xRot, frameNs, skipTiny) ?: return
        for (b in bodies) turn.broadcast(D_LOOK, b, fast)
    }
    private fun msNow() = (System.nanoTime() / 1_000_000).toInt() and 0xFFFF

    private fun tickDirect(me: LocalPlayer, flags: Int, now: Long, to: Set<Int>): Set<Int> {
        if (!turn.ready) return emptySet()
        val item = if (me.mainHandItem.isEmpty) 0 else BuiltInRegistries.ITEM.getId(me.mainHandItem.item)
        val bodies = own.tick(now, msNow(), me.x, me.y, me.z, me.yRot, me.xRot, flags, item) ?: return to.filterTo(HashSet()) { turn.sure(it) }
        var out = emptySet<Int>(); for (b in bodies) out = turn.broadcast(D_TICK, b, to); return out
    }

    private fun sendDual(frame: ByteArray, allowRelay: Boolean): Int {
        val direct = turn.broadcast(PoseWire.turnKind(frame[0].toInt()), frame.copyOfRange(1, frame.size), fastSlots)
        if (allowRelay && !direct.containsAll(roster.keys)) sendBinary(frame)
        return direct.size
    }

    private val extraReaders = ConcurrentHashMap<Int, (String, ByteBuffer) -> Unit>()
    fun onExtra(kind: Int, read: (String, ByteBuffer) -> Unit) { require(isExtra(kind)) { "kind $kind isn't free for extras" }; extraReaders[kind] = read }
    fun shareExtra(frame: ByteArray) = if (!ready || roster.isEmpty()) 0 else sendDual(frame, relayTakes(frame[0].toInt() and 255))

    private class Reliable(val frame: ByteArray, val done: ((Set<String>) -> Unit)?, val at: Long) { val waiting = HashMap<Int, Int>(); val got = HashSet<String>(); var sentAt = 0L }
    private val reliables = ArrayList<Reliable>(); private val rSeq = HashMap<Int, Int>(); private val rSeen = ConcurrentHashMap<Int, LinkedHashSet<Int>>(); private val random = Random()

    fun shareReliable(frame: ByteArray, done: ((Set<String>) -> Unit)? = null) {
        if (!ready || roster.isEmpty()) { done?.invoke(emptySet()); return }
        val r = Reliable(frame, done, System.currentTimeMillis()); val fast = fastSlots; val relay = relayTakes(frame[0].toInt() and 255); var viaRelay = false
        synchronized(reliables) {
            for ((slot, name) in roster) when {
                slot in fast -> { val q = ((rSeq[slot] ?: random.nextInt(65536)) + 1) and 0xFFFF; rSeq[slot] = q; r.waiting[slot] = q }
                relay -> { viaRelay = true; r.got += name }
            }
            if (r.waiting.isNotEmpty()) reliables += r
        }
        if (viaRelay) sendBinary(frame); if (r.waiting.isEmpty()) done?.invoke(r.got) else resend(r, r.at)
    }

    private fun resend(r: Reliable, nowMs: Long) {
        r.sentAt = nowMs
        for ((slot, q) in synchronized(reliables) { r.waiting.entries.map { it.key to it.value } }) {
            val pkt = ByteArray(2 + r.frame.size); pkt[0] = (q shr 8).toByte(); pkt[1] = q.toByte(); System.arraycopy(r.frame, 0, pkt, 2, r.frame.size)
            turn.broadcast(R_DATA, pkt, setOf(slot))
        }
    }

    private fun reliableTick(nowMs: Long) {
        val over = ArrayList<Reliable>(); val again = ArrayList<Reliable>()
        synchronized(reliables) {
            val it = reliables.iterator()
            while (it.hasNext()) {
                val r = it.next(); r.waiting.keys.retainAll(roster.keys)
                if (r.waiting.isEmpty() || nowMs - r.at > R_GIVE_UP_MS) { it.remove(); over += r } else if (nowMs - r.sentAt >= R_RESEND_MS) again += r
            }
        }
        for (r in again) resend(r, nowMs)
        for (r in over) {
            val left = synchronized(reliables) { r.waiting.keys.mapNotNull { roster[it] }.also { r.waiting.clear() } }
            if (left.isNotEmpty() && relayTakes(r.frame[0].toInt() and 255)) { sendBinary(r.frame); r.got += left }
            r.done?.let { d -> EngineerClient.safely("pose share reliable") { d(r.got) } }
        }
    }

    private fun acked(slot: Int, q: Int) {
        val r = synchronized(reliables) {
            val r = reliables.firstOrNull { it.waiting[slot] == q } ?: return
            r.waiting.remove(slot); roster[slot]?.let { r.got += it }; if (r.waiting.isNotEmpty()) return; reliables.remove(r); r
        }
        r.done?.let { d -> EngineerClient.safely("pose share reliable") { d(r.got) } }
    }

    private fun reliable(slot: Int, sender: String, body: ByteArray) {
        if (body.size < 3) return; turn.broadcast(R_ACK, body.copyOf(2), setOf(slot))
        val q = ((body[0].toInt() and 255) shl 8) or (body[1].toInt() and 255)
        val seen = rSeen.getOrPut(slot) { LinkedHashSet() }
        val fresh = synchronized(seen) { seen.add(q).also { if (seen.size > 256) seen.remove(seen.first()) } }
        val kind = body[2].toInt() and 255; if (fresh && isExtra(kind)) extraReaders[kind]?.invoke(sender, ByteBuffer.wrap(body, 3, body.size - 3).slice())
    }

    private fun dropReliables() {
        val all = synchronized(reliables) { reliables.toList().also { reliables.clear(); rSeq.clear() } }; rSeen.clear()
        for (r in all) r.done?.let { d -> EngineerClient.safely("pose share reliable") { d(r.got) } }
    }

    private fun turnTick(nowMs: Long) {
        turn.myRelayMs = if (rttMs > 0) (rttMs / 2).toInt() else -1; val c = creds
        if (turnOffered && roster.isNotEmpty() && (c == null || turn.needsCredentials) && nowMs - credsAskedAt > 301_000L) { credsAskedAt = nowMs; sendText("""{"t":"tc"}""") }
        if (c != null && !turn.needsCredentials) turn.start(c.first, c.second, mySlot)
        turn.tick { turnAddr = it }
        if (turnAddr != sentAddr && nowMs - addrAt > 3100) { sentAddr = turnAddr; addrAt = nowMs; sendText(JsonObject().apply { addProperty("t", "e"); addProperty("a", turnAddr) }.toString()) }
        val now = System.currentTimeMillis()
        for (slot in roster.keys) {
            val p = turn.peer(slot)
            val q = quick.getOrPut(slot) { PoseWire.Route() }.update(now, p?.let { it.rttMs / 2 } ?: -1.0, p?.let { relayPathMs(it) } ?: -1.0)
            val live = p != null && p.bound && p.live(now); val via = PoseWire.viaTurn(q, live, optimize)
            if (viaTurn[slot] == true && !via && live) turn.broadcast(PoseWire.D_ROUTE, byteArrayOf(0), setOf(slot))
            viaTurn[slot] = via
        }
        viaTurn.keys.retainAll(roster.keys); quick.keys.retainAll(roster.keys); fastSlots = viaTurn.entries.filter { it.value }.mapTo(HashSet()) { it.key }
    }

    private fun relayPathMs(p: TurnLink.Peer) = if (rttMs > 0 && p.theirRelayMs >= 0) rttMs / 2 + p.theirRelayMs else -1.0

    private fun solutionFor(type: TerminalTypes, grid: Grid, solution: List<Int>): List<Int> {
        val counts = HashMap<Int, Int>(); val out = ArrayList<Int>()
        for (s in solution) {
            if (s !in grid) continue; val n = (counts[s] ?: 0) + 1
            if (n > (if (type == TerminalTypes.RUBIX) 4 else 1) || (n == 1 && counts.size >= grid.maxCells)) continue
            counts[s] = n; out += s; if (out.size >= 35) break
        }
        return out
    }

    private fun pose(kind: Int, index: Int, age: Int, x: Double, y: Double, z: Double, yaw: Float, pitch: Float, flags: Int, held: ItemStack) =
        PoseWire.relay(kind, index, age, seq, x, y, z, yaw, pitch, flags, rttMs, if (held.isEmpty) 0 else BuiltInRegistries.ITEM.getId(held.item))

    private val version by lazy {
        net.fabricmc.loader.api.FabricLoader.getInstance().getModContainer("engineerclient").map { it.metadata.version.friendlyString }.orElse("dev")
            .replace(Regex("[^\\w.+-]"), "").take(64).ifEmpty { "dev" }
    }

    private fun connect(lobby: String) {
        connecting = true
        http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
            .buildAsync(URI.create("wss://$SITE/pose/api/$lobby?v=${URLEncoder.encode(version, Charsets.UTF_8)}"), Listener(lobby))
            .whenComplete { _, err -> connecting = false; if (err != null) { problem("couldn't connect: ${err.cause?.message ?: err.message}"); retryLater() } }
    }

    private fun opened(ws: WebSocket, lobby: String) {
        if (room != lobby) { runCatching { ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye") }; return }
        sending = CompletableFuture.completedFuture(null); ready = false; wanted = false; sentWatch = false; guiFrame = null; own.forgetRelay()
        stopTurn(); dropReliables(); roster.clear(); subjects.clear(); sentParty = emptyList(); sentEntries = emptyList(); partyAt = 0L; socket = ws
    }

    private var lastProblem: String? = null
    private fun problem(what: String) { if (what != lastProblem) { lastProblem = what; EngineerClient.logger.warn("[pose share] $what") } }
    private val eids = HashMap<String, Int>(); @Volatile private var ids: Map<String, String> = emptyMap()

    private fun idsNow(): Map<String, String> {
        val level = mc.level ?: return emptyMap(); val names = teammates
        if (names.isEmpty()) { if (eids.isNotEmpty()) eids.clear(); return if (ids.isEmpty()) ids else emptyMap() }
        var changed = eids.keys.retainAll(names)
        for (p in level.players()) { val n = p.gameProfile.name().lowercase(); if (n in names && eids.put(n, p.id) != p.id) changed = true }
        return if (!changed && ids.size == eids.size) ids else eids.entries.associate { (n, id) -> "$n:$id" to n }
    }

    private fun partyNow(): List<Pair<String, String>> {
        val me = mc.user.name.lowercase()
        return DungeonUtils.dungeonTeammates.mapNotNull { val n = it.name.lowercase(); if (n == me) null else eids[n]?.let { id -> n to "$n:$id" } }.take(6)
    }

    private fun signIn(ws: WebSocket) {
        val me = mc.player ?: return; val party = partyNow()
        sentParty = party.map { it.first }; sentEntries = party.map { it.second }; partyAt = System.currentTimeMillis()
        if (socket === ws) sendText(JsonObject().apply { addProperty("t", "a"); addProperty("u", "${me.name.string.lowercase()}:${me.id}"); add("p", JsonArray().apply { party.forEach { add(it.second) } }) }.toString())
    }

    private fun retryLater(minMs: Long = 0L) {
        socket = null; ready = false; wanted = false; dropReliables()
        retryAt = System.currentTimeMillis() + maxOf(backoff, minMs) + (Math.random() * 1000).toLong(); backoff = (backoff * 2).coerceAtMost(60_000L)
    }

    fun close() {
        val ws = socket; eids.clear(); socket = null; ready = false; wanted = false; room = null
        roster.clear(); subjects.clear(); tracks.clear(); guiFrame = null; sentWatch = false
        stopTurn(); dropReliables(); runCatching { ws?.sendClose(WebSocket.NORMAL_CLOSURE, "bye") }
    }

    private fun stopTurn() { turn.stop(); creds = null; credsAskedAt = 0L; turnAddr = ""; sentAddr = ""; viaTurn.clear(); fastSlots = emptySet(); quick.clear() }
    private fun sendText(text: String) { val ws = socket ?: return; synchronized(this) { sending = sending.handle { _, _ -> Unit }.thenCompose { ws.sendText(text, true) } } }
    private fun sendBinary(bytes: ByteArray) { val ws = socket ?: return; synchronized(this) { sending = sending.handle { _, _ -> Unit }.thenCompose { ws.sendBinary(ByteBuffer.wrap(bytes), true) } } }

    private fun onText(ws: WebSocket, text: String) {
        val m = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull() ?: return
        when (m["t"]?.asString) {
            "c" -> m["s"]?.asString?.takeIf { CHALLENGE.matches(it) }?.let { mc.execute { EngineerClient.safely("pose share") { signIn(ws) } } }
            "ok" -> {
                ready = true; backoff = 2_000L; lastProblem = null; mySlot = m["slot"]?.asInt ?: 0; turnOffered = m["turn"]?.asBoolean == true
                colo = m["colo"]?.asString?.filter { it in 'A'..'Z' }?.take(8) ?: ""
                relayExtras = m["x"]?.takeIf { it.isJsonArray }?.asJsonArray?.mapNotNull { runCatching { it.asInt }.getOrNull() }?.toSet() ?: emptySet()
                EngineerClient.logger.info("[pose share] signed in (slot $mySlot)")
            }
            "w" -> wanted = m["w"]?.asInt == 1
            "tc" -> { val u = m["u"]?.asString ?: return; val p = m["p"]?.asString ?: return; if (u.length in 1..512 && p.length in 1..512) creds = u to p }
            "pe" -> m["s"]?.asInt?.let { s -> if (roster.containsKey(s)) turn.add(s, m["a"]?.asString ?: return, m["k"]?.asString ?: return) }
            "px" -> m["s"]?.asInt?.let { turn.remove(it) }
            "r" -> {
                roster.clear()
                m["m"]?.asJsonArray?.forEach { e -> val a = e.asJsonArray; val slot = a[0].asInt; val name = ids[a[1].asString] ?: return@forEach; if (slot in 1..255 && name in teammates) roster[slot] = name }
                turn.retain(roster.keys); rSeen.keys.retainAll(roster.keys)
            }
            "s" -> { val i = m["i"]?.asInt ?: return; val n = m["n"]?.asString?.let { ids[it] } ?: return; if (i in 1..255 && n in teammates) subjects[i] = n }
        }
    }

    private fun dispatch(kind: Int, sender: String, b: ByteBuffer, now: Long) = when (kind) {
        3 -> gui(sender, b, now); 4 -> if (!b.hasRemaining()) tracks[sender]?.gui = null else Unit
        9, PoseWire.D_ROOMS -> rooms(sender, b)
        else -> if (isExtra(kind)) extraReaders[kind]?.invoke(sender, b) else Unit
    }

    private fun onBinary(data: ByteBuffer) {
        val now = System.nanoTime()
        if (data.remaining() == 5 && data.get(data.position()).toInt() == 0) {
            data.get(); val sent = pings.remove(data.getInt()) ?: return
            val ms = (now - sent) / 1e6; rttMs = if (rttMs < 0) ms else rttMs * 0.7 + ms * 0.3; return
        }
        if (data.remaining() < 2) return
        val from = data.get().toInt() and 255; val sender = roster[from] ?: return
        when (val kind = data.get().toInt()) {
            1 -> if (data.remaining() == 19) heard(sender, null, from, now, false, false, PoseWire.readRelay(data), 0)
            2 -> if (data.remaining() == 21) {
                val subject = subjects[data.get().toInt() and 255] ?: return; val age = data.get().toInt() and 255
                if (subject != mc.user.name.lowercase()) heard(subject, sender, from, now, false, false, PoseWire.readRelay(data), age * 4)
            }
            else -> dispatch(kind, sender, data, now)
        }
    }

    fun direct(slot: Int, kind: Int, body: ByteArray) {
        val sender = roster[slot] ?: return; val now = System.nanoTime()
        when (kind) {
            D_TICK -> PoseWire.readTick(body)?.let { heard(sender, null, slot, now, true, true, it, 0) }
            D_LOOK -> PoseWire.readLook(body)?.let { heard(sender, null, slot, now, true, true, it, 0) }
            PoseWire.D_ROUTE -> if (body.size == 1) tracks[sender]?.turnLeft(now)
            R_DATA -> reliable(slot, sender, body)
            R_ACK -> if (body.size == 2) acked(slot, ((body[0].toInt() and 255) shl 8) or (body[1].toInt() and 255))
            else -> dispatch(kind, sender, ByteBuffer.wrap(body), now)
        }
    }

    private fun heard(name: String, via: String?, source: Int, now: Long, direct: Boolean, timed: Boolean, h: PoseWire.Heard, ageMs: Int) {
        if (name !in teammates || (h.pos != null && (h.pos.y < -64 || h.pos.y > 400))) return
        val delay = if (direct) turn.rttMs(source).let { if (it > 0) (it / 2).toInt() else 0 } else h.halfMs + ageMs
        tracks.getOrPut(name) { PoseTrack() }.heard(via, source, now, direct, timed, h.raw, h.pos, h.yaw, h.pitch, h.flags, h.item, delay)
    }

    private fun gui(sender: String, b: ByteBuffer, now: Long) {
        if (b.remaining() < 3) return
        val type = TerminalTypes.entries.getOrNull(b.get().toInt() and 255) ?: return; val grid = GRIDS[type] ?: return; val extra = b.get().toInt() and 255
        if ((type == TerminalTypes.STARTS_WITH && extra > 25) || (type == TerminalTypes.SELECT && extra >= DyeColor.entries.size) || (type != TerminalTypes.STARTS_WITH && type != TerminalTypes.SELECT && extra != 0)) return
        val n = b.get().toInt() and 255; if (n > 35 || (b.remaining() != n && b.remaining() != n + 2)) return
        val sol = IntArray(n) { b.get().toInt() and 255 }; if (solutionFor(type, grid, sol.asList()).size != n) return
        tracks.getOrPut(sender) { PoseTrack() }.gui = Gui(type, extra, sol, now)
    }

    private class Listener(private val lobby: String) : WebSocket.Listener {
        private val text = StringBuilder(); private var bin: ByteBuffer? = null; private var tooBig = false
        override fun onOpen(ws: WebSocket) { EngineerClient.safely("pose share") { opened(ws, lobby) }; ws.request(1) }
        override fun onText(ws: WebSocket, data: CharSequence, last: Boolean): CompletionStage<*>? {
            if (text.length + data.length <= 4096) text.append(data)
            if (last) { val whole = text.toString(); text.setLength(0); EngineerClient.safely("pose share") { onText(ws, whole) } }
            ws.request(1); return null
        }
        override fun onBinary(ws: WebSocket, data: ByteBuffer, last: Boolean): CompletionStage<*>? {
            val prev = bin
            if (prev == null && last && !tooBig) EngineerClient.safely("pose share") { onBinary(data) }
            else if (!tooBig) {
                if ((prev?.remaining() ?: 0) + data.remaining() > 512) tooBig = true
                else bin = ByteBuffer.allocate((prev?.remaining() ?: 0) + data.remaining()).apply { prev?.let { put(it) }; put(data); flip() }
                if (last && !tooBig) bin?.let { EngineerClient.safely("pose share") { onBinary(it) } }
            }
            if (last) { bin = null; tooBig = false }; ws.request(1); return null
        }
        override fun onClose(ws: WebSocket, statusCode: Int, reason: String): CompletionStage<*>? {
            if (socket !== ws) return null
            if (statusCode != WebSocket.NORMAL_CLOSURE) problem("closed by the relay: $statusCode")
            retryLater(when (statusCode) { 4002 -> 60_000L; 4001 -> 10_000L; 4005 -> 30_000L; else -> 0L }); return null
        }
        override fun onError(ws: WebSocket, error: Throwable) { if (socket === ws) { problem("socket error: ${error.message}"); retryLater() } }
    }

    private var dbgAt = 0L; private var dbgLogAt = 0L; private val dbgCounts = LongArray(5); private val dbgRates = DoubleArray(5)
    private val dbgArrivals = HashMap<String, Long>(); private val dbgPoseRate = HashMap<String, Double>()
    private val dbgTurnIn = HashMap<Int, Pair<Long, Long>>(); private val dbgLoss = HashMap<Int, Double>()
    private fun ms(v: Double) = if (v < 0) "?" else "%.0f ms".format(v)

    fun debugLines(): List<Pair<String, Int>> {
        val nowMs = System.currentTimeMillis(); val now = System.nanoTime()
        if (nowMs - dbgAt >= 1000) {
            val dt = if (dbgAt == 0L) 1.0 else (nowMs - dbgAt) / 1000.0; dbgAt = nowMs
            val counts = longArrayOf(turn.framesOut.get(), turn.bytesOut.get(), turn.bytesIn.get(), own.looksSent, own.looksSkipped)
            for (i in 0 until 5) { dbgRates[i] = (counts[i] - dbgCounts[i]) / dt; dbgCounts[i] = counts[i] }
            for ((name, t) in tracks) { val n = synchronized(t) { t.arrivals }; dbgPoseRate[name] = (n - (dbgArrivals[name] ?: n)) / dt; dbgArrivals[name] = n }
            for (slot in roster.keys) {
                val p = turn.peer(slot) ?: continue; val (in0, lost0) = dbgTurnIn[slot] ?: (p.framesIn to p.lost)
                val got = p.framesIn - in0; val lost = p.lost - lost0
                dbgLoss[slot] = if (got + lost > 0) lost * 100.0 / (got + lost) else 0.0; dbgTurnIn[slot] = p.framesIn to p.lost
            }
        }
        val grey = 0xFFB0B0B0.toInt(); val green = 0xFF60E080.toInt(); val yellow = 0xFFE0C040.toInt(); val red = 0xFFFF6060.toInt()
        val out = ArrayList<Pair<String, Int>>()
        out += when {
            socket == null -> "relay: offline" + (lastProblem?.let { " ($it)" } ?: "") to red; !ready -> "relay: signing in" to yellow
            else -> "relay: connected${if (colo.isNotEmpty()) " via $colo" else ""} · slot $mySlot · round trip ${ms(rttMs)} · ${roster.size} linked · ${if (wanted) "a teammate is watching" else "nobody watching"}" to green
        }
        out += when {
            !ready -> "TURN: waiting for the relay" to grey; !turnOffered -> "TURN: the relay has no TURN key yet (relay only)" to yellow
            creds == null -> (if (roster.isEmpty()) "TURN: waiting for a linked teammate" else "TURN: asking for credentials") to grey
            turn.state == TurnLink.State.ALLOCATING -> "TURN: allocating at turn.cloudflare.com" to yellow
            turn.state == TurnLink.State.FAILED -> "TURN: failed (${turn.problem ?: "?"})${if (turn.needsCredentials) ", asking for new credentials" else ", retrying"}" to red
            turn.ready -> "TURN: ready · server ${ms(turn.serverRttMs)} round trip · allocation ${turn.lifetimeS}s · out %.0f frames/s · up %.1f kB/s · down %.1f kB/s".format(dbgRates[0], dbgRates[1] / 1000, dbgRates[2] / 1000) to green
            else -> "TURN: off" to grey
        }
        out += ("optimize server location: ${if (optimize) "on" else "off"} · looks up to ${1_000_000_000L / frameNs} fps over TURN: %.0f/s sent, %.0f/s skipped as tiny" + if (skipTiny) "" else " (skipping off)").format(dbgRates[3], dbgRates[4]) to grey
        val me = mc.user.name.lowercase()
        for (name in teammates.sorted()) if (name != me) {
            val slot = roster.entries.firstOrNull { it.value == name }?.key; val t = tracks[name]
            val sb = StringBuilder(name).append(": "); var color = grey
            if (slot == null) sb.append("not linked (no mod, or not in sight yet)") else {
                val p = turn.peer(slot); val fast = viaTurn[slot] == true; color = if (fast) green else yellow
                sb.append(if (!fast) "relay" else if (turn.sure(slot)) "TURN" else "TURN, unsure (the relay too)")
                if (p != null) sb.append(" · TURN ").append(if (p.bound) ms(if (p.rttMs < 0) -1.0 else p.rttMs / 2) + " one way" else "binding")
                    .append(" · relay ").append(ms(relayPathMs(p))).append(" one way").append(" · lost %.1f%%".format(dbgLoss[slot] ?: 0.0))
                else sb.append(if (turn.ready) " · no TURN address from them yet" else " · no TURN")
            }
            if (t != null) synchronized(t) {
                t.samples.lastOrNull()?.let { last ->
                    t.via?.let { sb.append(" · relayed by ").append(it) }
                    sb.append(" · %.0f poses/s · buffer %.0f ms (positions %.0f) · jitter %.1f ms · %s · heard %d ms ago".format(
                        dbgPoseRate[name] ?: 0.0, t.buffer / 1e6, t.posBuffer() / 1e6, t.jitter / 1e6, if (t.timed) "timed" else "ticks", (now - last.arrived) / 1_000_000))
                    if (now - last.arrived > STALE_NS) color = red
                }
                if (t.gui != null) sb.append(" · terminal open")
            }
            out += sb.toString() to color
        }
        if (debug && nowMs - dbgLogAt > 10_000) { dbgLogAt = nowMs; EngineerClient.logger.info("[pose share] debug: " + out.joinToString(" | ") { it.first }) }
        return out
    }

    private var roomsSig = ""; private var roomsRoster: Set<Int> = emptySet(); private var roomsAt = 0L
    private fun shareRooms(nowMs: Long) {
        if (!ready || roster.isEmpty() || nowMs - roomsAt < 1100) return
        val mine = KnownWorld.mine().filter { it.tiles.size in 1..4 }
        val sig = mine.joinToString(";") { "${it.core},${it.rot.ordinal},${it.tiles}" }; val linked = roster.keys.toSet()
        if (mine.isEmpty() || (sig == roomsSig && linked == roomsRoster && nowMs - roomsAt < 5_000L)) return
        roomsSig = sig; roomsRoster = linked; roomsAt = nowMs
        val b = ByteBuffer.allocate(256).put(9).put(0); var n = 0
        for (r in mine) {
            if (b.remaining() < 6 + r.tiles.size || n >= 36) break
            b.putInt(r.core).put(r.rot.ordinal.toByte()).put(r.tiles.size.toByte()); for (t in r.tiles) b.put((t.z * 6 + t.x).toByte()); n++
        }
        b.put(1, n.toByte()); shareExtra(b.array().copyOf(b.position()))
    }

    private fun rooms(sender: String, b: ByteBuffer) {
        if (sender !in teammates || !b.hasRemaining()) return
        val n = b.get().toInt() and 255; if (n > 36) return
        val out = ArrayList<KnownWorld.SharedRoom>(); val used = HashSet<Int>()
        repeat(n) {
            if (b.remaining() < 6) return
            val core = b.int; val rot = Rot.entries.getOrNull(b.get().toInt() and 255) ?: return
            val count = b.get().toInt() and 255; if (count !in 1..4 || b.remaining() < count) return
            val tiles = List(count) { b.get().toInt() and 255 }; if (tiles.any { it !in 0 until 36 || !used.add(it) }) return
            out += KnownWorld.SharedRoom(core, rot, tiles.map { Tile(it % 6, it / 6) })
        }
        if (!b.hasRemaining()) KnownWorld.shared(sender, out)
    }
}
