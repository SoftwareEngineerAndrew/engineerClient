package adm.line

import io.netty.buffer.Unpooled
import net.minecraft.SharedConstants
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.network.LpVec3
import net.minecraft.resources.Identifier
import net.minecraft.world.phys.Vec3
import org.slf4j.LoggerFactory
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.OutputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

// What the encoder wrote, as a byte-aligned stream of stateless typed lines (generated from catalogue/lines.txt).
// Each templated line goes to the dungeon's file and into Core; offline checks read every line back from its own
// serialized bytes to prove exact round-tripping. Unknown packets fall through to RawPacket when keepRaw is on.
object Log {
    private val LOGGER = LoggerFactory.getLogger("adm-log")
    var tap: ((Int, Event) -> Unit)? = null
    var check: ((Event, Event) -> Unit)? = null
    var dir: Path? = null
    // write untemplated non-dropped packets as RawPacket so the log is 100% lossless
    var keepRaw = false
    // pack with LogPack (ADMP v1) + XZ (LZMA2 preset 4) instead of writing raw .admlog
    var packAndCompress = false
    // offload disk writes, SHA-256, LogPack, and XZ compression onto adm-log-io (zero game-thread I/O)
    var asyncIo = false
    var verifyPack = false
    var readBackToCore = true
    var minClientTicks = 0
    var clockMsOverride: (() -> Long)? = null
    var onSaved: ((Path, RunManifest.Payload) -> Unit)? = null
    // bytes of the last line written
    var bytes = 0
        private set
    private const val MAGIC = 0x41444d4c
    const val VERSION = 17
    private const val CHUNK_SIZE = 32 * 1024
    private val HEADER get() = 4 + 2 + 4 + 4 * Catalogue.sizes.size + 8
    private val rec = LogOut()
    private val back = LogReader()
    private val chunkBuf = ByteArray(CHUNK_SIZE)
    private var chunkPos = 0
    private var asyncRecording = false
    private var last = 0
    private var base = 0
    private var server: String? = null
    private var file: CountingDigestStream? = null
    private var memBuf: ByteArrayOutputStream? = null
    private var logPath: Path? = null
    private var lastBaseStem: String? = null
    private var sameStemSeq = 0

    private sealed interface Job {
        class Open(val dir: Path, val stem: String, val header: ByteArray, val packAndCompress: Boolean) : Job
        class Chunk(val bytes: ByteArray) : Job
        class Finish(val manifest: RunManifest.Payload?, val minTicks: Int, val verify: Boolean) : Job
        class Fence(val latch: CountDownLatch) : Job
    }

    private val queue = LinkedBlockingQueue<Job>()
    private val workerStarted = AtomicBoolean(false)

