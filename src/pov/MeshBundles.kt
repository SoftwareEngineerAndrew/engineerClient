package com.engineerclient.pov

import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.Rot
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.SharedConstants
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.*
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import java.io.*
import java.net.*
import java.net.http.*
import java.nio.*
import java.nio.channels.FileChannel
import java.nio.file.*
import java.time.Duration
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.*
import kotlin.math.sqrt

object MeshDisk {
    private const val FORMAT = 4
    class Entry(val offset: Long, val count: Int, val length: Int)
    val dir: Path = FabricLoader.getInstance().configDir.resolve("engineerclient").resolve("pov-cache")
    private val index = ConcurrentHashMap<String, Entry>()
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "pose pov mesh cache").apply { isDaemon = true } }
    @Volatile private var file: Path? = null; @Volatile private var reader: RandomAccessFile? = null
    @Volatile var ready = false; private set
    private var atlasSeen: String? = null; private var checkedAt = 0L
    private val CHECK_BLOCKS = arrayOf(Blocks.STONE, Blocks.STONE_BRICKS, Blocks.COBBLESTONE, Blocks.OAK_PLANKS, Blocks.GLASS, Blocks.BEDROCK, Blocks.WATER)

    fun check(): Boolean {
        val now = System.currentTimeMillis(); if (atlasSeen != null && now - checkedAt < 1000) return false
        checkedAt = now; val models = Minecraft.getInstance().modelManager.blockStateModelSet
        val ap = buildString { for (b in CHECK_BLOCKS) models.getParticleMaterial(b.defaultBlockState()).sprite().let { append('|').append(it.u0).append(',').append(it.v0).append(',').append(it.u1).append(',').append(it.v1) } }
        if (ap == atlasSeen) return false
        val first = atlasSeen == null; atlasSeen = ap; MeshCodec.atlasChanged(); if (first) open(); return !first
    }

    private fun open() {
        val path = dir.resolve("${Integer.toHexString("$FORMAT|${SharedConstants.getCurrentVersion().name()}".hashCode())}.bin"); file = path
        writer.execute {
            runCatching {
                Files.createDirectories(dir)
                if (Files.exists(path)) {
                    val size = Files.size(path); var at = 0L
                    runCatching { DataInputStream(Files.newInputStream(path).buffered()).use { inp ->
                        while (at < size) {
                            val key = inp.readUTF(); val count = inp.readInt(); val len = inp.readInt()
                            val data = at + 2 + key.toByteArray(Charsets.UTF_8).size + 8
                            if (len < 0 || data + len > size) break
                            inp.skipNBytes(len.toLong()); index[key] = Entry(data, count, len); at = data + len
                        }
                    } }
                    if (at < size) FileChannel.open(path, StandardOpenOption.WRITE).use { it.truncate(at) }
                }
            }
            reader = runCatching { if (Files.exists(path)) RandomAccessFile(path.toFile(), "r") else null }.getOrNull()
            runCatching { Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".bin") && it != path }.forEach { Files.deleteIfExists(it) } } }
            ready = true
        }
    }

    fun has(key: String) = index.containsKey(key)
    fun read(key: String): Pair<Int, ByteArray>? {
        repeat(2) {
            val e = index[key] ?: return null; if (e.length == 0) return e.count to ByteArray(0)
            val r = reader ?: return null; val bytes = ByteArray(e.length)
            if (runCatching { synchronized(r) { r.seek(e.offset); r.readFully(bytes) } }.isSuccess) return e.count to bytes
        }
        return null
    }

    fun compact(live: String) {
        writer.execute {
            val path = file ?: return@execute; val r = reader ?: return@execute; val tmp = path.resolveSibling("${path.fileName}.tmp")
            runCatching {
                fun head(k: String) = 2L + k.toByteArray(Charsets.UTF_8).size + 8
                val keep = index.entries.filter { !it.key.startsWith("b/") || it.key.startsWith(live) }.map { it.key to it.value }
                if (keep.sumOf { (k, e) -> head(k) + e.length } > Files.size(path) * 3 / 4) return@execute
                val fresh = HashMap<String, Entry>()
                DataOutputStream(Files.newOutputStream(tmp).buffered()).use { out ->
                    var at = 0L
                    for ((k, e) in keep) {
                        val bytes = ByteArray(e.length); synchronized(r) { r.seek(e.offset); r.readFully(bytes) }
                        out.writeUTF(k); out.writeInt(e.count); out.writeInt(e.length); out.write(bytes)
                        val h = head(k); fresh[k] = Entry(at + h, e.count, e.length); at += h + e.length
                    }
                }
                synchronized(r) { r.close(); Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING); index.keys.retainAll(fresh.keys); index.putAll(fresh); reader = RandomAccessFile(path.toFile(), "r") }
            }.onFailure {
                EngineerClient.logger.warn("[pose pov] mesh cache compaction failed", it)
                runCatching { synchronized(r) { r.close() } }; runCatching { Files.deleteIfExists(tmp) }
                reader = runCatching { RandomAccessFile(path.toFile(), "r") }.getOrNull()
            }
        }
    }

    fun write(key: String, count: Int, bytes: ByteArray) {
        val path = file ?: return
        writer.execute {
            if (file != path || index.containsKey(key)) return@execute
            runCatching {
                val start = if (Files.exists(path)) Files.size(path) else 0L
                DataOutputStream(Files.newOutputStream(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND).buffered()).use { it.writeUTF(key); it.writeInt(count); it.writeInt(bytes.size); it.write(bytes) }
                if (reader == null) reader = RandomAccessFile(path.toFile(), "r")
                index[key] = Entry(start + 2 + key.toByteArray(Charsets.UTF_8).size + 8, count, bytes.size)
            }
        }
    }
}

