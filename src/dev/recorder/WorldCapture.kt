package com.devgineerclient.recorder

import com.devgineerclient.DevgineerClient
import com.adm.events.BlockUpdateEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.chunk.LevelChunkSection
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.saveddata.maps.MapId
import net.minecraft.world.level.saveddata.maps.MapItemSavedData
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

// Client world beside the packets that built it. Lines:
// cchunk: chunks actually loaded/unloaded; packet client dropped (out of view) -> "ignored".
// blk: every applied block change w/ before/after + source "server" (block/section update) | "ack" (server settles your prediction) | "local" (own prediction, client-simulated explosion...).
// mapfull: whole map picture on change once applied (dungeon map assembles here) + decorations.
// env: time, weather, border, game mode, world height; polled 1/s, written on change.
// keyframe "world": every loaded chunk block-for-block + BEs, maps, env, chunk list; every DIRTY_PASS_TICKS (60 s) only changed chunks.
// Game thread; all frozen before queueing (section copies private -> writer-thread packing can't trip thread checks; BEs/decorations serialized now).
object WorldCapture {

    // Set around server + ack paths by BlockChangeSourceMixin (game thread).
    private var source: String? = null

    // chunk -> (session, tick seen) from network thread, not yet loaded.
    private val pendingLoads = ConcurrentHashMap<Long, Pair<RecorderSession?, Int>>()
    private val dirty = HashSet<Long>()
    private val mapHashes = HashMap<Int, String>()

    private class Pending(val key: Long, val kf: Long, val dirtyPass: Boolean)
    private val snapshotQueue = ArrayDeque<Pending>()

    private var lastSession: RecorderSession? = null
    private var lastDirtyPassTick = 0

    private const val CHUNKS_PER_TICK = 64
    private const val MIN_CHUNKS_PER_TICK = 4
    private const val TICK_BUDGET_NS = 1_000_000L
    private const val DIRTY_PASS_TICKS = 20 * 60
    // Beyond any server view distance + cache margin.
    private const val SCAN_RADIUS = 40
    private val FULL_REASONS = setOf("confirm", "part", "enable", "respawn", "gap")

    fun install() {
        ClientChunkEvents.CHUNK_LOAD.register { _, chunk -> if (Rec.active) DevgineerClient.safely("recorder chunk load") { chunkEvent("load", chunk.pos.x, chunk.pos.z) } }
        ClientChunkEvents.CHUNK_UNLOAD.register { _, chunk -> if (Rec.active) DevgineerClient.safely("recorder chunk unload") { chunkEvent("unload", chunk.pos.x, chunk.pos.z) } }
        // Odin posts from LevelChunk.setBlockState before the change -> old state still there. Mixin is common: singleplayer also posts integrated server's changes on server thread; only game thread's count.
        on<BlockUpdateEvent>(priority = Int.MIN_VALUE) {
            if (!Rec.active || !DevgineerClient.mc.isSameThread) return@on
            DevgineerClient.safely("recorder blk") { blockChange(this) }
        }
        on<TickEvent.End>(priority = Int.MIN_VALUE) {
            if (!Rec.active) return@on
            DevgineerClient.safely("recorder world tick") { tick() }
        }
        Rec.onKeyframe("world") { reason -> keyframe(reason) }
        EventBus.subscribe(this)
    }

    @JvmStatic
    // BlockChangeSourceMixin: HEAD/RETURN of ClientLevel.setServerVerifiedBlockState / handleBlockChangedAck.
    fun sourceEnter(s: String) { if (Rec.active) source = s }

    @JvmStatic
    fun sourceExit() { source = null }

    // MapAppliedMixin TAIL of handleMapItemData: game thread, patch applied.
    @JvmStatic
    fun mapApplied(packet: ClientboundMapItemDataPacket) {
        if (!Rec.active) return
        DevgineerClient.safely("recorder map") {
            val level = DevgineerClient.mc.level ?: return@safely
            val id = packet.mapId().id()
            val data = level.getMapData(packet.mapId()) ?: return@safely
            syncSession()
            mapFull(id, data, kf = null)
        }
    }

    fun chunkPacket(x: Int, z: Int) {
        if (!Rec.active) return
        pendingLoads[ChunkPos.pack(x, z)] = Rec.session to Rec.tick
    }

    private fun chunkEvent(ev: String, x: Int, z: Int) {
        val key = ChunkPos.pack(x, z)
        if (ev == "load") pendingLoads.remove(key)
        // (re)loaded chunk is whole in its packet line; unloaded has nothing to snapshot.
        dirty.remove(key)
        Rec.emit("cchunk", "\"ev\":\"$ev\",\"x\":$x,\"z\":$z")
    }

