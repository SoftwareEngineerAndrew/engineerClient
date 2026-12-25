package com.engineerclient.pov

import io.github.aeterna.Tunables
import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.Rot
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.buffers.GpuBuffer
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Design/variant/arena geometry in 16³ pieces, each deflated (MeshCodec). Source: disk -> undonecoffee.com/adr/mesh/ (built once in a game + uploaded, same for all) -> built here (BlockMesh) + kept.
// Design bundle: all pieces of unturned box; variant: only changed pieces.
// File: magic, textures (u16 count, UTF each), pieces (int count; each packed lx ly lz int + byte len), vis (int bytes/piece, then bitset per piece over pieces, or 0), piece bytes concatenated.
object MeshBundles {
    private const val MAGIC = 0x50505632
    private const val SITE = "https://undonecoffee.com/adr/mesh/"
    private const val MAX_BYTES = 48 shl 20

    class Bundle(val name: String, val names: Array<String>, val places: IntArray, val offs: IntArray, val lens: IntArray, val data: ByteArray, private val visAt: Int, private val visLen: Int) {
        // piece `to` visible from anywhere in `from` (design grid order); true if no vis data
        fun sees(from: Int, to: Int): Boolean =
            visLen == 0 || from !in places.indices || to < 0 || to >= visLen * 8 || ((data[visAt + from * visLen + (to shr 3)].toInt() shr (to and 7)) and 1) != 0
        val hasSight get() = visLen > 0
        private val byPlace = HashMap<Int, Int>(places.size * 2).also { m -> places.forEachIndexed { i, p -> m[p] = i } }
        fun find(lx: Int, ly: Int, lz: Int): Int = byPlace[place(lx, ly, lz)] ?: -1
        val id = ids.incrementAndGet()
        @Volatile private var spriteIdx: IntArray? = null
        @Volatile private var spriteGen = -1
        fun spriteIndices(): IntArray? {
            val gen = CompactMesh.SpriteTable.generation
            spriteIdx?.takeIf { spriteGen == gen }?.let { return it }
            if (!CompactMesh.SpriteTable.ready) return null
            val sp = MeshCodec.sprites() ?: return null
            return IntArray(names.size) { CompactMesh.SpriteTable.of(sp.named(names[it])) }.also { spriteIdx = it; spriteGen = gen }
        }
    }

    private val ids = java.util.concurrent.atomic.AtomicInteger()

    fun place(lx: Int, ly: Int, lz: Int) = ((lx and 0xFF) shl 16) or ((ly and 0xFF) shl 8) or (lz and 0xFF)
    fun placeX(p: Int) = (p shr 16) and 0xFF
    fun placeY(p: Int) = (p shr 8).toByte().toInt()
    fun placeZ(p: Int) = p and 0xFF

    fun serialize(names: Map<String, Int>, places: IntArray, pieces: Array<ByteArray>, sight: Array<ByteArray>?): ByteArray {
        val out = ByteArrayOutputStream(pieces.sumOf { it.size } + 4096)
        DataOutputStream(out).use { d ->
            d.writeInt(MAGIC)
            val ordered = names.entries.sortedBy { it.value }
            d.writeShort(ordered.size); for (e in ordered) d.writeUTF(e.key)
            d.writeInt(places.size)
            for (i in places.indices) { d.writeInt(places[i]); d.writeInt(pieces[i].size) }
            val visLen = sight?.firstOrNull()?.size ?: 0
            d.writeInt(visLen)
            if (visLen > 0) for (s in sight!!) { require(s.size == visLen); d.write(s) }
            for (p in pieces) d.write(p)
        }
        return out.toByteArray()
    }