object MeshCodec {
    const val VERTEX = 24; const val GROUPS = 7; private const val QUAD = 3 + 4 * 14
    val SHADE = floatArrayOf(0.5f, 1f, 0.8f, 0.8f, 0.6f, 0.6f)

    class Sprites(val list: List<TextureAtlasSprite>, private val atlas: TextureAtlas) {
        private val grid = HashMap<Int, ArrayList<TextureAtlasSprite>>()
        init { for (s in list) for (gx in cell(s.u0)..cell(s.u1)) for (gy in cell(s.v0)..cell(s.v1)) grid.getOrPut(gx * 1024 + gy) { ArrayList(2) } += s }
        private fun cell(f: Float) = (f * 512).toInt().coerceIn(0, 511)
        fun at(u: Float, v: Float) = grid[cell(u) * 1024 + cell(v)]?.firstOrNull { u >= it.u0 && u <= it.u1 && v >= it.v0 && v <= it.v1 }
        fun named(id: String): TextureAtlasSprite = Identifier.tryParse(id)?.let { atlas.getSprite(it) } ?: atlas.missingSprite()
    }

    @Volatile private var sprites: Sprites? = null
    fun atlasChanged() { sprites = null }
    fun sprites(): Sprites? = sprites ?: runCatching {
        val atlas = Minecraft.getInstance().textureManager.getTexture(TextureAtlas.LOCATION_BLOCKS) as TextureAtlas
        @Suppress("UNCHECKED_CAST")
        Sprites(TextureAtlas::class.java.getDeclaredField("sprites").apply { isAccessible = true }.get(atlas) as List<TextureAtlasSprite>, atlas)
    }.getOrNull()?.also { sprites = it }

    private fun q(p: Float) = ((p + 64f) * 128f + 0.5f).toInt().coerceIn(0, 65535)
    private fun local(f: Float, a: Float, b: Float) = if (b <= a) 0 else ((f - a) / (b - a) * 65535f + 0.5f).toInt().coerceIn(0, 65535)

    fun facing(b: ByteBuffer, at: Int): Int {
        fun c(k: Int, o: Int) = b.getFloat(at + k * VERTEX + o)
        val ax = c(1, 0) - c(0, 0); val ay = c(1, 4) - c(0, 4); val az = c(1, 8) - c(0, 8)
        val bx = c(2, 0) - c(0, 0); val by = c(2, 4) - c(0, 4); val bz = c(2, 8) - c(0, 8)
        val nx = ay * bz - az * by; val ny = az * bx - ax * bz; val nz = ax * by - ay * bx
        val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat(); if (len < 1e-6f) return 6
        return when { ny / len > 0.999f -> 1; ny / len < -0.999f -> 0; nz / len > 0.999f -> 3; nz / len < -0.999f -> 2; nx / len > 0.999f -> 5; nx / len < -0.999f -> 4; else -> 6 }
    }