    private fun blockChange(e: BlockUpdateEvent) {
        syncSession()
        val p = e.pos
        val x = p.x; val y = p.y; val z = p.z
        val old = e.old; val new = e.updated
        val src = source ?: "local"
        dirty += ChunkPos.pack(x shr 4, z shr 4)
        // BlockState immutable -> named on writer thread.
        Rec.emitLazy("blk", 160, "blk") {
            "\"p\":[$x,$y,$z],\"old\":${RecorderFiles.q(ChunkCapture.stateName(old))},\"new\":${RecorderFiles.q(ChunkCapture.stateName(new))},\"src\":\"$src\""
        }
    }

    // New recording starts clean (prev's dirty chunks, maps, queue dropped). Called by whatever touches that state first, so nothing queued before this tick's listener is wiped.
    private fun syncSession() {
        val s = Rec.session
        if (s === lastSession) return
        lastSession = s
        dirty.clear(); mapHashes.clear(); snapshotQueue.clear()
        lastDirtyPassTick = Rec.tick
    }

    private fun tick() {
        syncSession()
        val level = DevgineerClient.mc.level ?: return

        // Chunk packets never loaded (out of view range, or level gone).
        if (pendingLoads.isNotEmpty()) {
            val it = pendingLoads.entries.iterator()
            while (it.hasNext()) {
                val (key, at) = it.next()
                val (s, t) = at
                // from a recording that ended before load: not ours
                if (s !== Rec.session) it.remove()
                else if (Rec.tick - t > 2) {
                    it.remove()
                    Rec.emit("cchunk", "\"ev\":\"ignored\",\"x\":${ChunkPos.getX(key)},\"z\":${ChunkPos.getZ(key)}")
                }
            }
        }

        if (Rec.tick % 20 == 0) env(level)

        if (snapshotQueue.isEmpty() && Rec.tick - lastDirtyPassTick >= DIRTY_PASS_TICKS) {
            lastDirtyPassTick = Rec.tick
            if (ChunkCapture.enabled) dirty.toList().forEach { snapshotQueue.add(Pending(it, Rec.keyframeId, true)) }
        }
        // Time budget + count: keyframe chunks cost <= ~1 ms/tick.
        var n = 0
        val t0 = System.nanoTime()
        while (n < CHUNKS_PER_TICK && (n < MIN_CHUNKS_PER_TICK || System.nanoTime() - t0 < TICK_BUDGET_NS)) {
            val job = snapshotQueue.poll() ?: break
            if (snapshotChunk(level, job)) n++
        }
    }

    private fun env(level: ClientLevel, kf: Long? = null) {
        val wb = level.worldBorder
        val mode = DevgineerClient.mc.gameMode?.playerMode?.name
        val body = "\"clock\":${level.defaultClockTime},\"gameTime\":${level.gameTime}," +
            "\"rain\":${num(level.getRainLevel(1f))},\"thunder\":${num(level.getThunderLevel(1f))}," +
            "\"border\":[${num(wb.centerX)},${num(wb.centerZ)},${num(wb.size)}],\"gameMode\":${RecorderFiles.q(mode)}," +
            "\"minY\":${level.minY},\"height\":${level.height}"
        // Clocks move every tick -> effectively one line/s.
        if (kf != null) { Rec.changed("env", body); Rec.emit("env", "\"kf\":$kf,$body"); return }
        if (Rec.changed("env", body)) Rec.emit("env", body)
    }

