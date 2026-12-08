package com.devgineerclient.recorder
import com.adm.events.TickEvent
import com.adm.events.core.*
import com.devgineerclient.DevgineerClient
import io.netty.buffer.*
import io.netty.channel.ChannelHandlerContext
import net.minecraft.network.*
import net.minecraft.network.chat.contents.TranslatableContents
import net.minecraft.network.protocol.*
import net.minecraft.network.protocol.common.*
import net.minecraft.network.protocol.cookie.ServerboundCookieResponsePacket
import net.minecraft.network.protocol.game.*
import net.minecraft.network.protocol.login.*
import net.minecraft.world.level.block.entity.SignTextSlot
import java.util.*
object WireTap {
    fun phaseId(p: ConnectionProtocol): Int = when (p) { ConnectionProtocol.HANDSHAKING -> 0; ConnectionProtocol.STATUS -> 1; ConnectionProtocol.LOGIN -> 2; ConnectionProtocol.CONFIGURATION -> 3; ConnectionProtocol.PLAY -> 4 }
    fun phaseName(p: ConnectionProtocol): String = p.name.lowercase()
    @Volatile var gameConn: Connection? = null; private set; @Volatile private var betweenWorlds = false
    @Volatile private var kicked = false; @Volatile private var errored = false; @Volatile private var disconnectWritten: Connection? = null
    val cache = ConfigCache(64L shl 20)
    private class Frame(val seq: Long, val phase: Int, val bytes: ByteArray)
    private class Handshake(val conn: Connection, val seq: Long, val ms: Long, val bytes: ByteArray)
    private class CtxConn(val ctx: ChannelHandlerContext, val conn: Connection?)
    private val pending = ThreadLocal.withInitial { ArrayList<Frame>(4) }
    @Volatile private var handshake: Handshake? = null; @Volatile private var lastCtx: CtxConn? = null
    private fun connOf(ctx: ChannelHandlerContext): Connection? { lastCtx?.let { if (it.ctx === ctx) return it.conn }; return runCatching { ctx.pipeline().get(Connection::class.java) }.getOrNull().also { lastCtx = CtxConn(ctx, it) } }
    fun phase(): String = gameConn?.packetListener?.protocol()?.let(::phaseName) ?: "play"
    private fun adopt(conn: Connection, proto: ConnectionProtocol) {
        if (conn === gameConn) return
        if (proto == ConnectionProtocol.LOGIN) {
            gameConn = conn; kicked = false; errored = false; Rec.chatChannel = "all"; RecorderLifecycle.endWorld("reconnect"); cache.clear(); betweenWorlds = true
            handshake?.takeIf { it.conn === conn }?.let { cache.add(ConfigCache.Raw(it.seq, it.ms, 1, phaseId(ConnectionProtocol.HANDSHAKING), it.bytes, false, it.bytes.size)) }; handshake = null
        } else if (proto == ConnectionProtocol.CONFIGURATION && gameConn == null) { gameConn = conn; betweenWorlds = Rec.session == null }
    }
    fun adoptCurrent() { DevgineerClient.mc.connection?.connection?.let { c -> if (gameConn !== c) { gameConn = c; kicked = false; errored = false } } }
    private fun recording(conn: Connection?): Boolean = conn != null && conn === gameConn && (Rec.active || betweenWorlds)
    fun decodeFrame(ctx: ChannelHandlerContext, info: ProtocolInfo<*>, buf: ByteBuf) {
        if (!DungeonRecorder.rawOn() || info.flow() != PacketFlow.CLIENTBOUND) return; val proto = info.id()
        if (proto == ConnectionProtocol.STATUS || proto == ConnectionProtocol.HANDSHAKING) return
        val conn = connOf(ctx) ?: return; adopt(conn, proto); if (recording(conn)) pending.get().add(Frame(Rec.nextSeq(), phaseId(proto), ByteBufUtil.getBytes(buf, buf.readerIndex(), buf.readableBytes())))
    }
    fun clearPending() { pending.get().let { if (it.isNotEmpty()) it.clear() } }
    fun tap(conn: Connection, packet: Packet<*>) {
        val held = pending.get(); val frames: List<Frame> = if (held.isEmpty()) emptyList() else ArrayList(held).also { held.clear() }
        if (conn.receiving != PacketFlow.CLIENTBOUND) return; val proto = conn.packetListener?.protocol() ?: return; if (proto == ConnectionProtocol.STATUS) return
        adopt(conn, proto); if (conn !== gameConn) return; val ph = phaseName(proto)
        if (proto == ConnectionProtocol.PLAY && packet is ClientboundPingPacket && packet.id != 0) Rec.serverTicks++
        if (packet is ClientboundDisconnectPacket || packet is ClientboundLoginDisconnectPacket) kicked = true
        when (packet) {
            is ClientboundStartConfigurationPacket -> { RecorderLifecycle.endWorld("reconfigure"); cache.clear(); betweenWorlds = true }
            is ClientboundLoginPacket -> { PacketDecode.selfId = packet.playerId(); RecorderLifecycle.beginWorld("login", conn.packetListener, packet.playerId()); betweenWorlds = false; if (Rec.active) world("login", packet.playerId(), packet.commonPlayerSpawnInfo(), packet.chunkRadius(), packet.simulationDistance(), packet.hardcore(), packet.enforcesSecureChat(), null) }
            is ClientboundRespawnPacket -> { RecorderLifecycle.onRespawn(); if (Rec.session == null) RecorderLifecycle.beginWorld("respawn", conn.packetListener, PacketDecode.selfId); if (Rec.active) { world("respawn", PacketDecode.selfId, packet.commonPlayerSpawnInfo(), null, null, null, null, packet.dataToKeep()); Rec.requestKeyframe("respawn") } }
            else -> {}
        }
        val active = Rec.active; if (!active && !betweenWorlds) return; val hidden = DungeonRecorder.hiddenPrivate(packet)
        val withheld = when { packet is ClientboundHelloPacket -> "crypto"; packet is ClientboundStoreCookiePacket && !PacketJson.cookiePayloads -> "cookie"; hidden -> "private"; else -> null }
        for (f in frames) { if (active) Rec.raw(f.seq, 0, f.phase, f.bytes, withheld) else cache.add(ConfigCache.Raw(f.seq, System.currentTimeMillis(), 0, f.phase, if (withheld != null) null else f.bytes, withheld != null, f.bytes.size)) }
        val raw = if (frames.isEmpty()) null else "[${frames.first().seq},${frames.last().seq}]"
        if (active) DungeonRecorder.inbound(packet, ph, raw, frames.sumOf { it.bytes.size })
        else { val type = PacketJson.type(packet); val f = if (hidden) "{\"hidden\":\"private\"}" else PacketJson.capture(packet)(); cacheLine("config", type, "\"dir\":\"in\",\"ph\":\"$ph\",\"p\":${RecorderFiles.q(type)}${raw?.let { ",\"raw\":$it" } ?: ""},\"f\":$f") }
    }
    private fun world(via: String, selfId: Int, spawn: CommonPlayerSpawnInfo, chunkRadius: Int?, simDist: Int?, hardcore: Boolean?, secureChat: Boolean?, dataToKeep: Byte?) {
        val j = J(256).s("via", via).n("selfId", selfId).s("dimension", runCatching { spawn.dimension().identifier().toString() }.getOrNull()).s("dimType", runCatching { spawn.dimensionType().unwrapKey().map { it.identifier().toString() }.orElse(null) }.getOrNull())
        runCatching { spawn.dimensionType().value() }.getOrNull()?.let { t -> j.n("minY", t.minY()).n("height", t.height()).n("logicalHeight", t.logicalHeight()).b("sky", t.hasSkyLight()).b("ceiling", t.hasCeiling()) }
        j.n("seaLevel", spawn.seaLevel()).s("gameType", spawn.gameType().getName()).s("previousGameType", spawn.previousGameType().orElse(null)?.getName()).b("debug", spawn.isDebug()).b("flat", spawn.isFlat())
        chunkRadius?.let { j.n("chunkRadius", it) }; simDist?.let { j.n("simDistance", it) }; hardcore?.let { j.b("hardcore", it) }; secureChat?.let { j.b("enforcesSecureChat", it) }; dataToKeep?.let { j.n("dataToKeep", it.toInt()) }
        Rec.emit("world", j.toString())
    }
    fun wantOut(): Boolean = DungeonRecorder.enabled
    fun encodedFrame(ctx: ChannelHandlerContext, info: ProtocolInfo<*>, packet: Packet<*>, out: ByteBuf, start: Int) {
        if (!DungeonRecorder.enabled || info.flow() != PacketFlow.SERVERBOUND) return; val proto = info.id(); if (proto == ConnectionProtocol.STATUS) return
        val conn = connOf(ctx) ?: return; val len = out.writerIndex() - start; if (len < 0) return; val rawOn = DungeonRecorder.rawOn()
        if (proto == ConnectionProtocol.HANDSHAKING) { if (rawOn) handshake = Handshake(conn, Rec.nextSeq(), System.currentTimeMillis(), ByteBufUtil.getBytes(out, start, len)); return }
        adopt(conn, proto); if (!recording(conn)) return; val seq = Rec.nextSeq(); val type = PacketJson.type(packet)
        when (packet) { is ServerboundChatCommandPacket -> Rec.noteCommand(packet.command()); is ServerboundChatCommandSignedPacket -> Rec.noteCommand(packet.command()) }
        val withheld = when { packet is ServerboundKeyPacket -> "crypto"; packet is ServerboundCookieResponsePacket && !PacketJson.cookiePayloads -> "cookie"; else -> typedReason(packet) }
        val bytes = if (rawOn) ByteBufUtil.getBytes(out, start, len) else null; val ph = phaseName(proto)
        if (Rec.active) { if (bytes != null) Rec.raw(seq, 1, phaseId(proto), bytes, withheld); Rec.emit("wire_out", "\"p\":${RecorderFiles.q(type)},\"ph\":\"$ph\",\"len\":$len${if (bytes != null) ",\"rawSeq\":$seq" else ""}") }
        else { if (bytes != null) cache.add(ConfigCache.Raw(seq, System.currentTimeMillis(), 1, phaseId(proto), if (withheld != null) null else bytes, withheld != null, len)); cacheLine("config", type, "\"dir\":\"out\",\"ph\":\"$ph\",\"p\":${RecorderFiles.q(type)},\"len\":$len${if (bytes != null) ",\"raw\":[$seq,$seq]" else ""},\"f\":${DungeonRecorder.outBody(packet)()}") }
    }
    fun disconnected(conn: Connection, details: DisconnectionDetails) {
        if (!DungeonRecorder.enabled || conn !== gameConn || disconnectWritten === conn) return; disconnectWritten = conn; val reason = details.reason()
        val eos = runCatching { (reason.contents as? TranslatableContents)?.key == "disconnect.endOfStream" }.getOrDefault(false)
        val by = when { errored -> "error"; kicked || eos -> "server"; else -> "client" }
        line("disconnect", J(256).s("by", by).safe("reason") { RichJson.component(it, reason) }.s("report", details.report().map { it.toString() }.orElse(null)).s("bugReport", details.bugReportLink().map { it.toString() }.orElse(null)).toString())
    }
    fun connectionError(conn: Connection, error: Throwable) { if (!DungeonRecorder.enabled || conn !== gameConn) return; errored = true; clearPending(); line("conn_error", J().s("error", error.toString()).s("stack", error.stackTraceToString()).toString()) }
    private fun line(kind: String, body: String) { if (Rec.active) Rec.emit(kind, body) else if (betweenWorlds) cacheLine(kind, kind, body) }
    private fun cacheLine(kind: String, type: String, body: String) = cache.add(ConfigCache.Line(Rec.nextSeq(), Rec.tick, Rec.serverTicks, System.currentTimeMillis(), System.nanoTime(), kind, type, body))
    fun replay(s: RecorderSession) {
        val taken = cache.take()
        for (e in taken.entries) when (e) {
            is ConfigCache.Line -> s.line(e.seq, e.kind, e.ms, RecorderFiles.envelope(e.kind, e.seq, e.t, e.n, e.ms, e.nanoTime - s.startNs) + if (e.body.isEmpty()) "}" else ",${e.body}}", t = e.t, n = e.n)
            is ConfigCache.Raw -> s.raw(e.seq, e.dir, e.phase, e.data, e.withheld, e.len)
        }
        taken.dropped?.let { Rec.emit("gap", it.json()) }
    }
    val TYPED_TEXT_PACKETS: Set<Class<*>> = setOf(
        ServerboundChatPacket::class.java, ServerboundChatCommandPacket::class.java, ServerboundChatCommandSignedPacket::class.java,
        ServerboundCommandSuggestionPacket::class.java, ServerboundSignUpdatePacket::class.java, ServerboundRenameItemPacket::class.java,
        ServerboundEditBookPacket::class.java, ServerboundSetCommandBlockPacket::class.java, ServerboundSetCommandMinecartPacket::class.java,
        ServerboundSetStructureBlockPacket::class.java, ServerboundSetJigsawBlockPacket::class.java, ServerboundSetTestBlockPacket::class.java,
    )
    fun typedReason(p: Packet<*>): String? {
        if (p.javaClass !in TYPED_TEXT_PACKETS) return null; if (!Rec.typedChat) return "typed_chat"
        val priv = when (p) { is ServerboundChatCommandPacket -> Rec.privateOutbound(p.command(), true); is ServerboundChatCommandSignedPacket -> Rec.privateOutbound(p.command(), true); is ServerboundCommandSuggestionPacket -> Rec.privateOutbound(p.command, true); is ServerboundChatPacket -> Rec.privateOutbound(p.message(), false); else -> false }
        return if (priv) "private" else null
    }
    fun typedRedaction(p: Packet<*>): String? {
        val why = typedReason(p) ?: return null; val j = J(128)
        when (p) {
            is ServerboundChatCommandPacket -> return redactedCommand(p.command())
            is ServerboundChatCommandSignedPacket -> return redactedCommand(p.command())
            is ServerboundCommandSuggestionPacket -> return "{\"id\":${p.id},\"len\":${p.command.length},${redactedCommand(p.command.removePrefix("/")).substring(1)}"
            is ServerboundChatPacket -> j.b("redacted", true).n("len", p.message().length).n("timeStamp", runCatching { p.timeStamp().toEpochMilli() }.getOrDefault(-1L)).raw("salt", PacketJson.writeNow(p.salt())).raw("lastSeen", PacketJson.writeNow(p.lastSeenMessages()))
            is ServerboundSignUpdatePacket -> j.b("redacted", true).raw("pos", PacketJson.writeNow(p.pos)).b("isFrontText", p.slot() == SignTextSlot.FRONT).raw("lens", p.lines.joinToString(",", "[", "]") { it.length.toString() })
            is ServerboundRenameItemPacket -> j.b("redacted", true).n("len", p.name.length)
            is ServerboundEditBookPacket -> j.b("redacted", true).n("slot", p.slot()).n("pages", p.pages().size).b("title", p.title().isPresent)
            else -> j.b("redacted", true)
        }
        return "{${j.s("why", why)}}"
    }
    fun redactedCommand(command: String): String { val c = command.trim(); val r = c.substringBefore(' '); return "{\"command\":${RecorderFiles.q(r)},\"args\":${if (c.length > r.length) "\"<redacted>\"" else "null"}}" }
    fun reset() { cache.clear(); handshake = null }
}
class ConfigCache(private val capBytes: Long) {
    sealed class Entry(val seq: Long, val ms: Long, val type: String) { abstract val cost: Long }
    class Line(seq: Long, val t: Int, val n: Int, ms: Long, val nanoTime: Long, val kind: String, type: String, val body: String) : Entry(seq, ms, type) { override val cost get() = 96L + 2L * body.length }
    class Raw(seq: Long, ms: Long, val dir: Int, val phase: Int, val data: ByteArray?, val withheld: Boolean, val len: Int) : Entry(seq, ms, "raw") { override val cost get() = 48L + (data?.size ?: 0) }
    class Dropped(val seqA: Long, val seqB: Long, val lines: Long, val msA: Long, val msB: Long, val types: Map<String, Long>) { fun json() = "\"range\":[$seqA,$seqB],\"lines\":$lines,\"msRange\":[$msA,$msB],\"why\":\"config_cache\",\"types\":{${types.entries.joinToString(",") { "${RecorderFiles.q(it.key)}:${it.value}" }}}" }
    class Taken(val entries: List<Entry>, val dropped: Dropped?)
    private val entries = ArrayDeque<Entry>(); private var bytes = 0L; private var dLines = 0L
    private var dSeqA = Long.MAX_VALUE; private var dSeqB = Long.MIN_VALUE; private var dMsA = Long.MAX_VALUE; private var dMsB = Long.MIN_VALUE; private val dTypes = LinkedHashMap<String, Long>()
    @Synchronized fun add(e: Entry) { entries.addLast(e); bytes += e.cost; while (bytes > capBytes && entries.size > 1) { val o = entries.removeFirst(); bytes -= o.cost; dLines++; dSeqA = minOf(dSeqA, o.seq); dSeqB = maxOf(dSeqB, o.seq); dMsA = minOf(dMsA, o.ms); dMsB = maxOf(dMsB, o.ms); dTypes.merge(o.type, 1L, Long::plus) } }
    @Synchronized fun size() = entries.size; @Synchronized fun bytes() = bytes
    @Synchronized fun clear() { entries.clear(); bytes = 0; dLines = 0; dSeqA = Long.MAX_VALUE; dSeqB = Long.MIN_VALUE; dMsA = Long.MAX_VALUE; dMsB = Long.MIN_VALUE; dTypes.clear() }
    @Synchronized fun take() = Taken(entries.toList(), if (dLines > 0) Dropped(dSeqA, dSeqB, dLines, dMsA, dMsB, LinkedHashMap(dTypes)) else null).also { clear() }
}
object PacketFate {
    const val STAGE_TAPPED = 0; const val STAGE_BODY = 1; const val STAGE_PASSED = 2; const val STAGE_DISPATCHED = 3
    private const val MAX_AGE_NS = 30_000_000_000L; private const val SOFT_CAP = 200_000
    private class Entry(val seqs: LongArray, val bornNs: Long, val subs: List<Packet<*>>? = null)
    private class Read { var packet: Packet<*>? = null; var stage = STAGE_TAPPED; var queued = false; var odin = false }
    private class Apply { var packet: Packet<*>? = null; var entry: Entry? = null; var startNs = 0L; var failed = false; val seqs = ArrayList<Long>(); var durNs = 0L }
    private val lock = Any(); private val map = IdentityHashMap<Packet<*>, Entry>(); private var mapSession: RecorderSession? = null
    private val read = ThreadLocal.withInitial { Read() }; private val apply = ThreadLocal.withInitial { Apply() }
    @Volatile private var dispatchSeen = false; @Volatile private var returnSeen = false; private var lastPruneNs = 0L
    private fun syncSession() { val s = Rec.session; if (s !== mapSession) { map.clear(); mapSession = s } }
    private fun lookup(p: Packet<*>) = synchronized(lock) { map[p] }; private fun forget(p: Packet<*>) = synchronized(lock) { map.remove(p)?.subs?.forEach { map.remove(it) } }
    private inline fun safe(what: String, fn: () -> Unit) = try { fn() } catch (t: Throwable) { DevgineerClient.logger.error("[dc] recorder fate $what failed", t) }
    fun remember(p: Packet<*>, seq: Long) { if (Rec.active) safe("remember") { val e = Entry(longArrayOf(seq), System.nanoTime()); synchronized(lock) { syncSession(); map[p] = e } } }
    fun rememberBundle(bundle: Packet<*>, subs: Iterable<Packet<*>>) {
        if (Rec.active) safe("bundle") { synchronized(lock) { syncSession(); val list = ArrayList<Packet<*>>(); val seqs = ArrayList<Long>(); for (s in subs) { val e = map[s] ?: continue; list += s; seqs += e.seqs.asList() }; if (seqs.isNotEmpty()) map[bundle] = Entry(seqs.toLongArray(), System.nanoTime(), list) } }
    }
    fun readBegin(p: Packet<*>) = safe("read") { val r = read.get(); r.packet?.let { settle(r, it, atReturn = false) }; if (Rec.active && lookup(p) != null) { r.packet = p; r.stage = STAGE_TAPPED; r.queued = false; r.odin = false } }
    fun readStage(p: Packet<*>, stage: Int) { if (stage == STAGE_DISPATCHED) dispatchSeen = true; if (Rec.active) read.get().let { r -> if (r.packet === p && stage > r.stage) r.stage = stage } }
    fun queued(p: Packet<*>) { if (Rec.active) read.get().let { r -> if (r.packet === p) r.queued = true } }
    fun readEnd(p: Packet<*>) { returnSeen = true; if (Rec.active) read.get().let { r -> if (r.packet === p) settle(r, p, atReturn = true) } }
    private fun settle(r: Read, p: Packet<*>, atReturn: Boolean) {
        r.packet = null
        safe("settle") {
            if (!Rec.active) return@safe
            when (val out = readOutcome(r.stage, r.queued, r.odin, atReturn, dispatchSeen, returnSeen)) {
                null, "wait" -> {}; "netty" -> { val e = lookup(p) ?: return@safe; forget(p); Rec.emit("applied", "\"on\":\"netty\",\"seqs\":${seqRanges(e.seqs)}") }
                else -> { val e = lookup(p) ?: return@safe; forget(p); fateLine(p, e, out, when (out) { "rejected" -> ",\"at\":\"read0\""; "error" -> ",\"at\":\"read0\",\"err\":\"threw out of channelRead0\""; else -> "" }) }
            }
        }
    }
    fun readOutcome(stage: Int, queued: Boolean, odin: Boolean, atReturn: Boolean, dispatchSeen: Boolean, returnSeen: Boolean): String? = when {
        queued -> "wait"; stage >= STAGE_DISPATCHED -> if (atReturn || !returnSeen) "netty" else "error"
        odin -> null; stage == STAGE_PASSED -> if (dispatchSeen) "cancelled_read0" else null; stage == STAGE_BODY -> "rejected"; else -> if (dispatchSeen) "cancelled_read0" else null
    }
    @Volatile private var installed = false; @Volatile private var subscribed = false
    fun install() {
        if (installed) return; installed = true
        onReceive<Packet<*>>(priority = Int.MIN_VALUE) { ev -> if (Rec.active && ev.isCancelled) DevgineerClient.safely("recorder fate odin") { val e = lookup(this) ?: return@safely; read.get().let { if (it.packet === this) it.odin = true }; forget(this); fateLine(this, e, "cancelled_odin", "") } }
        on<TickEvent.End> { if (Rec.active) DevgineerClient.safely("recorder fate tick") { flushApplied(); prune() } }
        if (Rec.active) setActive(true)
    }
    @Synchronized fun setActive(active: Boolean) {
        if (!installed || subscribed == active) return; subscribed = active
        if (active) EventBus.subscribe(this) else EventBus.unsubscribe(this)
    }
    fun handleStart(p: Packet<*>) { if (Rec.active) safe("handle") { val a = apply.get(); val e = lookup(p); a.packet = if (e != null) p else null; a.entry = e; a.failed = false; a.startNs = System.nanoTime() } }
    fun handleRejected(p: Packet<*>) = handleFailed(p, "rejected", ",\"at\":\"game\"")
    fun handleError(p: Packet<*>, ex: Throwable) = handleFailed(p, "error", ",\"at\":\"game\",\"err\":${RecorderFiles.q(runCatching { ex.stackTraceToString() }.getOrElse { ex.toString() })}")
    private fun handleFailed(p: Packet<*>, fate: String, extra: String) { if (Rec.active) safe("handle fate") { val a = apply.get(); val e = (if (a.packet === p) a.entry else null) ?: lookup(p) ?: return@safe; if (a.packet === p) a.failed = true; forget(p); fateLine(p, e, fate, extra) } }
    fun handleEnd(p: Packet<*>) { if (Rec.active) safe("handle end") { val a = apply.get(); if (a.packet !== p) return@safe; val e = a.entry; a.packet = null; a.entry = null; if (e != null && !a.failed) { a.durNs += System.nanoTime() - a.startNs; for (s in e.seqs) a.seqs += s; forget(p) } } }
    fun flushApplied() { if (Rec.active) safe("flush") { val a = apply.get(); if (a.seqs.isNotEmpty()) { val b = "\"on\":\"game\",\"seqs\":${seqRanges(a.seqs.toLongArray())},\"dur\":${a.durNs}"; a.seqs.clear(); a.durNs = 0L; Rec.emit("applied", b) } } }
    private fun prune() {
        val now = System.nanoTime(); if (now - lastPruneNs < 1_000_000_000L) return; lastPruneNs = now; val gone = ArrayList<Pair<Packet<*>, Entry>>()
        synchronized(lock) { syncSession(); if (map.isEmpty()) return; val maxAge = if (map.size > SOFT_CAP) 5_000_000_000L else MAX_AGE_NS; val it = map.entries.iterator(); while (it.hasNext()) { val (p, e) = it.next(); if (now - e.bornNs > maxAge) { gone += p to e; it.remove() } }; for ((_, e) in gone.toList()) e.subs?.forEach { s -> map.remove(s)?.let { gone += s to it } } }
        if (gone.isEmpty()) return; val underBundle = gone.flatMapTo(HashSet()) { it.second.subs.orEmpty() }
        Rec.emit("fate", "\"seqs\":${seqRanges(gone.filter { it.first !in underBundle }.flatMap { it.second.seqs.asList() }.sorted().toLongArray())},\"fate\":\"expired\"")
    }
    private fun fateLine(p: Packet<*>, e: Entry, fate: String, extra: String) = Rec.emit("fate", "\"seqs\":${seqRanges(e.seqs)},\"p\":${RecorderFiles.q(PacketJson.type(p))},\"fate\":\"$fate\"$extra")
    fun seqRanges(seqs: LongArray): String = StringBuilder("[").apply {
        var i = 0; while (i < seqs.size) { var j = i; while (j + 1 < seqs.size && seqs[j + 1] == seqs[j] + 1) j++; if (length > 1) append(','); when { j - i >= 2 -> append('[').append(seqs[i]).append(',').append(seqs[j]).append(']'); j > i -> append(seqs[i]).append(',').append(seqs[j]); else -> append(seqs[i]) }; i = j + 1 }
    }.append(']').toString()
}