    fun encode(vertices: ByteBuffer, shades: ByteArray, shadeCount: Int, names: MutableMap<String, Int>): ByteArray? {
        val sp = sprites() ?: return null; val b = vertices.duplicate().order(ByteOrder.nativeOrder())
        val base = b.position(); val quads = b.remaining() / (VERTEX * 4)
        val group = IntArray(quads) { facing(b, base + it * VERTEX * 4) }
        val counts = IntArray(GROUPS); for (g in group) counts[g]++
        val body = ByteBuffer.allocate(4 * GROUPS + quads * QUAD).order(ByteOrder.BIG_ENDIAN)
        for (c in counts) body.putInt(c)
        for (g in 0 until GROUPS) for (qi in 0 until quads) {
            if (group[qi] != g) continue
            val at = base + qi * VERTEX * 4; var cu = 0f; var cv = 0f
            for (k in 0 until 4) { cu += b.getFloat(at + k * VERTEX + 12); cv += b.getFloat(at + k * VERTEX + 16) }
            val s = sp.at(cu / 4, cv / 4) ?: return null
            body.putShort(names.getOrPut(s.contents().name().toString()) { names.size }.toShort())
            body.put(if (qi < shadeCount) shades[qi] else 1)
            for (k in 0 until 4) {
                val v = at + k * VERTEX
                body.putShort(q(b.getFloat(v)).toShort()).putShort(q(b.getFloat(v + 4)).toShort()).putShort(q(b.getFloat(v + 8)).toShort())
                body.putShort(local(b.getFloat(v + 12), s.u0, s.u1).toShort()).putShort(local(b.getFloat(v + 16), s.v0, s.v1).toShort()).putInt(b.getInt(v + 20))
            }
        }
        return ByteArrayOutputStream(body.position() / 3).also { out -> DeflaterOutputStream(out).use { it.write(body.array(), 0, body.position()) } }.toByteArray()
    }

    fun turn(d: Int, rot: Rot): Int {
        if (d < 2 || d > 5 || rot == Rot.SOUTH) return d
        var x = when (d) { 4 -> -1; 5 -> 1; else -> 0 }; var z = when (d) { 2 -> -1; 3 -> 1; else -> 0 }
        when (rot) { Rot.NORTH -> { x = -x; z = -z }; Rot.WEST -> { val t = x; x = -z; z = t }; Rot.EAST -> { val t = x; x = z; z = -t }; else -> {} }
        return when { z < 0 -> 2; z > 0 -> 3; x < 0 -> 4; else -> 5 }
    }
    fun turnX(rot: Rot, x: Float, z: Float, w: Int, d: Int) = when (rot) { Rot.SOUTH -> x; Rot.NORTH -> w - x; Rot.WEST -> d - z; Rot.EAST -> z }
    fun turnZ(rot: Rot, x: Float, z: Float, w: Int, d: Int) = when (rot) { Rot.SOUTH -> z; Rot.NORTH -> d - z; Rot.WEST -> x; Rot.EAST -> w - x }

    private class BAOS : ByteArrayOutputStream(65536) { fun raw(): ByteArray = buf }
    private val infOut = ThreadLocal.withInitial { BAOS() }; private val infChunk = ThreadLocal.withInitial { ByteArray(65536) }; private val corners = ThreadLocal.withInitial { FloatArray(12) }