    fun parse(name: String, bytes: ByteArray): Bundle {
        val d = DataInputStream(ByteArrayInputStream(bytes))
        require(d.readInt() == MAGIC) { "not a bundle" }
        val names = Array(d.readUnsignedShort()) { d.readUTF() }
        val n = d.readInt()
        require(n in 0..100_000)
        val places = IntArray(n); val lens = IntArray(n)
        for (i in 0 until n) { places[i] = d.readInt(); lens[i] = d.readInt(); require(lens[i] >= 0) }
        val visLen = d.readInt()
        require(visLen in 0..4096)
        val visAt = bytes.size - d.available()
        val start = visAt + visLen * n
        val offs = IntArray(n)
        var at = start
        for (i in 0 until n) { offs[i] = at; at += lens[i] }
        require(at == bytes.size) { "bundle length" }
        return Bundle(name, names, places, offs, lens, bytes, visAt, visLen)
    }

    private const val FETCHING = 1
    private const val BUILD = 2
    private val loaded = ConcurrentHashMap<String, Bundle>()
    private val state = ConcurrentHashMap<String, Int>()
    private val io = Executors.newFixedThreadPool(2) { r -> Thread(r, "pose pov bundles").apply { isDaemon = true } }
    private val http: HttpClient by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build() }
    @Volatile var offline = false
    @Volatile var version = ""

    private fun key(name: String) = "b/$version/$name"

    // in memory -> it; else start loading, null meanwhile. Any thread.
    fun get(name: String): Bundle? {
        loaded[name]?.let { return it }
        if (version.isEmpty() || !MeshDisk.ready || state.putIfAbsent(name, FETCHING) != null) return null
        io.execute {
            val disk = MeshDisk.read(key(name))?.second?.let { b -> runCatching { parse(name, b) }.getOrNull() }
            if (disk != null) { loaded[name] = disk; state.remove(name); return@execute }
            if (offline) { state[name] = BUILD; return@execute }
            val got = runCatching { download(name) }.getOrNull()
            val b = got?.let { runCatching { parse(name, it) }.getOrNull() }
            if (b != null) { MeshDisk.write(key(name), 0, got); loaded[name] = b; state.remove(name) }
            else state[name] = BUILD
        }
        return null
    }

    private const val PREFETCH_BYTES_PER_S = 4_000_000L
    private val prefetcher = Executors.newSingleThreadExecutor { r -> Thread(r, "pov previews prefetch").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var prefetched = ""

    // From title screen: all bundles to disk only, 1 at a time, <= PREFETCH_BYTES_PER_S (never dents connection); ~120 MB / ~30 s before first dungeon. Once per version.
    fun prefetch(names: List<String>) {
        if (version.isEmpty() || offline || prefetched == version) return
        prefetched = version
        val v = version
        prefetcher.execute {
            for (name in names) {
                if (version != v || offline) return@execute
                if (loaded.containsKey(name) || MeshDisk.has(key(name)) || state.putIfAbsent(name, FETCHING) != null) continue
                val t0 = System.nanoTime()
                val got = runCatching { download(name) }.getOrNull()
                if (got != null && runCatching { parse(name, got) }.isSuccess) MeshDisk.write(key(name), 0, got)
                state.remove(name)
                val wait = (got?.size ?: 0) * 1000L / PREFETCH_BYTES_PER_S - (System.nanoTime() - t0) / 1_000_000
                if (wait > 0) Thread.sleep(wait)
            }
        }
    }

    private fun download(name: String): ByteArray? {
        val url = SITE + version + "/" + URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")
        val res = http.send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.ofInputStream())
        if (res.statusCode() != 200) { res.body().close(); return null }
        return res.body().use { s -> s.readNBytes(MAX_BYTES + 1) }.takeIf { it.size <= MAX_BYTES }
    }

    fun needsBuild(name: String) = state[name] == BUILD

    fun built(name: String, bytes: ByteArray): Bundle {
        val b = parse(name, bytes)
        MeshDisk.write(key(name), 0, bytes)
        loaded[name] = b; state.remove(name)
        return b
    }

    val count get() = loaded.size
    val bytes get() = loaded.values.sumOf { it.data.size.toLong() }

    fun cached(name: String): ByteArray? = MeshDisk.read(key(name))?.second
}