    private fun ensureWorker() {
        if (workerStarted.compareAndSet(false, true)) {
            Thread(::workerLoop, "adm-log-io").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
                start()
            }
        }
    }

    private fun enqueue(job: Job) {
        ensureWorker()
        queue.put(job)
    }

    fun awaitIdle(timeoutMs: Long = 10_000L): Boolean {
        if (!workerStarted.get()) return true
        val latch = CountDownLatch(1)
        queue.put(Job.Fence(latch))
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    private fun workerLoop() {
        var activeDir: Path? = null
        var activeStem: String? = null
        var activePart: Path? = null
        var activeOut: CountingDigestStream? = null
        var activePack = true

        fun closeQuietly() {
            try { activeOut?.close() } catch (_: Throwable) {}
            activeOut = null; activeDir = null; activeStem = null; activePart = null
        }

        while (true) {
            val job = try { queue.take() } catch (_: InterruptedException) { continue }
            try {
                when (job) {
                    is Job.Open -> {
                        closeQuietly()
                        Files.createDirectories(job.dir)
                        val part = job.dir.resolve("${job.stem}.admlog.part")
                        val stream = CountingDigestStream(BufferedOutputStream(Files.newOutputStream(part), 65536))
                        stream.write(job.header)
                        activeDir = job.dir; activeStem = job.stem; activePart = part
                        activeOut = stream; activePack = job.packAndCompress
                    }
                    is Job.Chunk -> {
                        activeOut?.let { s ->
                            s.write(job.bytes)
                            if (queue.isEmpty()) s.flush()
                        }
                    }
                    is Job.Finish -> {
                        val stream = activeOut; val d = activeDir; val stem = activeStem; val part = activePart
                        val pack = activePack
                        activeOut = null; activeDir = null; activeStem = null; activePart = null
                        if (stream == null || d == null || stem == null || part == null) continue
                        val rawBytes: Long
                        val rawSha: String
                        try {
                            stream.write(LogEnd.formId)
                            stream.close()
                            rawBytes = stream.count
                            rawSha = stream.sha256Hex()
                        } catch (t: Throwable) {
                            LOGGER.warn("Failed closing log part {}", part, t)
                            try { Files.deleteIfExists(part) } catch (_: Throwable) {}
                            continue
                        }
                        val snap = job.manifest
                        if (snap == null || snap.client_ticks < job.minTicks) {
                            try { Files.deleteIfExists(part) } catch (_: Throwable) {}
                            continue
                        }
                        if (pack) {
                            val rawArr = Files.readAllBytes(part)
                            val packed = LogPack.pack(rawArr)
                            if (job.verify) {
                                require(LogPack.unpack(packed).contentEquals(rawArr)) { "LogPack round-trip mismatch on $stem" }
                            }
                            var dst = d.resolve("$stem.admp.xz")
                            var n = 2
                            while (Files.exists(dst)) { dst = d.resolve("${stem}_$n.admp.xz"); n++ }
                            val tmp = dst.resolveSibling(dst.fileName.toString() + ".tmp")
                            val xzOut = CountingDigestStream(BufferedOutputStream(Files.newOutputStream(tmp), 65536))
                            XZOutputStream(xzOut, LZMA2Options(4)).use { it.write(packed) }
                            atomicMove(tmp, dst)
                            try { Files.deleteIfExists(part) } catch (_: Throwable) {}
                            val manifestName = dst.fileName.toString().removeSuffix(".admp.xz") + ".manifest.json"
                            val finalPayload = RunManifest.writeAtomic(
                                dst.resolveSibling(manifestName), snap,
                                rawBytes = rawBytes, rawSha256 = rawSha,
                                packedBytes = xzOut.count, sha256 = xzOut.sha256Hex(), compression = "admp+xz4",
                            )
                            onSaved?.invoke(dst, finalPayload)
                        } else {
                            val dst = d.resolve("$stem.admlog")
                            atomicMove(part, dst)
                            val manifestName = dst.fileName.toString().removeSuffix(".admlog") + ".manifest.json"
                            val finalPayload = RunManifest.writeAtomic(
                                dst.resolveSibling(manifestName), snap,
                                rawBytes = rawBytes, rawSha256 = rawSha,
                                packedBytes = null, sha256 = rawSha, compression = null,
                            )
                            onSaved?.invoke(dst, finalPayload)
                        }
                    }
                    is Job.Fence -> job.latch.countDown()
                }
            } catch (t: Throwable) {
                LOGGER.warn("adm-log-io error", t)
                if (job is Job.Fence) job.latch.countDown()
            }
        }
    }

    private fun pushChunk() {
        if (chunkPos == 0) return
        val copy = chunkBuf.copyOf(chunkPos)
        chunkPos = 0
        enqueue(Job.Chunk(copy))
    }

    internal fun atomicMove(src: Path, dst: Path) {
        try {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private class CountingDigestStream(out: OutputStream) : OutputStream() {
        private val md = MessageDigest.getInstance("SHA-256")
        private val dos = DigestOutputStream(out, md)
        var count = 0L
            private set

        override fun write(b: Int) {
            dos.write(b)
            count++
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            dos.write(b, off, len)
            count += len
        }

        override fun flush() = dos.flush()
        override fun close() = dos.close()

        fun sha256Hex(): String = md.digest().joinToString("") { "%02x".format(it) }
    }

    fun isHypixelHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val trimmed = host.trim().lowercase()
        if (trimmed.isEmpty() || trimmed.startsWith("[")) return false
        val colon = trimmed.indexOf(':')
        val rawHost = if (colon >= 0) {
            val port = trimmed.substring(colon + 1)
            if (port.isEmpty() || !port.all { it in '0'..'9' }) return false
            trimmed.substring(0, colon)
        } else trimmed
        val clean = rawHost.trimEnd('.')
        if (clean.isEmpty() || clean == "localhost" || clean == "singleplayer") return false
        if (clean == "alpha" || clean.startsWith("alpha.") || clean.contains(".alpha.")) return false
        val suffix = when {
            clean == "hypixel.net" || clean == "hypixel.io" -> return true
            clean.endsWith(".hypixel.net") -> ".hypixel.net"
            clean.endsWith(".hypixel.io") -> ".hypixel.io"
            else -> return false
        }
        val prefix = clean.substring(0, clean.length - suffix.length)
        if (prefix.isEmpty() || prefix.startsWith('.') || prefix.endsWith('.') || ".." in prefix) return false
        for (ch in prefix) {
            if (ch !in 'a'..'z' && ch !in '0'..'9' && ch != '-' && ch != '.') return false
        }
        return true
    }

    fun write(tick: Int, e: Line) {
        Mobs.flush()
        Stands.flush()
        Projectiles.flush()
        MenuLog.flush()
        ParticleLog.flush()
        TabLog.flush()
        val loc = e as? SessionLocation
        val leaving = loc != null && loc.mode != "dungeon"
        var began = false
        if (loc != null && !leaving && (loc.server != server || Run.over)) {
            begin(tick, loc.server!!)
            began = true
        }
        if (tick < last) last = tick
        if (tick != last) {
            flushPendingUuids(last)
            out(LogTick(tick - last - 1))
            last = tick
        }
        out(e)
        bytes = rec.size
        // Offline checks/taps deserialize from rec.b to prove exact byte round-tripping;
        // live play passes the already-validated Line directly to Core (zero throwaway allocations).
        if (check != null || tap != null) {
            back.of(rec.b, rec.size)
            val got = Lines.read(back, back.varint())
            check?.invoke(e, got)
            tap?.invoke(tick - base, got)
            if (readBackToCore && got !is RawPacket) Core.read(tick - base, got)
        } else if (readBackToCore && e !is RawPacket) {
            Core.read(tick - base, e)
        }
        if (began) {
            val clk = Encoder.clockUs
            if (clk != null) {
                val nowUs = clk()
                Encoder.resetClock(nowUs)
                write(tick, SessClock(clockMsOverride?.invoke() ?: System.currentTimeMillis(), nowUs))
            }
        }
        if (leaving) end()
    }

    private fun flushPendingUuids(atTick: Int) {
        if (!EntUuids.hasPending()) return
        val needRoundTrip = check != null || tap != null
        EntUuids.drain { u ->
            out(u)
            if (needRoundTrip) {
                back.of(rec.b, rec.size)
                val got = Lines.read(back, back.varint())
                check?.invoke(u, got)
                tap?.invoke(atTick - base, got)
                if (readBackToCore) Core.read(atTick - base, got)
            } else if (readBackToCore) {
                Core.read(atTick - base, u)
            }
        }
    }

    private fun out(e: Line) {
        rec.clear()
        rec.varint(e.formId)
        e.writeTo(rec)
        if (asyncRecording) {
            val n = rec.size
            if (chunkPos + n > CHUNK_SIZE) pushChunk()
            if (n > CHUNK_SIZE) {
                enqueue(Job.Chunk(rec.b.copyOf(n)))
            } else {
                System.arraycopy(rec.b, 0, chunkBuf, chunkPos, n)
                chunkPos += n
            }
        } else {
            file?.write(rec.b, 0, rec.size)
        }
    }

    fun flush() {
        if (asyncRecording) pushChunk() else file?.flush()
    }

    fun encodeLine(e: Line): ByteArray {
        rec.clear()
        rec.varint(e.formId)
        e.writeTo(rec)
        return rec.b.copyOf(rec.size)
    }

    fun end(pack: Boolean) {
        val prev = packAndCompress
        packAndCompress = pack
        try {
            end()
        } finally {
            packAndCompress = prev
        }
    }

    fun salvage(dir: Path, beforeMs: Long): List<Path> = emptyList()

    fun end() {
        Mobs.flush()
        Stands.flush()
        Projectiles.flush()
        MenuLog.flush()
        ParticleLog.flush()
        TabLog.flush()
        flushPendingUuids(last)
        if (asyncRecording) {
            pushChunk()
            asyncRecording = false
            server = ""
            enqueue(Job.Finish(RunManifest.snapshotAndReset(), minClientTicks, verifyPack))
            return
        }
        val f = file
        val p = logPath
        val mem = memBuf
        file = null
        logPath = null
        memBuf = null
        server = ""
        if (f != null) {
            rec.clear()
            rec.varint(LogEnd.formId)
            f.write(rec.b, 0, rec.size)
            f.close()
            if (p != null) {
                if (mem != null) {
                    val snap = RunManifest.snapshotAndReset()
                    if (snap != null && snap.client_ticks >= minClientTicks) {
                        val rawBytesArr = mem.toByteArray()
                        val rawLen = rawBytesArr.size.toLong()
                        val rawSha = f.sha256Hex()
                        val packed = LogPack.pack(rawBytesArr)
                        if (verifyPack) {
                            val unpacked = LogPack.unpack(packed)
                            require(unpacked.contentEquals(rawBytesArr)) { "LogPack round-trip mismatch on $p" }
                        }
                        val tmpPath = p.resolveSibling(p.fileName.toString() + ".tmp")
                        val xzOut = CountingDigestStream(BufferedOutputStream(Files.newOutputStream(tmpPath), 65536))
                        XZOutputStream(xzOut, LZMA2Options(4)).use { it.write(packed) }
                        atomicMove(tmpPath, p)
                        val xzBytes = xzOut.count
                        val xzSha = xzOut.sha256Hex()
                        val manifestName = p.fileName.toString().removeSuffix(".admp.xz") + ".manifest.json"
                        val finalPayload = RunManifest.writeAtomic(
                            p.resolveSibling(manifestName),
                            snap,
                            rawBytes = rawLen,
                            rawSha256 = rawSha,
                            packedBytes = xzBytes,
                            sha256 = xzSha,
                            compression = "admp+xz4",
                        )
                        onSaved?.invoke(p, finalPayload)
                    }
                } else {
                    RunManifest.finishAndWrite(p, f.count, f.sha256Hex())
                }
            } else {
                RunManifest.reset()
            }
        } else {
            RunManifest.reset()
        }
    }

    // Every line of a log file, with its tick from the log's start. A log cut short (the game closed without ending it)
    // reads up to its last whole line.
    fun read(bytes: ByteArray, to: (Int, Line) -> Unit) {
        require(bytes.size >= HEADER && java.nio.ByteBuffer.wrap(bytes).int == MAGIC) { "not a log" }
        Items.resetRun()
        BinItems.resetRun()
        DataDefs.resetRun()
        AttrDefs.resetRun()
        GearDefs.resetRun()
        Grids.resetBiomes()
        SoundLog.reset()
        MiscLog.reset()
        ParticleLog.reset()
        TabLog.reset()
        TextLog.reset()
        val r = LogReader().apply { of(bytes, bytes.size, HEADER) }
        var t = 0
        try {
            while (true) {
                val f = r.varint()
                if (f == LogEnd.formId) return
                val l = Lines.read(r, f)
                when (l) {
                    is ItemDef -> l.key?.let(Items::defineTemplate)
                    is HeadDef -> l.profile?.let(Items::defineHead)
                    is ItemBdef -> BinItems.defineTemplate(l.item, l.patch)
                    is DataDef -> DataDefs.define(l.values)
                    is AttrDef -> AttrDefs.define(l.values)
                    is GearDef -> GearDefs.define(l.slots)
                    is SoundDef -> SoundLog.define(l.id, l.direct, l.source, l.vol)
                    is RoomBiomedef -> Grids.defineBiome(l.data)
                    is RoomBiome -> Grids.setChunkBiome(l.cx, l.cz, l.id)
                    else -> {}
                }
                if (l is LogTick) t += l.ticks + 1 else to(t, l)
            }
        } catch (_: EOFException) {
        }
    }

    private fun begin(tick: Int, s: String) {
        end()
        Blocks.reset()
        Mates.reset()
        Mobs.reset()
        Projectiles.reset()
        Stands.reset()
        Displays.reset()
        MiscEntities.reset()
        EntUuids.reset()
        You.resetEntityData()
        MenuLog.reset()
        SoundLog.reset()
        MiscLog.reset()
        ParticleLog.reset()
        TabLog.reset()
        TextLog.reset()
        Items.resetRun()
        BinItems.resetRun()
        DataDefs.resetRun()
        AttrDefs.resetRun()
        GearDefs.resetRun()
        Grids.resetBiomes()
        server = s
        base = tick
        last = tick
        if (Encoder.live && !isHypixelHost(Encoder.mc.currentServer?.ip)) return
        val d = dir ?: return
        val startMs = clockMsOverride?.invoke() ?: System.currentTimeMillis()
        val ldt = LocalDateTime.ofInstant(Instant.ofEpochMilli(startMs), ZoneId.systemDefault())
        val baseStem = ldt.format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + "_" + s.filter(Char::isLetterOrDigit)
        val stem = if (baseStem == lastBaseStem) {
            sameStemSeq++
            "${baseStem}_${sameStemSeq}"
        } else {
            lastBaseStem = baseStem
            sameStemSeq = 1
            baseStem
        }
        val flags = (if (Encoder.extras) 1 else 0) or (if (keepRaw) 2 else 0)
        val hdrOut = ByteArrayOutputStream(HEADER)
        DataOutputStream(hdrOut).apply {
            writeInt(MAGIC)
            writeByte(VERSION)
            writeByte(flags)
            writeInt(SharedConstants.getProtocolVersion())
            for (sz in Catalogue.sizes) writeInt(sz)
            writeLong(startMs)
        }
        val hdrBytes = hdrOut.toByteArray()
        if (asyncIo) {
            chunkPos = 0
            asyncRecording = true
            enqueue(Job.Open(d, stem, hdrBytes, packAndCompress))
            RunManifest.begin(s, tick, startMs)
            return
        }
        Files.createDirectories(d)
        val ext = if (packAndCompress) ".admp.xz" else ".admlog"
        var p = d.resolve(stem + ext)
        var n = 2
        while (packAndCompress && Files.exists(p)) {
            p = d.resolve("${stem}_$n$ext")
            n++
        }
        val mem = if (packAndCompress) ByteArrayOutputStream(1 shl 20) else null
        val o = CountingDigestStream(mem ?: BufferedOutputStream(Files.newOutputStream(p)))
        o.write(hdrBytes)
        file = o
        memBuf = mem
        logPath = p
        RunManifest.begin(s, tick, startMs)
    }
}

class LogOut internal constructor() {
    internal var b = ByteArray(128)
    internal var size = 0
        private set

    internal fun clear() { size = 0 }

    private fun ensure(n: Int) {
        if (size + n <= b.size) return
        var cap = b.size
        while (cap < size + n) cap *= 2
        b = b.copyOf(cap)
    }

    fun u8(v: Int) { ensure(1); b[size++] = v.toByte() }
    fun u32(v: Int) {
        ensure(4)
        b[size++] = (v ushr 24).toByte()
        b[size++] = (v ushr 16).toByte()
        b[size++] = (v ushr 8).toByte()
        b[size++] = v.toByte()
    }
    fun u64(v: Long) { u32((v ushr 32).toInt()); u32(v.toInt()) }
    fun f32(v: Float) = u32(v.toRawBits())
    fun f64(v: Double) = u64(java.lang.Double.doubleToRawLongBits(v))
    fun raw(a: ByteArray) { ensure(a.size); System.arraycopy(a, 0, b, size, a.size); size += a.size }

    fun varint(v: Int) {
        var x = v
        while (x and 0x7f.inv() != 0) { u8((x and 0x7f) or 0x80); x = x ushr 7 }
        u8(x)
    }
    fun uint(v: Int, label: String) { if (v < 0) error("$label $v"); varint(v) }
    fun bounded(v: Int, lim: Int, label: String) {
        if (v !in 0 until lim) error("$label $v")
        if (lim <= 256) u8(v) else varint(v)
    }
    fun zz(v: Int) = varint((v shl 1) xor (v shr 31))
    fun varlong(v: Long) {
        var x = v
        while (x and 0x7fL.inv() != 0L) { u8(((x and 0x7f) or 0x80).toInt()); x = x ushr 7 }
        u8(x.toInt())
    }
    fun zzlong(v: Long) = varlong((v shl 1) xor (v shr 63))

    fun bytes(a: IntArray) { varint(a.size); ensure(a.size); for (v in a) b[size++] = v.toByte() }
    fun uints(a: IntArray) { varint(a.size); for (v in a) varint(v) }
    fun blob(a: ByteArray) { varint(a.size); raw(a) }
    private val lpBuf = Unpooled.buffer(16)
    private val attrIds = HashMap<String, Int>()

    fun uuid(u: java.util.UUID) { u64(u.mostSignificantBits); u64(u.leastSignificantBits) }
    fun vec3(a: DoubleArray) {
        val v = Vec3(a[0], a[1], a[2])
        lpBuf.clear()
        LpVec3.write(lpBuf, v)
        val n = lpBuf.readableBytes()
        if (n in 1..255) {
            val r = LpVec3.read(lpBuf)
            if (java.lang.Double.doubleToRawLongBits(r.x) == java.lang.Double.doubleToRawLongBits(a[0]) &&
                java.lang.Double.doubleToRawLongBits(r.y) == java.lang.Double.doubleToRawLongBits(a[1]) &&
                java.lang.Double.doubleToRawLongBits(r.z) == java.lang.Double.doubleToRawLongBits(a[2])) {
                u8(n)
                ensure(n)
                lpBuf.getBytes(0, b, size, n)
                size += n
                return
            }
        }
        u8(0); f64(a[0]); f64(a[1]); f64(a[2])
    }
    fun str(s: String?) {
        if (s == null) return varint(0)
        val t = s.toByteArray()
        varint(t.size + 1)
        raw(t)
    }
    // a frame is four ints: ms since the frame before, 1 if absolute, then mouse counts or the angles' float bits
    fun frames(a: IntArray) {
        varint(a.size / 4)
        for (k in a.indices step 4) {
            varint(a[k] * 2 + a[k + 1])
            if (a[k + 1] == 1) { u32(a[k + 2]); u32(a[k + 3]) } else { zz(a[k + 2]); zz(a[k + 3]) }
        }
    }
    // columnar look frames: raw dt column, then dcy column, then dcx column (single abs-presence flag in header)
    fun framesd(a: IntArray) {
        val nf = a.size / 4
        var hasAbs = false
        var k = 1
        while (k < a.size) { if (a[k] == 1) { hasAbs = true; break }; k += 4 }
        varint((nf shl 1) or (if (hasAbs) 1 else 0))
        if (!hasAbs) {
            for (i in a.indices step 4) varint(a[i])
            for (i in a.indices step 4) zz(a[i + 2])
            for (i in a.indices step 4) zz(a[i + 3])
        } else {
            for (i in a.indices step 4) varint((a[i] shl 1) or a[i + 1])
            for (i in a.indices step 4) if (a[i + 1] == 1) u32(a[i + 2]) else zz(a[i + 2])
            for (i in a.indices step 4) if (a[i + 1] == 1) u32(a[i + 3]) else zz(a[i + 3])
        }
    }
    fun value(x: Any?) {
        when (x) {
            null -> u8(0)
            false -> u8(1)
            true -> u8(2)
            is Byte -> { u8(3); u8(x.toInt()) }
            is Int -> { u8(4); zz(x) }
            is Long -> { u8(5); zzlong(x) }
            is Float -> { u8(6); f32(x) }
            is Double -> { u8(7); f64(x) }
            is String -> { u8(8); str(x) }
            is Text -> { u8(9); str(x.plain); str(x.json) }
            is Item -> { u8(10); item(x) }
            is ByteArray -> { u8(11); blob(x) }
            is IntArray -> { u8(12); varint(x.size); for (v in x) zz(v) }
            is FloatArray -> { u8(13); varint(x.size); for (v in x) f32(v) }
            else -> error("no value tag for ${x.javaClass.simpleName}")
        }
    }
    fun item(i: Item?) {
        if (i == null) return u8(0)
        u8(1)
        val t = Items.of(i)
        varint(i.count)
        val k = Items.templateIndex(t.key)
        if (k != null) varint(k + 1) else { varint(0); str(t.key) }
        if (Items.hasDye(t.key)) { u8(t.dye ushr 16); u8(t.dye ushr 8); u8(t.dye) }
        if (Items.hasProfile(t.key)) {
            val h = Items.headIndex(t.profile)
            if (h != null) varint(h + 1) else { varint(0); str(t.profile) }
        }
    }
    fun datas(d: Datas) {
        varint(d.idx.size)
        for (k in d.idx.indices) { u8(d.idx[k]); u8(d.types[k]); value(d.vals[k]) }
    }
    fun attrs(a: Attrs) {
        varint(a.names.size)
        for (k in a.names.indices) {
            val name = a.names[k]
            val id = attrIds.getOrPut(name) {
                BuiltInRegistries.ATTRIBUTE.getValue(Identifier.parse(name))?.let { BuiltInRegistries.ATTRIBUTE.getId(it) } ?: -1
            }
            if (id >= 0) varint(id + 1) else { varint(0); str(name) }
            f64(a.bases[k])
            val m = a.mods[k]
            varint(m.size)
            for (s in m) str(s)
        }
    }
    fun gear(g: GearList) {
        varint(g.slots.size)
        for (k in g.slots.indices) { u8(g.slots[k]); item(g.items[k]) }
    }
    fun pspawn(s: ProjSpawnData) {
        val h0 = (s.kindIdx and 15) or
            (if (s.deltaSameTick) 16 else 0) or
            (if (s.hasRot) 32 else 0) or
            (if (s.hasVel) 64 else 0) or
            (if (s.diffSpawnData) 128 else 0)
        val h1 = (s.leadMotion and 3) or
            (if (s.dataDef >= 0) 4 else 0) or
            ((s.trailMotion and 3) shl 3) or
            ((s.head0Count and 7) shl 5)
        u8(h0); u8(h1)
        varint(s.slot)
        zz(s.x32); zz(s.y32); zz(s.z32)
        if (s.hasRot) { u8(s.yaw); u8(s.pitch) }
        if (s.hasVel) { zz(s.svx); zz(s.svy); zz(s.svz) }
        if (s.diffSpawnData) zz(s.spawnData)
        if (s.dataDef >= 0) varint(s.dataDef)
        if (s.trailMotion == 3) { zz(s.tvx); zz(s.tvy); zz(s.tvz) }
    }
    fun mspawn(s: MobSpawnData) {
        val h0 = (if (s.deltaSameTick) 1 else 0) or
            ((s.rotMode and 3) shl 1) or
            (if (s.hasSpawnVel) 8 else 0) or
            (if (s.spawnData != 0) 16 else 0) or
            (if (s.dataDef >= 0) 32 else 0) or
            ((s.trailMotion and 3) shl 6)
        val h1 = (if (s.kind >= 0) 1 else 0) or
            (if (s.gearDef >= 0) 2 else 0) or
            (if (s.attrDef >= 0) 4 else 0) or
            (if (s.attrDef >= 0 && s.attrPerm != 0L) 8 else 0)
        u8(h0); u8(h1)
        varint(s.slot)
        if (s.kind >= 0) varint(s.kind)
        zz(s.x32); zz(s.y32); zz(s.z32)
        when (s.rotMode) {
            1 -> u8(s.yaw)
            2 -> { u8(s.yaw); u8(s.pitch) }
            3 -> { u8(s.yaw); u8(s.pitch); u8(s.head) }
        }
        if (s.hasSpawnVel) { zz(s.svx); zz(s.svy); zz(s.svz) }
        if (s.spawnData != 0) zz(s.spawnData)
        if (s.dataDef >= 0) varint(s.dataDef)
        if (s.trailMotion == 3) { zz(s.tvx); zz(s.tvy); zz(s.tvz) }
        if (s.gearDef >= 0) varint(s.gearDef)
        if (s.attrDef >= 0) {
            varint(s.attrDef)
            if (s.attrPerm != 0L) varlong(s.attrPerm)
        }
    }
    fun mrefresh(r: MobRefreshData) {
        varint(r.slot)
        val hdr = (if (r.attrDef >= 0) 1 else 0) or
            (if (r.attrDef >= 0 && r.attrPerm != 0L) 2 else 0) or
            (if (r.gearDef >= 0) 4 else 0) or
            ((r.headMode and 7) shl 3)
        u8(hdr)
        if (r.attrDef >= 0) {
            varint(r.attrDef)
            if (r.attrPerm != 0L) varlong(r.attrPerm)
        }
        if (r.gearDef >= 0) varint(r.gearDef)
        if (r.headMode == 4) u8(r.dhead)
    }
    fun mobmv(m: MobMoveData) {
        val hasY = when (m.kind) { 0, 1 -> m.dy != 0; 2 -> m.dpitch != 0; else -> false }
        val hasP = when (m.kind) { 0 -> m.dx != 0 || m.dz != 0; 1 -> m.dpitch != 0; else -> false }
        val hdr = (m.kind and 3) or
            ((m.ground and 1) shl 2) or
            (if (hasY) 8 else 0) or
            (if (hasP) 16 else 0) or
            ((m.headMode and 7) shl 5)
        varint(m.slot)
        u8(hdr)
        when (m.kind) {
            0 -> {
                if (hasP) { u8(m.dx); u8(m.dz) }
                if (hasY) u8(m.dy)
            }
            1 -> {
                u8(m.dx); u8(m.dz)
                if (hasY) u8(m.dy)
                u8(m.dyaw)
                if (hasP) u8(m.dpitch)
            }
            2 -> {
                u8(m.dyaw)
                if (hasY) u8(m.dpitch)
            }
        }
        if (m.headMode == 4) u8(m.dhead)
    }
    fun sspawn(s: StandSpawnData) {
        val h0 = (if (s.deltaSameTick) 1 else 0) or
            ((s.rotMode and 3) shl 1) or
            (if (s.hasVel) 8 else 0) or
            (if (s.leadStill) 16 else 0) or
            (if (s.dataDef >= 0) 32 else 0) or
            (if (s.attrDef >= 0) 64 else 0) or
            (if (s.trailStill) 128 else 0)
        val h1 = (if (s.attrDef >= 0 && s.attrPerm != 0L) 1 else 0) or
            (if (s.gearDef >= 0) 2 else 0) or
            (if (s.spawnData != 0) 4 else 0)
        u8(h0); u8(h1)
        varint(s.slot)
        zz(s.x32); zz(s.y32); zz(s.z32)
        when (s.rotMode) {
            1 -> u8(s.yaw)
            2 -> { u8(s.yaw); u8(s.pitch) }
            3 -> { u8(s.yaw); u8(s.pitch); u8(s.head) }
        }
        if (s.hasVel) { zz(s.svx); zz(s.svy); zz(s.svz) }
        if (s.spawnData != 0) zz(s.spawnData)
        if (s.dataDef >= 0) varint(s.dataDef)
        if (s.attrDef >= 0) {
            varint(s.attrDef)
            if (s.attrPerm != 0L) varlong(s.attrPerm)
        }
        if (s.gearDef >= 0) varint(s.gearDef)
    }
    private fun signedLELongLen(v: Long): Int {
        if (v == 0L) return 0
        for (k in 1..7) {
            val shift = (8 - k) * 8
            if ((v shl shift) shr shift == v) return k
        }
        return 8
    }
    private fun signedLEIntLen(v: Int): Int {
        if (v == 0) return 0
        for (k in 1..3) {
            val shift = (4 - k) * 8
            if ((v shl shift) shr shift == v) return k
        }
        return 4
    }
    private fun writeSignedLELong(v: Long, len: Int) {
        if (len == 0) return
        ensure(len)
        for (i in 0 until len) b[size++] = (v ushr (i * 8)).toByte()
    }
    private fun writeSignedLEInt(v: Int, len: Int) {
        if (len == 0) return
        ensure(len)
        for (i in 0 until len) b[size++] = (v ushr (i * 8)).toByte()
    }
    fun syncres(r: SyncRes) {
        val xl = signedLELongLen(r.dx)
        val yl = signedLELongLen(r.dy)
        val zl = signedLELongLen(r.dz)
        val yawl = signedLEIntLen(r.dyaw)
        val pitchl = signedLEIntLen(r.dpitch)
        u8((xl and 15) or ((yl and 15) shl 4))
        u8((zl and 15) or ((yawl and 15) shl 4))
        u8((pitchl and 15) or ((r.ground and 1) shl 4) or ((r.flags and 7) shl 5))
        writeSignedLELong(r.dx, xl)
        writeSignedLELong(r.dy, yl)
        writeSignedLELong(r.dz, zl)
        writeSignedLEInt(r.dyaw, yawl)
        writeSignedLEInt(r.dpitch, pitchl)
    }
    fun youres(r: YouRes) {
        val xl = signedLELongLen(r.dx)
        val yl = signedLELongLen(r.dy)
        val zl = signedLELongLen(r.dz)
        u8((xl and 15) or ((yl and 15) shl 4))
        u8((zl and 15) or ((r.wall and 1) shl 4) or ((r.mode and 7) shl 5))
        writeSignedLELong(r.dx, xl)
        writeSignedLELong(r.dy, yl)
        writeSignedLELong(r.dz, zl)
    }
    fun bitem(b: BinItem) {
        if (b.isEmpty) return u8(0)
        val flags = 0x10 or
            (if (b.count != 1) 1 else 0) or
            (if (b.rgb >= 0) 2 else 0) or
            (if (b.headIdx >= 0) 4 else 0) or
            (if (b.damage >= 0) 8 else 0)
        u8(flags)
        varint(b.tplIdx)
        if ((flags and 1) != 0) varint(b.count)
        if ((flags and 2) != 0) { u8(b.rgb ushr 16); u8(b.rgb ushr 8); u8(b.rgb) }
        if ((flags and 4) != 0) varint(b.headIdx)
        if ((flags and 8) != 0) varint(b.damage)
    }
    fun bcont(c: MenuContDiff) {
        u8(if (c.carriedChanged) 1 else 0)
        if (c.carriedChanged) bitem(c.carried)
        varint(c.slots.size)
        for (i in c.slots.indices) { varint(c.slots[i]); bitem(c.items[i]) }
    }
    fun sburst(b: MenuSlotBurst) {
        bitem(b.mode)
        varint(b.relSlots.size)
        for (i in b.relSlots.indices) { varint(b.relSlots[i]); bitem(b.overrides[i]) }
    }
    private fun clickRef(r: ClickRef) {
        u8(r.tag)
        when (r.tag) {
            1, 2 -> varint(r.slot)
            3 -> blob(r.raw!!)
        }
    }
    fun mclick(m: MenuClickData) {
        clickRef(m.carried)
        varint(m.slots.size)
        for (i in m.slots.indices) { zz(m.slots[i]); clickRef(m.refs[i]) }
    }
}

class LogReader internal constructor() {
    private var b = ByteArray(0)
    private var end = 0
    private var pos = 0

    internal fun of(bytes: ByteArray, size: Int, start: Int = 0) { b = bytes; end = size; pos = start }
    internal val hasMore get() = pos < end

    fun u8(): Int {
        if (pos >= end) throw EOFException()
        return b[pos++].toInt() and 0xff
    }
    fun u32(): Int {
        if (pos + 4 > end) throw EOFException()
        val v = ((b[pos].toInt() and 0xff) shl 24) or ((b[pos + 1].toInt() and 0xff) shl 16) or ((b[pos + 2].toInt() and 0xff) shl 8) or (b[pos + 3].toInt() and 0xff)
        pos += 4
        return v
    }
    fun u64(): Long = (u32().toLong() shl 32) or (u32().toLong() and 0xffffffffL)
    fun f32(): Float = Float.fromBits(u32())
    fun f64(): Double = java.lang.Double.longBitsToDouble(u64())

    fun varint(): Int {
        var v = 0
        var k = 0
        while (true) {
            val c = u8()
            v = v or ((c and 0x7f) shl k)
            if (c and 0x80 == 0) return v
            k += 7
        }
    }
    fun bounded(lim: Int, label: String): Int =
        (if (lim <= 256) u8() else varint()).also { require(it in 0 until lim) { "$label $it" } }
    fun zz(): Int = varint().let { (it ushr 1) xor -(it and 1) }
    fun varlong(): Long {
        var v = 0L
        var k = 0
        while (true) {
            val c = u8().toLong()
            v = v or ((c and 0x7f) shl k)
            if (c and 0x80 == 0L) return v
            k += 7
        }
    }
    fun zzlong(): Long = varlong().let { (it ushr 1) xor -(it and 1) }

    fun bytes() = IntArray(varint()) { u8() }
    fun uints() = IntArray(varint()) { varint() }
    fun blob(): ByteArray {
        val n = varint()
        if (pos + n > end) throw EOFException()
        return b.copyOfRange(pos, pos + n).also { pos += n }
    }
    private val lpBuf = Unpooled.buffer(16)

    fun uuid() = java.util.UUID(u64(), u64())
    fun vec3(): DoubleArray {
        val n = u8()
        if (n == 0) return doubleArrayOf(f64(), f64(), f64())
        if (pos + n > end) throw EOFException()
        lpBuf.clear()
        lpBuf.writeBytes(b, pos, n)
        pos += n
        val v = LpVec3.read(lpBuf)
        return doubleArrayOf(v.x, v.y, v.z)
    }
    fun str(): String? {
        val l = varint()
        if (l == 0) return null
        val n = l - 1
        if (pos + n > end) throw EOFException()
        return String(b, pos, n).also { pos += n }
    }
    fun frames(): IntArray {
        val a = IntArray(varint() * 4)
        for (k in a.indices step 4) {
            val h = varint()
            a[k] = h ushr 1
            a[k + 1] = h and 1
            if (a[k + 1] == 1) { a[k + 2] = u32(); a[k + 3] = u32() } else { a[k + 2] = zz(); a[k + 3] = zz() }
        }
        return a
    }
    fun framesd(): IntArray {
        val hdr = varint()
        val nf = hdr ushr 1
        val hasAbs = (hdr and 1) != 0
        val a = IntArray(nf * 4)
        if (!hasAbs) {
            for (i in a.indices step 4) { a[i] = varint(); a[i + 1] = 0 }
            for (i in a.indices step 4) a[i + 2] = zz()
            for (i in a.indices step 4) a[i + 3] = zz()
        } else {
            for (i in a.indices step 4) { val h = varint(); a[i] = h ushr 1; a[i + 1] = h and 1 }
            for (i in a.indices step 4) a[i + 2] = if (a[i + 1] == 1) u32() else zz()
            for (i in a.indices step 4) a[i + 3] = if (a[i + 1] == 1) u32() else zz()
        }
        return a
    }
    fun value(): Any? = when (val t = u8()) {
        0 -> null
        1 -> false
        2 -> true
        3 -> u8().toByte()
        4 -> zz()
        5 -> zzlong()
        6 -> f32()
        7 -> f64()
        8 -> str()
        9 -> Text(str()!!, str()!!)
        10 -> item()
        11 -> blob()
        12 -> IntArray(varint()) { zz() }
        13 -> FloatArray(varint()) { f32() }
        else -> error("value tag $t")
    }
    fun item(): Item? {
        if (u8() == 0) return null
        val count = varint()
        val k = varint()
        val key = if (k > 0) Items.templateByIndex(k - 1) else str()!!
        val dye = if (Items.hasDye(key)) (u8() shl 16) or (u8() shl 8) or u8() else Items.NO_DYE
        val profile = if (!Items.hasProfile(key)) null else {
            val h = varint()
            if (h > 0) Items.headByIndex(h - 1) else str()
        }
        return Items.item(Items.Tpl(key, dye, profile), count)
    }
    fun datas(): Datas {
        val n = varint()
        val idx = IntArray(n)
        val types = IntArray(n)
        val vals = arrayOfNulls<Any?>(n)
        for (k in 0 until n) { idx[k] = u8(); types[k] = u8(); vals[k] = value() }
        return Datas(idx, types, vals)
    }
    fun attrs(): Attrs {
        val n = varint()
        val names = Array(n) { "" }
        val bases = DoubleArray(n)
        val mods = Array(n) { emptyList<String>() }
        for (k in 0 until n) {
            val id = varint()
            names[k] = if (id > 0) BuiltInRegistries.ATTRIBUTE.getKey(BuiltInRegistries.ATTRIBUTE.byId(id - 1)!!).toString() else str()!!
            bases[k] = f64()
            mods[k] = List(varint()) { str()!! }
        }
        return Attrs(names, bases, mods)
    }
    fun gear(): GearList {
        val n = varint()
        val slots = IntArray(n)
        val items = arrayOfNulls<Item?>(n)
        for (k in 0 until n) { slots[k] = u8(); items[k] = item() }
        return GearList(slots, items)
    }
    fun pspawn(): ProjSpawnData {
        val h0 = u8()
        val h1 = u8()
        val kindIdx = h0 and 15
        val deltaSameTick = (h0 and 16) != 0
        val hasRot = (h0 and 32) != 0
        val hasVel = (h0 and 64) != 0
        val diffSpawnData = (h0 and 128) != 0
        val leadMotion = h1 and 3
        val hasDataDef = (h1 and 4) != 0
        val trailMotion = (h1 ushr 3) and 3
        val head0Count = (h1 ushr 5) and 7
        val slot = varint()
        val x32 = zz(); val y32 = zz(); val z32 = zz()
        val yaw = if (hasRot) u8() else 0
        val pitch = if (hasRot) u8() else 0
        val svx = if (hasVel) zz() else 0
        val svy = if (hasVel) zz() else 0
        val svz = if (hasVel) zz() else 0
        val spawnData = if (diffSpawnData) zz() else 0
        val dataDef = if (hasDataDef) varint() else -1
        val tvx = if (trailMotion == 3) zz() else 0
        val tvy = if (trailMotion == 3) zz() else 0
        val tvz = if (trailMotion == 3) zz() else 0
        return ProjSpawnData(slot, kindIdx, deltaSameTick, x32, y32, z32, hasRot, yaw, pitch,
            hasVel, svx, svy, svz, diffSpawnData, spawnData, leadMotion, dataDef, trailMotion, tvx, tvy, tvz, head0Count)
    }
    fun mspawn(): MobSpawnData {
        val h0 = u8()
        val h1 = u8()
        val deltaSameTick = (h0 and 1) != 0
        val rotMode = (h0 ushr 1) and 3
        val hasSpawnVel = (h0 and 8) != 0
        val hasSpawnData = (h0 and 16) != 0
        val hasDataDef = (h0 and 32) != 0
        val trailMotion = (h0 ushr 6) and 3
        val hasKind = (h1 and 1) != 0
        val hasGearDef = (h1 and 2) != 0
        val hasAttrDef = (h1 and 4) != 0
        val hasAttrPerm = (h1 and 8) != 0
        val slot = varint()
        val kind = if (hasKind) varint() else -1
        val x32 = zz(); val y32 = zz(); val z32 = zz()
        var yaw = 0; var pitch = 0; var head = 0
        when (rotMode) {
            1 -> { yaw = u8(); head = yaw }
            2 -> { yaw = u8(); pitch = u8(); head = yaw }
            3 -> { yaw = u8(); pitch = u8(); head = u8() }
        }
        val svx = if (hasSpawnVel) zz() else 0
        val svy = if (hasSpawnVel) zz() else 0
        val svz = if (hasSpawnVel) zz() else 0
        val spawnData = if (hasSpawnData) zz() else 0
        val dataDef = if (hasDataDef) varint() else -1
        val tvx = if (trailMotion == 3) zz() else 0
        val tvy = if (trailMotion == 3) zz() else 0
        val tvz = if (trailMotion == 3) zz() else 0
        val gearDef = if (hasGearDef) varint() else -1
        val attrDef = if (hasAttrDef) varint() else -1
        val attrPerm = if (hasAttrDef && hasAttrPerm) varlong() else 0L
        return MobSpawnData(slot, kind, deltaSameTick, x32, y32, z32, rotMode, yaw, pitch, head,
            hasSpawnVel, svx, svy, svz, spawnData, dataDef, trailMotion, tvx, tvy, tvz, gearDef, attrDef, attrPerm)
    }
    fun mrefresh(): MobRefreshData {
        val slot = varint()
        val hdr = u8()
        val hasAttr = (hdr and 1) != 0
        val hasPerm = (hdr and 2) != 0
        val hasGear = (hdr and 4) != 0
        val headMode = (hdr ushr 3) and 7
        val attrDef = if (hasAttr) varint() else -1
        val attrPerm = if (hasAttr && hasPerm) varlong() else 0L
        val gearDef = if (hasGear) varint() else -1
        val dhead = if (headMode == 4) u8() else 0
        return MobRefreshData(slot, attrDef, attrPerm, gearDef, headMode, dhead)
    }
    fun mobmv(): MobMoveData {
        val slot = varint()
        val hdr = u8()
        val kind = hdr and 3
        val ground = (hdr ushr 2) and 1
        val hasY = (hdr and 8) != 0
        val hasP = (hdr and 16) != 0
        val headMode = (hdr ushr 5) and 7
        var dx = 0; var dy = 0; var dz = 0; var dyaw = 0; var dpitch = 0
        when (kind) {
            0 -> {
                if (hasP) { dx = u8().toByte().toInt(); dz = u8().toByte().toInt() }
                if (hasY) dy = u8().toByte().toInt()
            }
            1 -> {
                dx = u8().toByte().toInt(); dz = u8().toByte().toInt()
                if (hasY) dy = u8().toByte().toInt()
                dyaw = u8()
                if (hasP) dpitch = u8()
            }
            2 -> {
                dyaw = u8()
                if (hasY) dpitch = u8()
            }
        }
        val dhead = if (headMode == 4) u8() else 0
        return MobMoveData(slot, kind, ground, dx, dy, dz, dyaw, dpitch, headMode, dhead)
    }
    fun sspawn(): StandSpawnData {
        val h0 = u8()
        val h1 = u8()
        val deltaSameTick = (h0 and 1) != 0
        val rotMode = (h0 ushr 1) and 3
        val hasVel = (h0 and 8) != 0
        val leadStill = (h0 and 16) != 0
        val hasDataDef = (h0 and 32) != 0
        val hasAttrDef = (h0 and 64) != 0
        val trailStill = (h0 and 128) != 0
        val hasAttrPerm = (h1 and 1) != 0
        val hasGearDef = (h1 and 2) != 0
        val hasSpawnData = (h1 and 4) != 0
        val slot = varint()
        val x32 = zz(); val y32 = zz(); val z32 = zz()
        var yaw = 0; var pitch = 0; var head = 0
        when (rotMode) {
            1 -> yaw = u8()
            2 -> { yaw = u8(); pitch = u8() }
            3 -> { yaw = u8(); pitch = u8(); head = u8() }
        }
        val svx = if (hasVel) zz() else 0
        val svy = if (hasVel) zz() else 0
        val svz = if (hasVel) zz() else 0
        val spawnData = if (hasSpawnData) zz() else 0
        val dataDef = if (hasDataDef) varint() else -1
        val attrDef = if (hasAttrDef) varint() else -1
        val attrPerm = if (hasAttrDef && hasAttrPerm) varlong() else 0L
        val gearDef = if (hasGearDef) varint() else -1
        return StandSpawnData(slot, deltaSameTick, x32, y32, z32, rotMode, yaw, pitch, head,
            hasVel, svx, svy, svz, spawnData, leadStill, dataDef, attrDef, attrPerm, trailStill, gearDef)
    }
    private fun readSignedLELong(len: Int): Long {
        if (len == 0) return 0L
        if (pos + len > end) throw EOFException()
        var v = 0L
        for (i in 0 until len) v = v or ((b[pos++].toLong() and 0xffL) shl (i * 8))
        if (len < 8) {
            val shift = (8 - len) * 8
            v = (v shl shift) shr shift
        }
        return v
    }
    private fun readSignedLEInt(len: Int): Int {
        if (len == 0) return 0
        if (pos + len > end) throw EOFException()
        var v = 0
        for (i in 0 until len) v = v or ((b[pos++].toInt() and 0xff) shl (i * 8))
        if (len < 4) {
            val shift = (4 - len) * 8
            v = (v shl shift) shr shift
        }
        return v
    }
    fun syncres(): SyncRes {
        val b0 = u8()
        val b1 = u8()
        val b2 = u8()
        val xl = b0 and 15; val yl = b0 ushr 4
        val zl = b1 and 15; val yawl = b1 ushr 4
        val pitchl = b2 and 15; val ground = (b2 ushr 4) and 1; val flags = b2 ushr 5
        require(xl <= 8 && yl <= 8 && zl <= 8 && yawl <= 4 && pitchl <= 4) { "syncres len $xl,$yl,$zl,$yawl,$pitchl" }
        val dx = readSignedLELong(xl)
        val dy = readSignedLELong(yl)
        val dz = readSignedLELong(zl)
        val dyaw = readSignedLEInt(yawl)
        val dpitch = readSignedLEInt(pitchl)
        return SyncRes(dx, dy, dz, dyaw, dpitch, ground, flags)
    }
    fun youres(): YouRes {
        val b0 = u8()
        val b1 = u8()
        val xl = b0 and 15; val yl = b0 ushr 4
        val zl = b1 and 15; val wall = (b1 ushr 4) and 1; val mode = b1 ushr 5
        require(xl <= 8 && yl <= 8 && zl <= 8) { "youres len $xl,$yl,$zl" }
        return YouRes(readSignedLELong(xl), readSignedLELong(yl), readSignedLELong(zl), wall, mode)
    }
    fun bitem(): BinItem {
        val flags = u8()
        if (flags == 0) return BinItem.EMPTY
        val tplIdx = varint()
        val count = if ((flags and 1) != 0) varint() else 1
        val rgb = if ((flags and 2) != 0) (u8() shl 16) or (u8() shl 8) or u8() else -1
        val headIdx = if ((flags and 4) != 0) varint() else -1
        val damage = if ((flags and 8) != 0) varint() else -1
        return BinItem(tplIdx, count, rgb, headIdx, damage)
    }
    fun bcont(): MenuContDiff {
        val cc = u8() != 0
        val carried = if (cc) bitem() else BinItem.EMPTY
        val n = varint()
        val slots = IntArray(n)
        val items = Array(n) { BinItem.EMPTY }
        for (i in 0 until n) { slots[i] = varint(); items[i] = bitem() }
        return MenuContDiff(cc, carried, slots, items)
    }
    fun sburst(): MenuSlotBurst {
        val mode = bitem()
        val n = varint()
        val relSlots = IntArray(n)
        val overrides = Array(n) { BinItem.EMPTY }
        for (i in 0 until n) { relSlots[i] = varint(); overrides[i] = bitem() }
        return MenuSlotBurst(mode, relSlots, overrides)
    }
    private fun clickRef(): ClickRef = when (val tag = u8()) {
        0 -> ClickRef.EMPTY
        1 -> ClickRef(1, varint(), null)
        2 -> ClickRef(2, varint(), null)
        3 -> ClickRef(3, -1, blob())
        4 -> ClickRef.CURSOR
        else -> error("clickRef tag $tag")
    }
    fun mclick(): MenuClickData {
        val carried = clickRef()
        val n = varint()
        val slots = IntArray(n)
        val refs = Array(n) { ClickRef.EMPTY }
        for (i in 0 until n) { slots[i] = zz(); refs[i] = clickRef() }
        return MenuClickData(carried, slots, refs)
    }
}