    fun decode(packed: ByteArray, off: Int, len: Int, sprites: IntArray, rot: Rot, w: Int, d: Int, out: CompactMesh.Quads, cut: RoomCut? = null, pockets: Boolean = false) {
        out.clear(); val inf = Inflater(); val o = infOut.get(); o.reset(); val chunk = infChunk.get()
        try { inf.setInput(packed, off, len); while (!inf.finished()) { val n = inf.inflate(chunk); if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break; o.write(chunk, 0, n) } } finally { inf.end() }
        val b = ByteBuffer.wrap(o.raw(), 0, o.size()); val counts = IntArray(GROUPS) { b.getInt() }; val total = counts.sum()
        require(o.size() == 4 * GROUPS + total * QUAD) { "bad piece" }
        val ratio = FloatArray(6) { s -> SHADE[turn(s, rot)] / SHADE[s] }; val at = corners.get(); var group = 0; var left = counts[0]
        for (qi in 0 until total) {
            while (left == 0) left = counts[++group]; left--
            val start = b.position(); b.position(start + 3)
            for (c in 0 until 4) { at[c * 3] = (b.getShort().toInt() and 0xFFFF) / 128f - 64f; at[c * 3 + 1] = (b.getShort().toInt() and 0xFFFF) / 128f - 64f; at[c * 3 + 2] = (b.getShort().toInt() and 0xFFFF) / 128f - 64f; b.position(b.position() + 8) }
            if (cut != null && cut.drops(group, at, pockets)) continue
            b.position(start); val name = b.getShort().toInt() and 0xFFFF; val k = ratio[b.get().toInt().coerceIn(0, 5)]
            val i = out.add(sprites.getOrElse(name) { 0 }, if (group < 6) turn(group, rot) else 6)
            for (c in 0 until 4) {
                b.position(b.position() + 6); val x = at[c * 3]; val z = at[c * 3 + 2]
                out.pos[i * 12 + c * 3] = turnX(rot, x, z, w, d); out.pos[i * 12 + c * 3 + 1] = at[c * 3 + 1]; out.pos[i * 12 + c * 3 + 2] = turnZ(rot, x, z, w, d)
                out.uv[i * 8 + c * 2] = (b.getShort().toInt() and 0xFFFF) / 65535f; out.uv[i * 8 + c * 2 + 1] = (b.getShort().toInt() and 0xFFFF) / 65535f
                val col = b.getInt(); out.col[i * 4 + c] = if (k == 1f) col else shaded(col, k)
            }
        }
    }

    private fun shaded(c: Int, k: Float): Int {
        fun ch(v: Int) = ((v and 255) * k + 0.5f).toInt().coerceIn(0, 255)
        return if (ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN) (c and 0xFF000000.toInt()) or (ch(c shr 16) shl 16) or (ch(c shr 8) shl 8) or ch(c)
        else (ch(c ushr 24) shl 24) or (ch(c shr 16) shl 16) or (ch(c shr 8) shl 8) or (c and 255)
    }
}

object MeshBundles {
    private const val MAGIC = 0x50505632; private const val SITE = "https://undonecoffee.com/adr/mesh/"; private const val MAX_BYTES = 48 shl 20
    private const val FETCHING = 1; private const val BUILD = 2; private const val PREFETCH_BYTES_PER_S = 4_000_000L

    class Bundle(val name: String, val names: Array<String>, val places: IntArray, val offs: IntArray, val lens: IntArray, val data: ByteArray, private val visAt: Int, private val visLen: Int) {
        fun sees(from: Int, to: Int) = visLen == 0 || from !in places.indices || to < 0 || to >= visLen * 8 || ((data[visAt + from * visLen + (to shr 3)].toInt() shr (to and 7)) and 1) != 0
        val hasSight get() = visLen > 0
        private val byPlace = HashMap<Int, Int>(places.size * 2).also { m -> places.forEachIndexed { i, p -> m[p] = i } }
        fun find(lx: Int, ly: Int, lz: Int) = byPlace[place(lx, ly, lz)] ?: -1
        val id = ids.incrementAndGet()
        @Volatile private var spriteIdx: IntArray? = null; @Volatile private var spriteGen = -1
        fun spriteIndices(): IntArray? {
            val gen = CompactMesh.SpriteTable.generation; spriteIdx?.takeIf { spriteGen == gen }?.let { return it }
            if (!CompactMesh.SpriteTable.ready) return null; val sp = MeshCodec.sprites() ?: return null
            return IntArray(names.size) { CompactMesh.SpriteTable.of(sp.named(names[it])) }.also { spriteIdx = it; spriteGen = gen }
        }
    }

    private val ids = AtomicInteger()
    fun place(lx: Int, ly: Int, lz: Int) = ((lx and 0xFF) shl 16) or ((ly and 0xFF) shl 8) or (lz and 0xFF)
    fun placeX(p: Int) = (p shr 16) and 0xFF; fun placeY(p: Int) = (p shr 8).toByte().toInt(); fun placeZ(p: Int) = p and 0xFF