// GPU pieces in CompactMesh form: decoded+merged on workers only when a feed could show them (minus unseen: RoomCut), into shared pools pre-placed in world coords -> one draw per pool.
// Room's pieces packed adjacent so draws run on. Pieces idle Tunables.povIdleMs free space; at Tunables.povMaxPools LRU evicted -> memory capped. Render thread except decode.
// Sizes/timeouts are guessed (io.github.aeterna.Tunables pov*: Render Engine > Tuning, Hook Engine HUD, prof "tunables"); default 8 x 32 MB = 256 MB max,
// few pools -> few draws per view.
object PiecePool {

    // positional: a room piece (key holds the room's world corner) -> freed at run end; arena/own pieces are not
    class Resident internal constructor(val buffer: GpuBuffer, val first: Int, val counts: IntArray, internal val pool: Pool, internal val vertices: Int,
                                        internal val positional: Boolean = false, internal var run: Int = 0) {
        internal var usedAt = 0L
    }
    internal class Pool(val buffer: GpuBuffer, val vertices: Int) {
        val free = java.util.TreeMap<Int, Int>().apply { put(0, vertices) }
        var used = 0

        fun alloc(n: Int): Int {
            for ((at, len) in free) if (len >= n) {
                free.remove(at)
                if (len > n) free[at + n] = len - n
                used += n
                return at
            }
            return -1
        }

        fun allocAt(at: Int, n: Int): Int {
            val (s, len) = free.floorEntry(at) ?: return -1
            if (s + len < at + n) return -1
            free.remove(s)
            if (at > s) free[s] = at - s
            if (s + len > at + n) free[at + n] = s + len - at - n
            used += n
            return at
        }

        fun release(at: Int, n: Int) {
            used -= n
            var start = at; var len = n
            free.floorEntry(at)?.let { (s, l) -> if (s + l == at) { free.remove(s); start = s; len += l } }
            free[start + len]?.let { l -> free.remove(start + len); len += l }
            free[start] = len
        }
    }
    private class Want(val bundle: MeshBundles.Bundle, val piece: Int, val rot: Rot, val w: Int, val d: Int, val room: KnownWorld.Room?, val pockets: Boolean, var priority: Double)
    private class Done(val key: Long, val epoch: Int, val packed: CompactMesh.Packed?, val room: Long, val positional: Boolean, val run: Int)

    private val pools = ArrayList<Pool>()
    private val resident = HashMap<Long, Resident>()
    // decoded-empty keys: arena (kept) / room pieces (forgotten at run end with their pieces)
    private val empty = HashSet<Long>()
    private val emptyRoom = HashSet<Long>()
    private val wanted = HashMap<Long, Want>()
    private val inFlight = HashSet<Long>()
    private val done = java.util.concurrent.ConcurrentLinkedQueue<Done>()
    private var epoch = 0
    private val workers = Executors.newFixedThreadPool(Tunables.DEF_POV_DECODE_WORKERS) { r -> Thread(r, "pose pov decode").apply { isDaemon = true; priority = Thread.NORM_PRIORITY - 1 } }
    private val quads = ThreadLocal.withInitial { CompactMesh.Quads(1024) }
    private var now = 0L
    private var idleCheckAt = 0L
    // bumped when GPU contents change: feeds' resolved draw lists stale
    var version = 0L; private set
    // max indices one draw can need: room pieces adjacent, draw may run across pieces to pool end
    var mostIndices = 0; private set
    var evictions = 0L; private set
    var asked = 0L; private set