    private fun mapFull(id: Int, data: MapItemSavedData, kf: Long?) {
        val colors = data.colors.clone()
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(colors))
        // Decorations hold Components + change every packet: serialize now on this thread.
        val dec = StringBuilder("[")
        data.decorations.forEachIndexed { i, d ->
            if (i > 0) dec.append(',')
            dec.append('[')
            PacketJson.str(dec, d.type().unwrapKey().map { it.identifier().toString() }.orElse("?"))
            dec.append(',').append(d.x()).append(',').append(d.y()).append(',').append(d.rot()).append(',')
            val name = d.name().orElse(null)
            if (name == null) dec.append("null") else RichJson.component(dec, name)
            dec.append(']')
        }
        dec.append(']')
        val decs = dec.toString()
        val state = "$sha|${data.scale}|${data.locked}|$decs"
        val changed = mapHashes.put(id, state) != state
        if (!changed && kf == null) return
        val scale = data.scale; val locked = data.locked
        Rec.emitLazy("mapfull", colors.size * 4 / 3 + decs.length + 128, "mapfull") {
            (if (kf != null) "\"kf\":$kf," else "") +
                "\"id\":$id,\"scale\":$scale,\"locked\":$locked,\"sha1\":\"$sha\",\"b64\":\"${Base64.getEncoder().encodeToString(colors)}\"," +
                "\"dec\":$decs,\"odinIgnored\":${(id and 1000) != 0}"
        }
    }

    // Full (FULL_REASONS) queues every loaded chunk, else only dirty. Chunks go out a few per tick (CHUNKS_PER_TICK, ~1 ms) so keyframes never stall a frame; maps, env, chunk list at once.
    private fun keyframe(reason: String) {
        if (!Rec.active) return
        syncSession()
        val level = DevgineerClient.mc.level ?: return
        val kf = Rec.keyframeId
        val loaded = loadedChunks(level)
        if (ChunkCapture.enabled) {
            val keys = if (reason in FULL_REASONS) loaded.toList() else dirty.filter { it in loaded }
            snapshotQueue.removeIf { it.key in keys }
            keys.forEach { snapshotQueue.add(Pending(it, kf, false)) }
        }
        for (id in mapHashes.keys.toList()) level.getMapData(MapId(id))?.let { mapFull(id, it, kf) }
        env(level, kf)
        val p = DevgineerClient.mc.player
        val cx = (p?.blockX ?: 0) shr 4; val cz = (p?.blockZ ?: 0) shr 4
        val list = loaded.joinToString(",") { "[${ChunkPos.getX(it)},${ChunkPos.getZ(it)}]" }
        Rec.emit("kfchunks", "\"kf\":$kf,\"scan\":[$cx,$cz,$SCAN_RADIUS],\"count\":${loaded.size},\"chunks\":[$list]")
    }

    // Cache has no public list -> probe around player.
    private fun loadedChunks(level: ClientLevel): LinkedHashSet<Long> {
        val p = DevgineerClient.mc.player
        val cx = (p?.blockX ?: 0) shr 4; val cz = (p?.blockZ ?: 0) shr 4
        val out = LinkedHashSet<Long>()
        val cache = level.chunkSource
        for (r in 0..SCAN_RADIUS) for (dx in -r..r) for (dz in -r..r) {
            if (maxOf(kotlin.math.abs(dx), kotlin.math.abs(dz)) != r) continue
            if (cache.getChunk(cx + dx, cz + dz, ChunkStatus.FULL, false) != null) out += ChunkPos.pack(cx + dx, cz + dz)
        }
        return out
    }

    // kfchunk: sections copied here, packed on writer thread. kfbe: each save is a fresh unshared tag -> serialized on writer thread. false = chunk gone.
    private fun snapshotChunk(level: ClientLevel, job: Pending): Boolean {
        val x = ChunkPos.getX(job.key); val z = ChunkPos.getZ(job.key)
        val chunk = level.chunkSource.getChunk(x, z, ChunkStatus.FULL, false) ?: return false
        val factory = ChunkCapture.factory() ?: return false
        val secs: List<LevelChunkSection> = chunk.sections.map { it.copy() }
        val minSy = level.minSectionY
        dirty.remove(job.key)
        val tag = if (job.dirtyPass) ",\"dirty\":true" else ""
        val kf = job.kf
        Rec.emitLazy("kfchunk", 4096 + secs.size * 2600, "kfchunk") {
            val sb = StringBuilder(16384)
            sb.append("\"kf\":").append(kf).append(tag).append(",\"x\":").append(x).append(",\"z\":").append(z).append(",\"minSy\":").append(minSy)
            RichJson.member(sb, "s") {
                sb.append('[')
                secs.forEachIndexed { i, sec ->
                    if (i > 0) sb.append(',')
                    sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i)
                    ChunkCapture.section(sb, sec, factory)
                    sb.append('}')
                }
                sb.append(']'); true
            }
            sb.toString()
        }
        val bes = chunk.blockEntities.values.toList()
        if (bes.isNotEmpty()) {
            val ra = level.registryAccess()
            class Be(val x: Int, val y: Int, val z: Int, val type: String, val state: net.minecraft.world.level.block.state.BlockState, val tag: net.minecraft.nbt.CompoundTag?)
            val rows = bes.map { be ->
                val pos = be.blockPos
                Be(pos.x, pos.y, pos.z, BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.type)?.toString() ?: "?", be.blockState,
                    try { be.saveWithoutMetadata(ra) } catch (t: Throwable) { null })
            }
            Rec.emitLazy("kfbe", 64 + 256 * rows.size, "kfbe") {
                val sb = StringBuilder(256 * rows.size)
                sb.append("\"kf\":").append(kf).append(tag).append(",\"x\":").append(x).append(",\"z\":").append(z).append(",\"d\":[")
                rows.forEachIndexed { i, r ->
                    if (i > 0) sb.append(',')
                    sb.append('[').append(r.x).append(',').append(r.y).append(',').append(r.z).append(',')
                    PacketJson.str(sb, r.type); sb.append(',')
                    PacketJson.str(sb, ChunkCapture.stateName(r.state)); sb.append(',')
                    val snbt = r.tag?.let { runCatching { it.toString() }.getOrNull() }
                    if (snbt == null) sb.append("null") else PacketJson.str(sb, snbt)
                    sb.append(']')
                }
                sb.append(']').toString()
            }
        }
        return true
    }

    private fun num(d: Double): String = StringBuilder().also { PacketJson.num(it, d) }.toString()
    private fun num(f: Float): String = StringBuilder().also { PacketJson.num(it, f) }.toString()
}