    fun serialize(names: Map<String, Int>, places: IntArray, pieces: Array<ByteArray>, sight: Array<ByteArray>?): ByteArray {
        val out = ByteArrayOutputStream(pieces.sumOf { it.size } + 4096)
        DataOutputStream(out).use { d ->
            d.writeInt(MAGIC); val ordered = names.entries.sortedBy { it.value }; d.writeShort(ordered.size); for (e in ordered) d.writeUTF(e.key)
            d.writeInt(places.size); for (i in places.indices) { d.writeInt(places[i]); d.writeInt(pieces[i].size) }
            val visLen = sight?.firstOrNull()?.size ?: 0; d.writeInt(visLen); if (visLen > 0) for (s in sight!!) { require(s.size == visLen); d.write(s) }
            for (p in pieces) d.write(p)
        }
        return out.toByteArray()
    }

    fun parse(name: String, bytes: ByteArray): Bundle {
        val d = DataInputStream(ByteArrayInputStream(bytes)); require(d.readInt() == MAGIC) { "not a bundle" }
        val names = Array(d.readUnsignedShort()) { d.readUTF() }; val n = d.readInt(); require(n in 0..100_000)
        val places = IntArray(n); val lens = IntArray(n); for (i in 0 until n) { places[i] = d.readInt(); lens[i] = d.readInt(); require(lens[i] >= 0) }
        val visLen = d.readInt(); require(visLen in 0..4096); val visAt = bytes.size - d.available()
        val offs = IntArray(n); var at = visAt + visLen * n; for (i in 0 until n) { offs[i] = at; at += lens[i] }
        require(at == bytes.size) { "bundle length" }; return Bundle(name, names, places, offs, lens, bytes, visAt, visLen)
    }