    // Run end (BlockMesh.newRun on world load): room pieces are keyed by the room's world position, so a later run's
    // rooms rarely hit them; freed + empty pools closed. Arena pieces stay. A/B: Hook Engine > Free Room Pieces Each Run.
    @JvmField @Volatile var freeRoomPiecesOnRun = true
    var runId = 0; private set
    // stats (render thread): Hook Engine HUD, Pose POV debug panel, /aeterna prof hookWave
    var hits = 0L; private set
    var crossRunHits = 0L; private set
    var crossRunRefetches = 0L; private set
    var runsEnded = 0L; private set
    var piecesFreed = 0L; private set
    var piecesKept = 0L; private set
    var bytesFreed = 0L; private set
    var poolsClosed = 0L; private set
    var staleDecodesDropped = 0L; private set
    // A decode in flight at a run end belongs to the old run and is dropped on arrival, but its key fully determines its geometry
    // (bundle/design, piece, rotation, room corner, pockets; the cut is design-derived), so if the NEW run asked for the same key
    // while it was in flight (get() swallowed that request: already in flight) it is adopted instead of dropped + re-decoded.
    // A/B: Hook Engine > Adopt In-Flight Room Decodes (off = drop, the new run re-requests next frame).
    @JvmField @Volatile var adoptInFlightDecodes = true
    var staleDecodesAdopted = 0L; private set
    // keys in flight when the run ended, and those of them the current run has asked for since
    private val staleInFlight = HashSet<Long>()
    private val adoptWanted = HashSet<Long>()

    const val ARRIVAL_UPLOAD = 0
    const val ARRIVAL_DROP = 1
    const val ARRIVAL_ADOPT = 2

    // what a finished decode does (pinned by PieceArrivalTest): current-run / arena -> upload; ended-run room piece -> adopted only
    // if the new run asked for that key while it was in flight (and adoption is on), else dropped
    fun arrival(stale: Boolean, adopt: Boolean, wantedByNewRun: Boolean): Int = when {
        !stale -> ARRIVAL_UPLOAD
        adopt && wantedByNewRun -> ARRIVAL_ADOPT
        else -> ARRIVAL_DROP
    }
    // room piece keys freed at the last run end: a re-request of one = what freeing cost (re-decode + upload)
    private val freedLastRun = HashSet<Long>()

    // Run end carries room pieces instead of freeing them: a key fixes its geometry, so the next run adopts one it asks for
    // (no decode, no upload). Unadopted ones go first when space is needed, by the idle sweep, or at the next run end.
    // A/B: Hook Engine > Carry Room Pieces To Next Run (off = freed at run end).
    @JvmField @Volatile var carryRoomPieces = true
    private val carry = LinkedHashSet<Long>()
    var carryBytes = 0L; private set
    var carried = 0L; private set
    var carryAdopted = 0L; private set
    var carryFreed = 0L; private set

    const val RUN_END_KEEP = 0
    const val RUN_END_FREE = 1
    const val RUN_END_CARRY = 2

    // what a run end does with one resident piece (pinned by PieceArrivalTest): arena/own -> kept; room piece -> kept (free
    // off), freed (carry off, or carried through a whole run without being adopted), else carried into the next run
    fun runEnd(positional: Boolean, free: Boolean, carryOn: Boolean, carriedAlready: Boolean): Int = when {
        !positional || !free -> RUN_END_KEEP
        !carryOn || carriedAlready -> RUN_END_FREE
        else -> RUN_END_CARRY
    }

    private fun dropCarry(k: Long, r: Resident) {
        if (carry.remove(k)) { carryBytes -= r.vertices.toLong() * CompactMesh.VERTEX; carryFreed++ }
    }

    // frees carried pieces (oldest carried first) until need vertices fit in some pool; false when none left
    private fun freeCarryFor(need: Int): Boolean {
        val it = carry.iterator()
        var any = false
        while (it.hasNext()) {
            val k = it.next()
            it.remove()
            val r = resident.remove(k) ?: continue
            r.pool.release(r.first, r.vertices)
            carryBytes -= r.vertices.toLong() * CompactMesh.VERTEX; carryFreed++; freedLastRun += k
            version++; any = true
            if (r.pool.free.values.any { len -> len >= need }) return true
        }
        return any
    }

    private fun closeEmptyPools(): Int {
        var closed = 0
        val pi = pools.iterator()
        while (pi.hasNext()) {
            val p = pi.next()
            if (p.used != 0) continue
            p.buffer.close()
            pi.remove()
            closed++
        }
        poolsClosed += closed
        return closed
    }

