package com.devgineerclient.recorder
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.devgineerclient.DevgineerClient
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.*
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.game.*
import net.minecraft.util.*
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.*
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import net.minecraft.world.level.saveddata.maps.*
import java.security.MessageDigest
import java.util.*
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
object RoomKeys {
    fun reset() = com.engineerclient.adr.RoomKeys.reset()
    fun core(room: DungeonRoom) = com.engineerclient.adr.RoomKeys.core(room)
    fun rotationKnown(room: DungeonRoom) = com.engineerclient.adr.RoomKeys.rotationKnown(room)
    fun key(room: DungeonRoom) = com.engineerclient.adr.RoomKeys.key(room)
}
object WorldCapture {
    private var source: String? = null; private val pendingLoads = ConcurrentHashMap<Long, Pair<RecorderSession?, Int>>()
    private val dirty = HashSet<Long>(); private val mapHashes = HashMap<Int, String>()
    private class Pending(val key: Long, val kf: Long, val dirtyPass: Boolean)
    private val snapshotQueue = ArrayDeque<Pending>(); private var lastSession: RecorderSession? = null; private var lastDirtyPassTick = 0
    private const val CHUNKS_PER_TICK = 64; private const val MIN_CHUNKS_PER_TICK = 4; private const val TICK_BUDGET_NS = 1_000_000L
    private const val DIRTY_PASS_TICKS = 20 * 60; private const val SCAN_RADIUS = 40; private val FULL_REASONS = setOf("confirm", "part", "enable", "respawn", "gap")
    fun install() {
        ClientChunkEvents.CHUNK_LOAD.register { _, c -> if (Rec.active) DevgineerClient.safely("recorder chunk load") { chunkEvent("load", c.pos.x, c.pos.z) } }
        ClientChunkEvents.CHUNK_UNLOAD.register { _, c -> if (Rec.active) DevgineerClient.safely("recorder chunk unload") { chunkEvent("unload", c.pos.x, c.pos.z) } }
        on<BlockUpdateEvent>(priority = Int.MIN_VALUE) { if (Rec.active && DevgineerClient.mc.isSameThread) DevgineerClient.safely("recorder blk") { syncSession(); val p = pos; val src = source ?: "local"; val old = old; val now = updated; dirty += ChunkPos.pack(p.x shr 4, p.z shr 4); Rec.emitLazy("blk", 160, "blk") { "\"p\":[${p.x},${p.y},${p.z}],\"old\":${RecorderFiles.q(ChunkCapture.stateName(old))},\"new\":${RecorderFiles.q(ChunkCapture.stateName(now))},\"src\":\"$src\"" } } }
        on<TickEvent.End>(priority = Int.MIN_VALUE) { if (Rec.active) DevgineerClient.safely("recorder world tick") { tick() } }
        Rec.onKeyframe("world", ::keyframe); EventBus.subscribe(this)
    }
    @JvmStatic fun sourceEnter(s: String) { if (Rec.active) source = s }; @JvmStatic fun sourceExit() { source = null }
    @JvmStatic fun mapApplied(packet: ClientboundMapItemDataPacket) { if (Rec.active) DevgineerClient.safely("recorder map") { val level = DevgineerClient.mc.level ?: return@safely; val id = packet.mapId().id(); val data = level.getMapData(packet.mapId()) ?: return@safely; syncSession(); mapFull(id, data, kf = null) } }
    fun chunkPacket(x: Int, z: Int) { if (Rec.active) pendingLoads[ChunkPos.pack(x, z)] = Rec.session to Rec.tick }
    private fun chunkEvent(ev: String, x: Int, z: Int) { val k = ChunkPos.pack(x, z); if (ev == "load") pendingLoads.remove(k); dirty.remove(k); Rec.emit("cchunk", "\"ev\":\"$ev\",\"x\":$x,\"z\":$z") }
    private fun syncSession() { val s = Rec.session; if (s === lastSession) return; lastSession = s; dirty.clear(); mapHashes.clear(); snapshotQueue.clear(); lastDirtyPassTick = Rec.tick }
    private fun tick() {
        syncSession(); val level = DevgineerClient.mc.level ?: return
        if (pendingLoads.isNotEmpty()) { val it = pendingLoads.entries.iterator(); while (it.hasNext()) { val (key, at) = it.next(); val (s, t) = at; if (s !== Rec.session) it.remove() else if (Rec.tick - t > 2) { it.remove(); Rec.emit("cchunk", "\"ev\":\"ignored\",\"x\":${ChunkPos.getX(key)},\"z\":${ChunkPos.getZ(key)}") } } }
        if (Rec.tick % 20 == 0) env(level)
        if (snapshotQueue.isEmpty() && Rec.tick - lastDirtyPassTick >= DIRTY_PASS_TICKS) { lastDirtyPassTick = Rec.tick; if (ChunkCapture.enabled) dirty.toList().forEach { snapshotQueue.add(Pending(it, Rec.keyframeId, true)) } }
        var n = 0; val t0 = System.nanoTime(); while (n < CHUNKS_PER_TICK && (n < MIN_CHUNKS_PER_TICK || System.nanoTime() - t0 < TICK_BUDGET_NS)) { val job = snapshotQueue.poll() ?: break; if (snapshotChunk(level, job)) n++ }
    }
    private fun env(level: ClientLevel, kf: Long? = null) {
        val wb = level.worldBorder; val body = J(192).n("clock", level.defaultClockTime).n("gameTime", level.gameTime).n("rain", level.getRainLevel(1f)).n("thunder", level.getThunderLevel(1f)).safe("border") { RichJson.nums(it, wb.centerX, wb.centerZ, wb.size) }.s("gameMode", DevgineerClient.mc.gameMode?.playerMode?.name).n("minY", level.minY).n("height", level.height).toString()
        if (kf != null) { Rec.changed("env", body); Rec.emit("env", "\"kf\":$kf,$body") } else if (Rec.changed("env", body)) Rec.emit("env", body)
    }
    private fun mapFull(id: Int, data: MapItemSavedData, kf: Long?) {
        val colors = data.colors.clone(); val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1").digest(colors))
        val decs = StringBuilder().apply { RichJson.arr(this, data.decorations) { sb, d -> sb.append('['); PacketJson.str(sb, d.type().unwrapKey().map { it.identifier().toString() }.orElse("?")); sb.append(',').append(d.x()).append(',').append(d.y()).append(',').append(d.rot()).append(','); RichJson.comp(sb, d.name().orElse(null)); sb.append(']') } }.toString()
        val state = "$sha|${data.scale}|${data.locked}|$decs"; if (mapHashes.put(id, state) == state && kf == null) return; val scale = data.scale; val locked = data.locked
        Rec.emitLazy("mapfull", colors.size * 4 / 3 + decs.length + 128, "mapfull") { "${if (kf != null) "\"kf\":$kf," else ""}\"id\":$id,\"scale\":$scale,\"locked\":$locked,\"sha1\":\"$sha\",\"b64\":\"${Base64.getEncoder().encodeToString(colors)}\",\"dec\":$decs,\"odinIgnored\":${(id and 1000) != 0}" }
    }
    private fun keyframe(reason: String) {
        if (!Rec.active) return; syncSession(); val level = DevgineerClient.mc.level ?: return; val kf = Rec.keyframeId; val loaded = loadedChunks(level)
        if (ChunkCapture.enabled) { val keys = if (reason in FULL_REASONS) loaded.toList() else dirty.filter { it in loaded }; snapshotQueue.removeIf { it.key in keys }; keys.forEach { snapshotQueue.add(Pending(it, kf, false)) } }
        for (id in mapHashes.keys.toList()) level.getMapData(MapId(id))?.let { mapFull(id, it, kf) }; env(level, kf)
        val p = DevgineerClient.mc.player; val cx = (p?.blockX ?: 0) shr 4; val cz = (p?.blockZ ?: 0) shr 4
        Rec.emit("kfchunks", "\"kf\":$kf,\"scan\":[$cx,$cz,$SCAN_RADIUS],\"count\":${loaded.size},\"chunks\":[${loaded.joinToString(",") { "[${ChunkPos.getX(it)},${ChunkPos.getZ(it)}]" }}]")
    }
    private fun loadedChunks(level: ClientLevel): LinkedHashSet<Long> {
        val p = DevgineerClient.mc.player; val cx = (p?.blockX ?: 0) shr 4; val cz = (p?.blockZ ?: 0) shr 4; val out = LinkedHashSet<Long>(); val cache = level.chunkSource
        for (r in 0..SCAN_RADIUS) for (dx in -r..r) for (dz in -r..r) if (maxOf(abs(dx), abs(dz)) == r && cache.getChunk(cx + dx, cz + dz, ChunkStatus.FULL, false) != null) out += ChunkPos.pack(cx + dx, cz + dz); return out
    }
    private fun snapshotChunk(level: ClientLevel, job: Pending): Boolean {
        val x = ChunkPos.getX(job.key); val z = ChunkPos.getZ(job.key); val chunk = level.chunkSource.getChunk(x, z, ChunkStatus.FULL, false) ?: return false; val factory = ChunkCapture.factory() ?: return false
        val secs = chunk.sections.map { it.copy() }; val minSy = level.minSectionY; dirty.remove(job.key); val tag = if (job.dirtyPass) ",\"dirty\":true" else ""; val kf = job.kf
        Rec.emitLazy("kfchunk", 4096 + secs.size * 2600, "kfchunk") {
            StringBuilder(16384).apply { append("\"kf\":").append(kf).append(tag).append(",\"x\":").append(x).append(",\"z\":").append(z).append(",\"minSy\":").append(minSy); RichJson.member(this, "s") { RichJson.arr(this, secs.withIndex()) { sb, (i, sec) -> sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i); ChunkCapture.section(sb, sec, factory); sb.append('}') }; true } }.toString()
        }
        val bes = chunk.blockEntities.values.toList()
        if (bes.isNotEmpty()) {
            val ra = level.registryAccess(); class Be(val x: Int, val y: Int, val z: Int, val type: String, val state: BlockState, val tag: CompoundTag?)
            val rows = bes.map { be -> val pos = be.blockPos; Be(pos.x, pos.y, pos.z, BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.type)?.toString() ?: "?", be.blockState, try { be.saveWithoutMetadata(ra) } catch (_: Throwable) { null }) }
            Rec.emitLazy("kfbe", 64 + 256 * rows.size, "kfbe") {
                StringBuilder(256 * rows.size).apply { append("\"kf\":").append(kf).append(tag).append(",\"x\":").append(x).append(",\"z\":").append(z).append(",\"d\":"); RichJson.arr(this, rows) { sb, r -> sb.append('[').append(r.x).append(',').append(r.y).append(',').append(r.z).append(','); PacketJson.str(sb, r.type); sb.append(','); PacketJson.str(sb, ChunkCapture.stateName(r.state)); sb.append(','); RichJson.str(sb, r.tag?.let { runCatching { it.toString() }.getOrNull() }); sb.append(']') } }.toString()
            }
        }
        return true
    }
}
object ChunkCapture {
    @Volatile var enabled = true; @Volatile private var factoryFor: RegistryAccess? = null; @Volatile private var factoryCached: PalettedContainerFactory? = null
    private class Dim(val minY: Int, val height: Int, val session: RecorderSession?); @Volatile private var dim: Dim? = null
    private class BeRow(val x: Int, val y: Int, val z: Int, val type: String, val tag: CompoundTag?)
    fun factory(): PalettedContainerFactory? { val ra = runCatching { DevgineerClient.mc.connection?.registryAccess() }.getOrNull() ?: return null; if (factoryFor === ra) factoryCached?.let { return it }; return (runCatching { PalettedContainerFactory.create(ra) }.getOrNull() ?: return null).also { factoryCached = it; factoryFor = ra } }
    fun observe(p: Packet<*>) { val info = when (p) { is ClientboundLoginPacket -> p.commonPlayerSpawnInfo(); is ClientboundRespawnPacket -> p.commonPlayerSpawnInfo(); else -> return }; runCatching { info.dimensionType().value() }.getOrNull()?.let { dim = Dim(it.minY(), it.height(), Rec.session) } }
    fun worldHeight(): Pair<Int, Int>? = dim?.takeIf { it.session === Rec.session }?.let { it.minY to it.height } ?: runCatching { DevgineerClient.mc.level }.getOrNull()?.let { it.minY to it.height }
    fun capture(p: ClientboundLevelChunkWithLightPacket): () -> String {
        val x = p.x; val z = p.z; runCatching { WorldCapture.chunkPacket(x, z) }; if (!enabled) return { "{\"x\":$x,\"z\":$z,\"off\":true}" }
        return try {
            val factory = factory() ?: return PacketJson.capture(p); val (minY, height) = worldHeight() ?: return PacketJson.capture(p)
            val data = p.chunkData; val hm = data.heightmaps.entries.map { it.key to it.value.clone() }; val bes = ArrayList<BeRow>()
            data.forEachBlockEntityTag(x, z) { pos, type, tag -> bes += BeRow(pos.x, pos.y, pos.z, BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type)?.toString() ?: type.toString(), tag?.copy()) }
            val light = RichJson.copyLight(p.lightData); val minSy = minY shr 4; val est = 2L * runCatching { data.readBuffer.readableBytes() }.getOrDefault(0) + light.bytes + 256L * bes.size + hm.sumOf { 8L * it.second.size } + 1024
            Sized(est.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) { chunkBody(x, z, minY, height, minSy, factory, data, hm, bes, light) }
        } catch (t: Throwable) { ({ "{\"x\":$x,\"z\":$z,\"@error\":${RecorderFiles.q(t.toString())}}" }) }
    }
    private fun chunkBody(x: Int, z: Int, minY: Int, height: Int, minSy: Int, factory: PalettedContainerFactory, data: ClientboundLevelChunkPacketData, hm: List<Pair<Heightmap.Types, LongArray>>, bes: List<BeRow>, light: RichJson.LightCopy): String =
        StringBuilder(16384).apply {
            append("{\"x\":").append(x).append(",\"z\":").append(z).append(",\"minSy\":").append(minSy); RichJson.member(this, "s") { sections(this, data.readBuffer, minSy, factory); true }
            RichJson.member(this, "be") { RichJson.arr(this, bes) { o, b -> o.append('[').append(b.x).append(',').append(b.y).append(',').append(b.z).append(','); PacketJson.str(o, b.type); o.append(','); RichJson.str(o, b.tag?.toString()); o.append(']') }; true }
            RichJson.member(this, "hm") { heightmaps(this, hm, minY, height); true }; RichJson.member(this, "light") { RichJson.writeLight(this, light, minSy); true }; append('}')
        }.toString()
    private fun sections(sb: StringBuilder, buf: FriendlyByteBuf, minSy: Int, factory: PalettedContainerFactory) {
        sb.append('['); var i = 0
        while (buf.readableBytes() > 0) {
            if (i > 0) sb.append(','); val at = buf.readerIndex(); val nonEmpty = if (buf.readableBytes() >= 4) buf.getShort(at).toInt() else -1; val fluid = if (buf.readableBytes() >= 4) buf.getShort(at + 2).toInt() else -1; val sec = LevelChunkSection(factory)
            try { sec.read(buf) } catch (t: Throwable) { buf.readerIndex(at); val rest = ByteArray(buf.readableBytes()).also { buf.readBytes(it) }; sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i).append(",\"@error\":"); PacketJson.str(sb, t.toString()); sb.append(",\"rest\":"); RichJson.b64(sb, rest); sb.append('}'); break }
            sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i).append(",\"n\":").append(nonEmpty).append(",\"fl\":").append(fluid); section(sb, sec, factory); sb.append('}'); i++
        }; sb.append(']')
    }
    fun section(sb: StringBuilder, sec: LevelChunkSection, factory: PalettedContainerFactory) { RichJson.member(sb, "pal") { container(sb, "rle", sec.states.pack(factory.blockStatesStrategy()), 4096) { BlockStateParser.serialize(it) }; true }; RichJson.member(sb, "bio") { container(sb, "bioRle", sec.biomes.pack(factory.biomeStrategy()), 64, ::biomeId); true } }
    fun biomeId(h: Holder<Biome>): String = h.unwrapKey().map { it.identifier().toString() }.orElse("@unregistered")
    fun <T : Any> container(sb: StringBuilder, rleKey: String, packed: PalettedContainerRO.PackedData<T>, size: Int, name: (T) -> String) { val pal = packed.paletteEntries(); RichJson.arr(sb, pal) { o, e -> PacketJson.str(o, name(e)) }; if (pal.size > 1) { sb.append(",\"").append(rleKey).append("\":"); writeRle(sb, indices(packed, size)) } }
    fun <T : Any> indices(packed: PalettedContainerRO.PackedData<T>, size: Int): IntArray { val bits = packed.bitsPerEntry(); val longs = packed.storage().map { it.toArray() }.orElse(null); if (longs == null || bits <= 0) return IntArray(size); return SimpleBitStorage(bits, size, longs).let { s -> IntArray(size) { s.get(it) } } }
    fun rle(values: IntArray): IntArray { if (values.isEmpty()) return IntArray(0); val out = ArrayList<Int>(); var cur = values[0]; var n = 1; for (i in 1 until values.size) if (values[i] == cur) n++ else { out += n; out += cur; cur = values[i]; n = 1 }; out += n; out += cur; return out.toIntArray() }
    fun writeRle(sb: StringBuilder, values: IntArray) { sb.append('['); rle(values).forEachIndexed { i, v -> if (i > 0) sb.append(','); sb.append(v) }; sb.append(']') }
    private fun heightmaps(sb: StringBuilder, hm: List<Pair<Heightmap.Types, LongArray>>, minY: Int, height: Int) {
        sb.append('{'); hm.forEachIndexed { i, (type, longs) -> if (i > 0) sb.append(','); PacketJson.str(sb, type.serializationKey); sb.append(':'); val h = try { heights(longs, minY, height) } catch (_: Throwable) { null }; if (h == null) { sb.append("{\"raw\":["); longs.forEachIndexed { j, l -> if (j > 0) sb.append(','); PacketJson.num(sb, l) }; sb.append("]}") } else { sb.append('['); h.forEachIndexed { j, v -> if (j > 0) sb.append(','); sb.append(v) }; sb.append(']') } }; sb.append('}')
    }
    fun heights(longs: LongArray, minY: Int, height: Int): IntArray = SimpleBitStorage(Mth.ceillog2(height + 1), 256, longs).let { s -> IntArray(256) { s.get(it) + minY } }
    fun biomes(p: ClientboundChunksBiomesPacket): () -> String {
        if (!enabled) return PacketJson.capture(p)
        return try {
            val factory = factory() ?: return PacketJson.capture(p); val (minY, _) = worldHeight() ?: return PacketJson.capture(p); val list = p.chunkBiomeData(); val minSy = minY shr 4
            ({ StringBuilder(1024).apply { append("{\"chunks\":"); RichJson.arr(this, list) { sb, d -> sb.append("{\"x\":").append(d.pos().x).append(",\"z\":").append(d.pos().z).append(",\"minSy\":").append(minSy); RichJson.member(sb, "s") { val buf = d.readBuffer; sb.append('['); var i = 0; while (buf.readableBytes() > 0) { if (i > 0) sb.append(','); val sec = LevelChunkSection(factory); sec.readBiomes(buf); sb.append("{\"i\":").append(i).append(",\"y\":").append(minSy + i); RichJson.member(sb, "bio") { container(sb, "bioRle", sec.biomes.pack(factory.biomeStrategy()), 64, ::biomeId); true }; sb.append('}'); i++ }; sb.append(']'); true }; sb.append('}') }; append('}') }.toString() })
        } catch (_: Throwable) { PacketJson.capture(p) }
    }
    fun stateName(s: BlockState): String = BlockStateParser.serialize(s)
}