    private val loaded = ConcurrentHashMap<String, Bundle>(); private val state = ConcurrentHashMap<String, Int>()
    private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "pose pov bundles").apply { isDaemon = true } }
    private val prefetcher = Executors.newSingleThreadExecutor { r -> Thread(r, "pov previews prefetch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build() }
    @Volatile var offline = false; @Volatile var version = ""; @Volatile private var prefetched = ""
    private fun key(name: String) = "b/$version/$name"

    fun get(name: String): Bundle? {
        loaded[name]?.let { return it }
        if (version.isEmpty() || !MeshDisk.ready || state.putIfAbsent(name, FETCHING) != null) return null
        io.execute {
            val disk = MeshDisk.read(key(name))?.second?.let { runCatching { parse(name, it) }.getOrNull() }
            if (disk != null) { loaded[name] = disk; state.remove(name); return@execute }
            if (offline) { state[name] = BUILD; return@execute }
            val got = runCatching { download(name) }.getOrNull(); val b = got?.let { runCatching { parse(name, it) }.getOrNull() }
            if (b != null) { MeshDisk.write(key(name), 0, got); loaded[name] = b; state.remove(name) } else state[name] = BUILD
        }
        return null
    }

    fun prefetch(names: List<String>) {
        if (version.isEmpty() || offline || prefetched == version) return
        prefetched = version; val v = version
        prefetcher.execute {
            for (name in names) {
                if (version != v || offline) return@execute
                if (loaded.containsKey(name) || MeshDisk.has(key(name)) || state.putIfAbsent(name, FETCHING) != null) continue
                val t0 = System.nanoTime(); val got = runCatching { download(name) }.getOrNull()
                if (got != null && runCatching { parse(name, got) }.isSuccess) MeshDisk.write(key(name), 0, got)
                state.remove(name); val wait = (got?.size ?: 0) * 1000L / PREFETCH_BYTES_PER_S - (System.nanoTime() - t0) / 1_000_000
                if (wait > 0) Thread.sleep(wait)
            }
        }
    }

    private fun download(name: String): ByteArray? {
        val res = http.send(HttpRequest.newBuilder(URI.create(SITE + version + "/" + URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20"))).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (res.statusCode() != 200) { res.body().close(); return null }
        return res.body().use { it.readNBytes(MAX_BYTES + 1) }.takeIf { it.size <= MAX_BYTES }
    }

    fun needsBuild(name: String) = state[name] == BUILD
    fun built(name: String, bytes: ByteArray): Bundle = parse(name, bytes).also { MeshDisk.write(key(name), 0, bytes); loaded[name] = it; state.remove(name) }
    val count get() = loaded.size
}

object PiecePool {
    private const val POOL_VERTICES = 1 shl 21; private const val MAX_POOLS = 8; private const val IDLE_MS = 60_000L; private const val CROWDED_IDLE_MS = 2_000L; private const val IN_FLIGHT = 64

    class Resident internal constructor(val buffer: GpuBuffer, val first: Int, val counts: IntArray, internal val pool: Pool, internal val vertices: Int) { internal var usedAt = 0L }
    internal class Pool(val buffer: GpuBuffer, val vertices: Int) {
        val free = TreeMap<Int, Int>().apply { put(0, vertices) }; var used = 0
        fun alloc(n: Int): Int { for ((at, len) in free) if (len >= n) { free.remove(at); if (len > n) free[at + n] = len - n; used += n; return at }; return -1 }
        fun allocAt(at: Int, n: Int): Int {
            val (s, len) = free.floorEntry(at) ?: return -1; if (s + len < at + n) return -1
            free.remove(s); if (at > s) free[s] = at - s; if (s + len > at + n) free[at + n] = s + len - at - n; used += n; return at
        }
        fun release(at: Int, n: Int) {
            used -= n; var start = at; var len = n
            free.floorEntry(at)?.let { (s, l) -> if (s + l == at) { free.remove(s); start = s; len += l } }
            free[start + len]?.let { l -> free.remove(start + len); len += l }; free[start] = len
        }
    }
    private class Want(val bundle: MeshBundles.Bundle, val piece: Int, val rot: Rot, val w: Int, val d: Int, val room: KnownWorld.Room?, val pockets: Boolean, var priority: Double)
    private class Done(val key: Long, val epoch: Int, val packed: CompactMesh.Packed?, val room: Long)

    private val pools = ArrayList<Pool>(); private val resident = HashMap<Long, Resident>(); private val empty = HashSet<Long>()
    private val wanted = HashMap<Long, Want>(); private val inFlight = HashSet<Long>(); private val done = ConcurrentLinkedQueue<Done>()
    private val lastOfRoom = HashMap<Long, Resident>(); private var epoch = 0; private var now = 0L; private var idleCheckAt = 0L
    private val workers = Executors.newFixedThreadPool(2) { r -> Thread(r, "pose pov decode").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val quads = ThreadLocal.withInitial { CompactMesh.Quads(1024) }
    var version = 0L; private set; var mostIndices = 0; private set; var asked = 0L; private set

    fun key(bundle: MeshBundles.Bundle, piece: Int, rot: Rot, ox: Int, oz: Int, pockets: Boolean): Long =
        (bundle.id.toLong() shl 44) or (piece.toLong() shl 28) or (rot.ordinal.toLong() shl 26) or ((if (pockets) 1L else 0L) shl 25) or (((ox + 512).toLong() and 1023L) shl 10) or ((oz + 512).toLong() and 1023L)

    fun get(bundle: MeshBundles.Bundle, piece: Int, rot: Rot, w: Int, d: Int, room: KnownWorld.Room?, priority: Double): Resident? {
        val pockets = room?.cutPockets ?: false; val k = key(bundle, piece, rot, room?.x0 ?: 0, room?.z0 ?: 0, pockets)
        resident[k]?.let { it.usedAt = now; return it }; if (k in empty || bundle.lens[piece] == 0) return null
        asked++; if (k in inFlight) return null
        val prev = wanted[k]; if (prev == null) wanted[k] = Want(bundle, piece, rot, w, d, room, pockets, priority) else if (priority < prev.priority) prev.priority = priority
        return null
    }

    fun load(budgetNs: Long) {
        now = System.currentTimeMillis(); if (!CompactMesh.SpriteTable.ensure()) return; val start = System.nanoTime()
        while (System.nanoTime() - start < budgetNs) {
            val d = done.poll() ?: break; if (d.epoch != epoch) continue; inFlight.remove(d.key); val p = d.packed
            if (p == null || p.quads == 0) { empty += d.key; continue }
            val r = place(p, lastOfRoom[d.room]?.takeIf { it.pool in pools }) ?: continue
            r.usedAt = now; resident[d.key] = r; if (lastOfRoom.size > 2048) lastOfRoom.clear(); lastOfRoom[d.room] = r
        }
        if (now - idleCheckAt > 1000) { idleCheckAt = now; evict(IDLE_MS, Int.MAX_VALUE) }
        if (wanted.isEmpty()) return; val room = IN_FLIGHT - inFlight.size
        if (room > 0) for ((k, w) in wanted.entries.sortedBy { it.value.priority }.take(room)) {
            inFlight += k; val e = epoch
            workers.execute {
                val packed = runCatching {
                    val b = w.bundle; val sprites = b.spriteIndices() ?: return@runCatching null; val q = quads.get()
                    MeshCodec.decode(b.data, b.offs[w.piece], b.lens[w.piece], sprites, w.rot, w.w, w.d, q, w.room?.cut(), w.pockets)
                    CompactMesh.pack(q, -(w.room?.x0 ?: 0).toFloat(), -(w.room?.z0 ?: 0).toFloat())
                }.getOrNull()
                done += Done(k, e, packed, k and (0xFFFFL shl 28).inv())
            }
        }
        wanted.clear()
    }

    private fun place(p: CompactMesh.Packed, after: Resident? = null): Resident? {
        val vertices = p.quads * 4; var pool: Pool? = null; var at = -1
        fun tryAlloc(): Boolean {
            if (after != null) { val a = after.pool.allocAt(after.first + after.vertices, vertices); if (a >= 0) { pool = after.pool; at = a; return true } }
            for (pl in pools) { val a = pl.alloc(vertices); if (a >= 0) { pool = pl; at = a; return true } }; return false
        }
        if (!tryAlloc()) { if (pools.size < MAX_POOLS) newPool(vertices) else evict(CROWDED_IDLE_MS, vertices); if (!tryAlloc()) return null }
        val pl = pool!!
        RenderSystem.getDevice().createCommandEncoder().writeToBuffer(pl.buffer.slice(at.toLong() * CompactMesh.VERTEX, p.bytes.remaining().toLong()), p.bytes)
        version++; if (p.quads * 6 > mostIndices) mostIndices = p.quads * 6; return Resident(pl.buffer, at, p.counts, pl, vertices)
    }

    fun putOwn(p: CompactMesh.Packed) = place(p)
    fun release(r: Resident) { if (r.pool in pools) { r.pool.release(r.first, r.vertices); version++ } }
    private fun evict(idleMs: Long, need: Int) {
        for ((k, r) in resident.entries.filter { now - it.value.usedAt > idleMs }.sortedBy { it.value.usedAt }) {
            resident.remove(k); r.pool.release(r.first, r.vertices); version++; if (need != Int.MAX_VALUE && r.pool.free.values.any { it >= need }) return
        }
    }
    private fun newPool(atLeast: Int) {
        val n = maxOf(POOL_VERTICES, atLeast); val buf = RenderSystem.getDevice().createBuffer({ "pov previews pieces" }, GpuBuffer.USAGE_VERTEX or GpuBuffer.USAGE_COPY_DST, n.toLong() * CompactMesh.VERTEX)
        if (n / 4 * 6 > mostIndices) mostIndices = n / 4 * 6; pools += Pool(buf, n)
    }
    fun clear() { for (p in pools) p.buffer.close(); pools.clear(); resident.clear(); empty.clear(); wanted.clear(); inFlight.clear(); done.clear(); lastOfRoom.clear(); epoch++; version++ }
    fun allUsed(buffer: GpuBuffer, first: Int, n: Int): Boolean? {
        val pl = pools.firstOrNull { it.buffer === buffer } ?: return null; if (first < 0 || first + n > pl.vertices) return false
        val e = pl.free.floorEntry(first + n - 1) ?: return true; return e.key + e.value <= first
    }
    val poolCount get() = pools.size; val usedBytes get() = pools.sumOf { it.used.toLong() } * CompactMesh.VERTEX
    const val CAP_BYTES = MAX_POOLS.toLong() * POOL_VERTICES * CompactMesh.VERTEX
}