    fun key(bundle: MeshBundles.Bundle, piece: Int, rot: Rot, ox: Int, oz: Int, pockets: Boolean): Long =
        (bundle.id.toLong() shl 44) or (piece.toLong() shl 28) or (rot.ordinal.toLong() shl 26) or ((if (pockets) 1L else 0L) shl 25) or
            (((ox + 512).toLong() and 1023L) shl 10) or ((oz + 512).toLong() and 1023L)

    // on GPU -> it (marked used); else requested (lower priority first), null. Room piece placed at room box corner minus room.cut(); arena piece where it is.
    fun get(bundle: MeshBundles.Bundle, piece: Int, rot: Rot, w: Int, d: Int, room: KnownWorld.Room?, priority: Double): Resident? {
        val pockets = room?.cutPockets ?: false
        val k = key(bundle, piece, rot, room?.x0 ?: 0, room?.z0 ?: 0, pockets)
        resident[k]?.let {
            it.usedAt = now; hits++
            if (it.run != runId) {
                crossRunHits++
                if (carry.remove(k)) { carryBytes -= it.vertices.toLong() * CompactMesh.VERTEX; carryAdopted++; it.run = runId }
            }
            return it
        }
        if (k in (if (room != null) emptyRoom else empty) || bundle.lens[piece] == 0) return null
        asked++
        if (freedLastRun.isNotEmpty() && freedLastRun.remove(k)) crossRunRefetches++
        if (k in inFlight) {
            if (room != null && staleInFlight.isNotEmpty() && k in staleInFlight) adoptWanted += k
            return null
        }
        val prev = wanted[k]
        if (prev == null) wanted[k] = Want(bundle, piece, rot, w, d, room, pockets, priority) else if (priority < prev.priority) prev.priority = priority
        return null
    }

    fun load(budgetNs: Long) {
        now = System.currentTimeMillis()
        if (!CompactMesh.SpriteTable.ensure()) return
        val start = System.nanoTime()
        while (System.nanoTime() - start < budgetNs) {
            val d = done.poll() ?: break
            if (d.epoch != epoch) continue
            inFlight.remove(d.key)
            // a room piece decoded for a run that has ended: its room (key) belongs to the old run
            staleInFlight.remove(d.key)
            val stale = d.positional && d.run != runId && freeRoomPiecesOnRun
            when (arrival(stale, adoptInFlightDecodes, stale && adoptWanted.remove(d.key))) {
                ARRIVAL_DROP -> { staleDecodesDropped++; continue }
                ARRIVAL_ADOPT -> staleDecodesAdopted++
            }
            val p = d.packed
            if (p == null || p.quads == 0) { (if (d.positional) emptyRoom else empty) += d.key; continue }
            upload(d.key, p, d.room, d.positional)
        }
        if (now - idleCheckAt > Tunables.povIdleSweepMs) {
            idleCheckAt = now
            val carriedBefore = carry.size
            evict(Tunables.povIdleMs, Int.MAX_VALUE)
            // carried pieces idled out: close the pools they left empty, as the run end would have
            if (carry.size != carriedBefore) closeEmptyPools()
        }
        syncWorkers()
        if (wanted.isEmpty()) return
        val room = Tunables.povDecodesInFlight - inFlight.size
        if (room > 0) for ((k, w) in wanted.entries.sortedBy { it.value.priority }.take(room)) {
            inFlight += k
            val e = epoch
            val run = runId
            val positional = w.room != null
            workers.execute {
                val packed = runCatching {
                    val b = w.bundle
                    val sprites = b.spriteIndices() ?: return@runCatching null
                    val q = quads.get()
                    MeshCodec.decode(b.data, b.offs[w.piece], b.lens[w.piece], sprites, w.rot, w.w, w.d, q, w.room?.cut(), w.pockets)
                    CompactMesh.pack(q, -(w.room?.x0 ?: 0).toFloat(), -(w.room?.z0 ?: 0).toFloat())
                }.getOrNull()
                // room key = key minus piece bits, so room's pieces go adjacent
                done += Done(k, e, packed, k and (0xFFFFL shl 28).inv(), positional, run)
            }
        }
        // unserved requests re-asked by next frame that still wants them
        wanted.clear()
    }

    private val lastOfRoom = HashMap<Long, Resident>()

    private fun upload(k: Long, p: CompactMesh.Packed, room: Long, positional: Boolean) {
        val r = place(p, lastOfRoom[room]?.takeIf { it.pool in pools }, positional) ?: return
        r.usedAt = now
        resident[k] = r
        if (lastOfRoom.size > Tunables.povRoomAdjacencyCap) lastOfRoom.clear()
        lastOfRoom[room] = r
    }

    private fun place(p: CompactMesh.Packed, after: Resident? = null, positional: Boolean = false): Resident? {
        val vertices = p.quads * 4
        var pool: Pool? = null; var at = -1
        fun tryAlloc(): Boolean {
            if (after != null) { val a = after.pool.allocAt(after.first + after.vertices, vertices); if (a >= 0) { pool = after.pool; at = a; return true } }
            for (pl in pools) { val a = pl.alloc(vertices); if (a >= 0) { pool = pl; at = a; return true } }
            return false
        }
        if (!tryAlloc()) {
            // carried pieces of the last run go before a new pool or any LRU eviction
            while (carry.isNotEmpty() && freeCarryFor(vertices)) if (tryAlloc()) break
        }
        if (pool == null) {
            if (pools.size < Tunables.povMaxPools) newPool(vertices)
            else evict(Tunables.povCrowdedIdleMs, vertices)
            if (!tryAlloc()) return null
        }
        val pl = pool!!
        RenderSystem.getDevice().createCommandEncoder().writeToBuffer(pl.buffer.slice(at.toLong() * CompactMesh.VERTEX, p.bytes.remaining().toLong()), p.bytes)
        version++
        if (p.quads * 6 > mostIndices) mostIndices = p.quads * 6
        return Resident(pl.buffer, at, p.counts, pl, vertices, positional, runId)
    }

    // run's own geometry (world sections, changed room pieces) in same pools for fewer draws; never evicted, release() frees
    fun putOwn(p: CompactMesh.Packed): Resident? = place(p)

    fun release(r: Resident) {
        if (r.pool !in pools) return
        r.pool.release(r.first, r.vertices); version++
    }

    private fun evict(idleMs: Long, need: Int) {
        val old = resident.entries.filter { now - it.value.usedAt > idleMs }.sortedBy { it.value.usedAt }
        for ((k, r) in old) {
            resident.remove(k); r.pool.release(r.first, r.vertices); dropCarry(k, r)
            evictions++; version++
            if (need != Int.MAX_VALUE && r.pool.free.values.any { it >= need }) return
        }
    }

    private fun newPool(atLeast: Int) {
        val n = maxOf(Tunables.povPoolVertices, atLeast)
        val buf = RenderSystem.getDevice().createBuffer({ "pov previews pieces" }, GpuBuffer.USAGE_VERTEX or GpuBuffer.USAGE_COPY_DST, n.toLong() * CompactMesh.VERTEX)
        if (n / 4 * 6 > mostIndices) mostIndices = n / 4 * 6
        pools += Pool(buf, n)
    }

    // decode worker count follows Tunables.povDecodeWorkers (core before max when growing, max before core when shrinking)
    private var workerCount = Tunables.DEF_POV_DECODE_WORKERS
    private fun syncWorkers() {
        val want = Tunables.povDecodeWorkers.coerceAtLeast(1)
        if (want == workerCount) return
        val tp = workers as? java.util.concurrent.ThreadPoolExecutor ?: return
        if (want > workerCount) { tp.maximumPoolSize = want; tp.corePoolSize = want } else { tp.corePoolSize = want; tp.maximumPoolSize = want }
        EngineerClient.logger.info("[PiecePool][Workers] {} -> {}", workerCount, want)
        workerCount = want
    }

    fun clear() {
        for (p in pools) p.buffer.close()
        pools.clear(); resident.clear(); empty.clear(); emptyRoom.clear(); wanted.clear(); inFlight.clear(); done.clear(); lastOfRoom.clear()
        freedLastRun.clear(); staleInFlight.clear(); adoptWanted.clear(); carry.clear(); carryBytes = 0L
        epoch++; version++
    }

    // Run end, after BlockMesh released this run's own geometry: free room pieces, close pools left empty. Render thread.
    fun newRun() {
        runId++
        runsEnded++
        freedLastRun.clear()
        adoptWanted.clear()
        staleInFlight.clear()
        staleInFlight.addAll(inFlight)
        if (!freeRoomPiecesOnRun) {
            piecesKept += resident.size
            carry.clear(); carryBytes = 0L
            EngineerClient.logger.info("[PiecePool][RunEnd] free=off kept={} pools={} heldMB={}", resident.size, pools.size, heldBytes shr 20)
            return
        }
        val carryOn = carryRoomPieces
        var freed = 0; var kept = 0; var carriedNow = 0; var bytes = 0L
        val it = resident.entries.iterator()
        while (it.hasNext()) {
            val (k, r) = it.next()
            val wasCarried = k in carry
            when (runEnd(r.positional, true, carryOn, wasCarried)) {
                RUN_END_KEEP -> kept++
                RUN_END_CARRY -> { carry += k; carryBytes += r.vertices.toLong() * CompactMesh.VERTEX; carriedNow++ }
                RUN_END_FREE -> {
                    r.pool.release(r.first, r.vertices)
                    it.remove()
                    if (wasCarried) { carry.remove(k); carryBytes -= r.vertices.toLong() * CompactMesh.VERTEX; carryFreed++ }
                    freedLastRun += k
                    freed++; bytes += r.vertices.toLong() * CompactMesh.VERTEX
                }
            }
        }
        carried += carriedNow
        emptyRoom.clear()
        lastOfRoom.values.removeIf { it.positional }
        val heldBefore = heldBytes
        val closed = closeEmptyPools()
        piecesFreed += freed; piecesKept += kept; bytesFreed += bytes
        if (freed > 0 || closed > 0) version++
        EngineerClient.logger.info("[PiecePool][RunEnd] run={} freed={} freedMB={} carried={} carriedMB={} kept={} poolsClosed={} pools={} heldMB={}->{} usedMB={}",
            runId, freed, bytes shr 20, carriedNow, carryBytes shr 20, kept, closed, pools.size, heldBefore shr 20, heldBytes shr 20, usedBytes shr 20)
    }

    // device memory held by pools (allocated size, not the used part)
    val heldBytes: Long get() = pools.sumOf { it.vertices.toLong() } * CompactMesh.VERTEX
    val residentCount: Int get() = resident.size

    fun debugLine(): String = "pieces: ${resident.size} in ${pools.size} pools, ${usedBytes shr 20}/${heldBytes shr 20} MB used/held, " +
        "hits $hits (${crossRunHits} from older runs), refetched after free $crossRunRefetches, run ends: freed $piecesFreed kept $piecesKept, ${poolsClosed} pools closed, " +
        "carried $carried (adopted $carryAdopted, freed $carryFreed, now ${carry.size} = ${carryBytes shr 20} MB)" +
        if (freeRoomPiecesOnRun) "" else " (free OFF)"

    fun allUsed(buffer: GpuBuffer, first: Int, n: Int): Boolean? {
        val pl = pools.firstOrNull { it.buffer === buffer } ?: return null
        if (first < 0 || first + n > pl.vertices) return false
        val e = pl.free.floorEntry(first + n - 1) ?: return true
        return e.key + e.value <= first
    }

    val poolCount get() = pools.size
    val usedBytes get() = pools.sumOf { it.used.toLong() } * CompactMesh.VERTEX
    // memory cap the pools can reach with the live tunables (pools are never resized: a changed size applies to new pools)
    val CAP_BYTES: Long get() = Tunables.povMaxPools.toLong() * Tunables.povPoolVertices * CompactMesh.VERTEX
    val queued get() = inFlight.size
}
