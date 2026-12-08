package com.devgineerclient.recorder
import com.engineerclient.adr.AdrCodec
import com.google.gson.*
import org.slf4j.LoggerFactory
import org.tukaani.xz.*
import java.io.*
import java.nio.ByteBuffer
import java.nio.channels.*
import java.nio.file.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.*
import java.util.concurrent.*
import java.util.concurrent.atomic.*
import java.util.concurrent.locks.LockSupport
import java.util.zip.GZIPOutputStream
import kotlin.io.path.name
object RecorderFiles {
    const val FORMAT = "recorder-2"; const val GIB = 1024L * 1024 * 1024; const val LOCK = ".lock"; const val RECOVER_IDLE_MS = 2 * 60 * 1000L
    val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")
    val FINAL_NAME = Regex("""^\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}_[A-Za-z0-9]+_[0-9a-f]{6}$""")
    private val classes = ConcurrentHashMap<String, List<String>>(); private val enums = ConcurrentHashMap<String, List<String>>(); private val schemaVersion = AtomicInteger()
    fun newHexId(): String = HexFormat.of().formatHex(ByteArray(3).also { ThreadLocalRandom.current().nextBytes(it) })
    fun sanitizeLabel(s: String?) = (s ?: "").replace(Regex("[^A-Za-z0-9]+"), "").take(40).ifEmpty { "rec" }
    fun pendingName(id: String) = ".pending-$id"; fun finalName(stamp: String, label: String, hex: String) = "${stamp}_${sanitizeLabel(label)}_$hex"
    fun partName(part: Int, ext: String) = "part%04d.%s".format(part, ext)
    fun envelope(kind: String, seq: Long, t: Int, n: Int, ms: Long, ns: Long) =
        StringBuilder(64 + kind.length).append("{\"k\":").also { appendQ(it, kind) }.append(",\"seq\":").append(seq).append(",\"t\":").append(t).append(",\"n\":").append(n).append(",\"ms\":").append(ms).append(",\"ns\":").append(ns).toString()
    fun q(s: String?) = AdrCodec.q(s)
    fun members(json: String) = json.trim().let { if (it.startsWith("{") && it.endsWith("}")) it.substring(1, it.length - 1).trim() else it }
    fun appendQ(sb: StringBuilder, s: String) { AdrCodec.jsonStr(sb, s) }
    fun appendNum(sb: StringBuilder, d: Double) = AdrCodec.appendNum(sb, d); fun appendNum(sb: StringBuilder, f: Float) = AdrCodec.appendNum(sb, f)
    fun appendNum(sb: StringBuilder, l: Long) = AdrCodec.appendNum(sb, l); fun appendNum(sb: StringBuilder, n: Number) = AdrCodec.appendNum(sb, n)
    fun appendError(sb: StringBuilder, t: Throwable) = AdrCodec.appendError(sb, t)
    fun rawRecord(out: ByteArrayOutputStream, seq: Long, dir: Int, phase: Int, bytes: ByteArray?, withheld: Boolean, originalLen: Int = bytes?.size ?: 0) {
        val len = if (withheld) originalLen else (bytes?.size ?: 0)
        out.write(len ushr 24); out.write(len ushr 16); out.write(len ushr 8); out.write(len); varLong(out, seq)
        out.write(dir); out.write(phase); out.write(if (withheld) 1 else 0); if (!withheld && bytes != null) out.write(bytes, 0, bytes.size)
    }
    fun varLong(out: ByteArrayOutputStream, value: Long) { var v = value; while (v and 0x7FL.inv() != 0L) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }; out.write(v.toInt()) }
    fun noteClass(cls: Class<*>, fieldNames: List<String>) { if (classes.putIfAbsent(cls.name, fieldNames.toList()) == null) schemaVersion.incrementAndGet() }
    fun noteEnum(cls: Class<*>) { runCatching { cls.enumConstants }.getOrNull()?.let { if (enums.putIfAbsent(cls.name, it.map { e -> (e as Enum<*>).name }) == null) schemaVersion.incrementAndGet() } }
    fun schemaVersion() = schemaVersion.get()
    fun schemaJson(): String = GsonBuilder().setPrettyPrinting().create().toJson(JsonObject().apply {
        addProperty("format", FORMAT)
        add("classes", JsonObject().apply { classes.toSortedMap().forEach { (k, v) -> add(k, JsonArray().apply { v.forEach(::add) }) } })
        add("enums", JsonObject().apply { enums.toSortedMap().forEach { (k, v) -> add(k, JsonArray().apply { v.forEach(::add) }) } })
    })
    fun writeAtomically(path: Path, text: String) = AdrCodec.atomicWrite(path) { Files.write(it, text.toByteArray(Charsets.UTF_8)) }
    fun deleteRecursively(p: Path) { if (Files.exists(p)) Files.walk(p).use { s -> s.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } } } }
    fun folderSize(p: Path): Long = if (!Files.isDirectory(p)) 0 else Files.walk(p).use { s -> s.filter { Files.isRegularFile(it) }.mapToLong { runCatching { Files.size(it) }.getOrDefault(0L) }.sum() }
    private fun JsonObject.str(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asString
    private fun JsonObject.bool(k: String) = get(k)?.takeIf { it.isJsonPrimitive }?.asBoolean == true
    fun isFinishedRecording(d: Path): Boolean {
        if (!FINAL_NAME.matches(d.name)) return false; val m = readManifest(d) ?: return false
        return m.str("format") == FORMAT && (m.bool("closed") || m.bool("crashed")) && Files.list(d).use { s -> s.noneMatch { it.name.endsWith(".part") } } && !lockedByOther(d)
    }
    fun deleteOldest(root: Path, keep: Set<Path>, bytesToFree: Long): Long {
        if (!Files.isDirectory(root) || bytesToFree <= 0) return 0
        val keepAbs = keep.mapTo(HashSet()) { it.toAbsolutePath().normalize() }; var freed = 0L
        for (d in Files.list(root).use { s -> s.filter { Files.isDirectory(it) && !it.name.startsWith(".") && it.toAbsolutePath().normalize() !in keepAbs }.toList() }.sortedBy { it.name }) {
            if (freed >= bytesToFree) break; if (!runCatching { isFinishedRecording(d) }.getOrDefault(false)) continue
            val size = folderSize(d); deleteRecursively(d); freed += size
        }; return freed
    }
    class DirLock(private val path: Path, private val ch: FileChannel, private val lock: FileLock) {
        fun release(delete: Boolean = false) { runCatching { lock.release() }; runCatching { ch.close() }; if (delete) runCatching { Files.deleteIfExists(path) } }
    }
    fun lockDir(d: Path, create: Boolean): DirLock? {
        val p = d.resolve(LOCK); if (!create && !Files.exists(p)) return null
        val ch = try { FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE) } catch (_: IOException) { return null }
        val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null } catch (_: IOException) { null }
        return if (l == null) { runCatching { ch.close() }; null } else DirLock(p, ch, l)
    }
    fun lockedByOther(d: Path) = Files.exists(d.resolve(LOCK)) && (lockDir(d, false)?.also { it.release() } == null)
    private fun lastWriteMs(d: Path) = Files.list(d).use { s -> var t = 0L; s.forEach { f -> if (f.name == "manifest.json" || f.name.endsWith(".part")) t = maxOf(t, runCatching { Files.getLastModifiedTime(f).toMillis() }.getOrDefault(0L)) }; t }
    fun recover(root: Path, idleMs: Long = RECOVER_IDLE_MS): List<String> {
        val report = ArrayList<String>(); if (!Files.isDirectory(root)) return report
        for (d0 in Files.list(root).use { s -> s.filter { Files.isDirectory(it) }.toList() }) {
            val hasLock = Files.exists(d0.resolve(LOCK)); val lock = if (hasLock) lockDir(d0, false) else null
            if (hasLock && lock == null) { report += "in use ${d0.name}"; continue }
            try {
                if (System.currentTimeMillis() - runCatching { lastWriteMs(d0) }.getOrDefault(0L) < idleMs) { report += "skipped recent ${d0.name}"; continue }
                var d = d0
                if (d.name.startsWith(".pending-")) {
                    val m = readManifest(d)
                    if (m?.bool("confirmed") == true) { val name = usableName(d, m); val target = d.resolveSibling(name); if (!Files.exists(target)) { lock?.release(true); Files.move(d, target); d = target; report += "renamed ${d0.name} -> $name" } }
                    else { if (System.currentTimeMillis() - Files.getLastModifiedTime(d).toMillis() > 3_600_000L) { lock?.release(); deleteRecursively(d); report += "deleted stale ${d.name}" }; continue }
                }
                recoverDir(d)?.let { report += it }
            } catch (t: Throwable) { report += "failed ${d0.name}: $t" } finally { lock?.release(true) }
        }; return report
    }
    fun usableName(d: Path, manifest: JsonObject): String {
        val n = manifest.str("finalName"); if (!n.isNullOrBlank() && !n.startsWith(".") && '/' !in n && '\\' !in n && n != d.name) return n
        val id = d.name.removePrefix(".pending-"); return finalName(id.substringBeforeLast('_'), manifest.str("label") ?: "rec", id.substringAfterLast('_'))
    }
    fun recoverDir(d: Path): String? {
        val parts = Files.list(d).use { s -> s.filter { it.name.endsWith(".part") }.toList() }; val manifest = readManifest(d)
        if (parts.isEmpty() && !(manifest != null && !manifest.bool("complete") && !manifest.bool("crashed") && !manifest.bool("closed"))) return null
        var lostAfter = -1L
        for (p in parts) {
            val name = p.name.removeSuffix(".part"); val partNo = Regex("""^part(\d+)\.""").find(name)?.groupValues?.get(1) ?: continue
            val ends = indexedEnds(d.resolve("part$partNo.idx.jsonl")); lostAfter = maxOf(lostAfter, ends.lastSeq)
            val end = when { name.endsWith(".jsonl.gz") -> ends.json; name.endsWith(".raw.gz") -> ends.raw; name.endsWith(".ent.xz") -> ends.ent; else -> null }
            if (end != null) FileChannel.open(p, StandardOpenOption.WRITE).use { ch -> if (ch.size() > end) ch.truncate(end) }
            p.resolveSibling(name).let { target -> if (!Files.exists(target)) Files.move(p, target) }
        }
        val m = manifest ?: JsonObject().apply { addProperty("format", FORMAT); addProperty("id", d.name) }
        m.addProperty("complete", false); if (m.str("stoppedReason") == null) m.addProperty("crashed", true)
        if (lostAfter < 0) lostAfter = m.get("lastGoodSeq")?.takeIf { it.isJsonPrimitive }?.asLong ?: -1L
        m.addProperty("lostAfterSeq", lostAfter); writeAtomically(d.resolve("manifest.json"), GsonBuilder().setPrettyPrinting().create().toJson(m))
        return "recovered ${d.name} (${parts.size} unfinished files, lost after seq $lostAfter)"
    }
    class Ends(val json: Long, val raw: Long, val ent: Long, val lastSeq: Long)
    fun indexedEnds(idx: Path): Ends {
        var json = 0L; var raw = 0L; var ent = 0L; var last = -1L
        if (Files.exists(idx)) Files.readAllLines(idx).forEach { line ->
            val o = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: return@forEach
            json = maxOf(json, o["off"].asLong + o["len"].asLong); o["rawOff"]?.let { raw = maxOf(raw, it.asLong + o["rawLen"].asLong) }
            o["ent"]?.asJsonArray?.let { ent = maxOf(ent, it[0].asLong + it[1].asLong) }; o["seq"]?.asJsonArray?.let { last = maxOf(last, it[1].asLong) }
        }; return Ends(json, raw, ent, last)
    }
    private fun readManifest(d: Path): JsonObject? = runCatching { JsonParser.parseString(Files.readString(d.resolve("manifest.json"))).asJsonObject }.getOrNull()
}
class RecorderSession(val root: Path, @Volatile var metaBody: String = "", private val config: () -> RecConfig = { Rec.config }, private val notify: (String) -> Unit = ::chat) {
    val hex = RecorderFiles.newHexId(); val stamp: String = LocalDateTime.now().format(RecorderFiles.STAMP); val id = "${stamp}_$hex"
    val startNs = System.nanoTime(); val startMs = System.currentTimeMillis(); val startT = Rec.tick; val startN = Rec.serverTicks
    @Volatile var dir: Path = root.resolve(RecorderFiles.pendingName(id)); private set
    @Volatile var label: String? = null; private set; @Volatile private var finalName: String? = null
    @Volatile var running = true; private set; @Volatile var stoppedReason: String? = null; private set
    @Volatile private var abandoned = false; val isAbandoned: Boolean get() = abandoned
    private sealed class Job(val seq: Long, val est: Int, val typeTag: String, val ms: Long, val t: Int, val n: Int) {
        class Line(seq: Long, est: Int, tag: String, ms: Long, t: Int, n: Int, val kf: Long, val text: String?, val build: (() -> String)?) : Job(seq, est, tag, ms, t, n)
        class Raw(seq: Long, ms: Long, t: Int, n: Int, val dirb: Int, val phase: Int, val bytes: ByteArray?, val withheld: Boolean, val len: Int) : Job(seq, bytes?.size ?: 0, "raw", ms, t, n)
        class Idx(seq: Long, ms: Long, t: Int, n: Int, val file: String, val text: String) : Job(seq, text.length, "index", ms, t, n)
        object Wake : Job(-1, 0, "", 0, 0, 0)
    }
    private sealed class IoOp(val bytes: Long) {
        class Member(val part: Int, val json: ByteArray, val raw: ByteArray?, val ent: ByteArray?, val idx: String, val index: Map<String, String>, val lastSeq: Long, val jsonOff: Long, val rawOff: Long, val entOff: Long) : IoOp(json.size.toLong() + (raw?.size ?: 0) + (ent?.size ?: 0))
        class EntTail(val part: Int, val bytes2: ByteArray, val off: Long) : IoOp(bytes2.size.toLong())
        class ClosePart(val part: Int) : IoOp(0); class Confirm(val finalName: String) : IoOp(0)
        class Manifest(val text: String, val final: Boolean) : IoOp(text.length.toLong()); object Finish : IoOp(0)
    }
    private class Gap(val why: String) { var lines = 0L; var seqA = Long.MAX_VALUE; var seqB = Long.MIN_VALUE; var msA = Long.MAX_VALUE; var msB = Long.MIN_VALUE; val types = HashMap<String, Long>() }
    private val queue = LinkedBlockingQueue<Job>(); private val pendingBytes = AtomicLong(); private val inFlight = AtomicInteger(); @Volatile private var finalized = false
    private val queueCap = queueCapFor(Runtime.getRuntime().maxMemory()); private val ioCap = ioCapFor(Runtime.getRuntime().maxMemory())
    private val gapLock = Any(); private val gaps = HashMap<String, Gap>(); private val gapTotal = AtomicLong(); private val gapHistory = GapHistory()
    private var lastGapFlushMs = 0L; @Volatile private var gapWarned = false; @Volatile private var resyncDue = false
    private val marks = ConcurrentLinkedQueue<String>(); private val closing = AtomicBoolean()
    private var part = 0; val currentPart: Int get() = part; private var partOpenMs = 0L; private var partRaw = 0L; private var prevPart: String? = null
    private var jsonOff = 0L; private var rawOff = 0L; private var entOff = 0L
    private val memberBuf = ByteArrayOutputStream(1 shl 21); private val rawBuf = ByteArrayOutputStream(1 shl 16); private val entBuf = ByteArrayOutputStream(1 shl 16)
    private val indexBufs = LinkedHashMap<String, StringBuilder>(); private var mLines = 0; private var mEntLines = 0; private var mStartMs = 0L; private var mKf = -1L
    private var mSeqA = Long.MAX_VALUE; private var mSeqB = Long.MIN_VALUE; private var mTA = Int.MAX_VALUE; private var mTB = Int.MIN_VALUE
    private var mNA = Int.MAX_VALUE; private var mNB = Int.MIN_VALUE; private var mMsA = Long.MAX_VALUE; private var mMsB = Long.MIN_VALUE
    private val mTypes = HashMap<String, Int>(); private var xzSink: ByteArrayOutputStream? = null; private var xz: XZOutputStream? = null
    private val counts = HashMap<String, Long>(); private val errors = HashMap<String, Long>(); private val partsDone = ArrayList<String>()
    private var lines = 0L; private var rawTotal = 0L; private var gzTotal = 0L; private var serNs = 0L; private var gzNs = 0L
    private var lastLagMs = 0L; private var lastTelemetryMs = 0L; private var lastTelemetryLines = 0L; private var lastManifestMs = 0L
    private var partSeqA = -1L; private var partTA = 0; private var partNA = 0; private var partMsA = 0L
    private var partSeqMin = Long.MAX_VALUE; private var partSeqMax = Long.MIN_VALUE; private var partLines = 0L; private var partGz = 0L; private var partRawGz = 0L
    private val ioQueue = LinkedBlockingQueue<IoOp>(); private val ioBytes = AtomicLong(); private var lock: RecorderFiles.DirLock? = null
    private var ioPartClosed = false; @Volatile private var ioFailed: String? = null; @Volatile private var guardStop: String? = null
    private val folderChecking = AtomicBoolean(); @Volatile private var freeDisk = -1L; @Volatile private var ioNs = 0L
    @Volatile private var lastGoodSeq = -1L; @Volatile private var anyCloseFailed = false
    private val channels = HashMap<String, FileChannel>(); private val indexOffsets = HashMap<String, Long>()
    private var idxOff = 0L; private var ioPart = 1; private var ioJsonEnd = 0L; private var lastForceMs = 0L; private var lastGuardMs = 0L; private var lastSchema = -1
    private val writer = Thread(::writerLoop, "dc-recorder-writer").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = false }
    private val ioThread = Thread(::ioLoop, "dc-recorder-io").apply { priority = Thread.NORM_PRIORITY - 1; isDaemon = false }
    init { installHooks(); OPEN += this; ioThread.start(); writer.start() }
    private fun recordGap(job: Job, why: String) = recordGap(why, job.seq, job.seq, job.ms, job.ms, 1, mapOf(job.typeTag to 1L))
    private fun recordGap(why: String, seqA: Long, seqB: Long, msA: Long, msB: Long, lines: Long, types: Map<String, Long>) {
        if (finalized) return
        synchronized(gapLock) { gaps.getOrPut(why) { Gap(why) }.apply { this.lines += lines; this.seqA = minOf(this.seqA, seqA); this.seqB = maxOf(this.seqB, seqB); this.msA = minOf(this.msA, msA); this.msB = maxOf(this.msB, msB); types.forEach { (k, v) -> this.types.merge(k, v, Long::plus) } } }
        gapTotal.addAndGet(lines)
    }
    private fun offer(job: Job): Boolean {
        inFlight.incrementAndGet()
        try {
            if (!running) { recordGap(job, "after_close"); return false }; val cost = 64L + job.est
            if (pendingBytes.get() + cost > queueCap) { recordGap(job, "queue_full"); return false }
            pendingBytes.addAndGet(cost); queue.offer(job); return true
        } finally { inFlight.decrementAndGet() }
    }
    fun line(seq: Long, typeTag: String, ms: Long, text: String, kf: Long = -1, t: Int = Rec.tick, n: Int = Rec.serverTicks) = offer(Job.Line(seq, text.length, typeTag, ms, t, n, kf, text, null))
    fun lazyLine(seq: Long, est: Int, typeTag: String, ms: Long, build: () -> String) = offer(Job.Line(seq, est, typeTag, ms, Rec.tick, Rec.serverTicks, -1, null, build))
    fun raw(seq: Long, dir: Int, phase: Int, bytes: ByteArray?, withheld: Boolean, originalLen: Int = bytes?.size ?: 0) = offer(Job.Raw(seq, System.currentTimeMillis(), Rec.tick, Rec.serverTicks, dir, phase, if (withheld) null else bytes, withheld, originalLen))
    fun index(seq: Long, file: String, text: String) = offer(Job.Idx(seq, System.currentTimeMillis(), Rec.tick, Rec.serverTicks, file, text))
    fun addMark(seq: Long, ms: Long, note: String?) { marks += "{\"seq\":$seq,\"ms\":$ms,\"t\":${Rec.tick},\"note\":${RecorderFiles.q(note)}}" }
    fun envelope(kind: String, seq: Long, ms: Long = System.currentTimeMillis()) = RecorderFiles.envelope(kind, seq, Rec.tick, Rec.serverTicks, ms, System.nanoTime() - startNs)
    fun confirm(label: String) { if (this.label != null || abandoned) return; val name = RecorderFiles.finalName(stamp, label, hex); finalName = name; this.label = RecorderFiles.sanitizeLabel(label); io(IoOp.Confirm(name)) }
    fun abandon() { abandoned = true; running = false; queue.offer(Job.Wake) }
    fun close() { if (!running && closing.get()) return; running = false; queue.offer(Job.Wake); if (closing.compareAndSet(false, true)) Thread({ runCatching { writer.join(); ioThread.join() } }, "dc-recorder-close").apply { isDaemon = false; start() } }
    fun closeAndWait(ms: Long): Boolean { close(); val d = System.currentTimeMillis() + ms; runCatching { writer.join(maxOf(1, d - System.currentTimeMillis())) }; runCatching { ioThread.join(maxOf(1, d - System.currentTimeMillis())) }; return !writer.isAlive && !ioThread.isAlive }
    private fun ioAccepting() = ioFailed == null && ioThread.isAlive
    private fun io(op: IoOp): Boolean { if (!ioThread.isAlive || (ioFailed != null && (op is IoOp.Member || op is IoOp.EntTail))) return false; ioBytes.addAndGet(op.bytes); ioQueue.offer(op); return true }
    private fun waitInFlight() { val d = System.nanoTime() + 50_000_000L; while (inFlight.get() > 0 && System.nanoTime() < d) LockSupport.parkNanos(100_000) }
    private fun writerLoop() {
        try {
            while (true) {
                val job = queue.poll(200, TimeUnit.MILLISECONDS); if (abandoned) break
                if (job != null && job !== Job.Wake) { pendingBytes.addAndGet(-(64L + job.est)); handle(job) }
                val now = System.currentTimeMillis(); writeGaps(now, !running)
                if (resyncDue && running && pendingBytes.get() < queueCap / 4 && synchronized(gapLock) { gaps.values.none { it.why == "queue_full" } }) { resyncDue = false; if (Rec.session === this) { Rec.requestKeyframe("gap"); Rec.clearChanged() } }
                guardStop?.let { stopFromGuard(it) }
                if (!ioAccepting()) { ioFailed = ioFailed ?: "io thread stopped"; stoppedReason = stoppedReason ?: "io_error"; running = false; waitInFlight(); drainRemaining("io_error", write = false); break }
                if ((mLines + mEntLines > 0 && (memberBuf.size() >= MEMBER_RAW || now - mStartMs >= MEMBER_MS)) || (mLines == 0 && (rawBuf.size() > 0 || indexBufs.isNotEmpty()) && now - mStartMs >= MEMBER_MS)) closeMember()
                if (part > 0 && now - lastTelemetryMs >= TELEMETRY_MS) telemetry(now)
                if (part > 0 && now - lastManifestMs >= MANIFEST_MS) { lastManifestMs = now; io(IoOp.Manifest(manifest(false), false)) }
                if (!running && queue.isEmpty()) { waitInFlight(); if (queue.isEmpty()) break }
            }
            if (!abandoned) { drainRemaining("after_close", write = true); if (ioAccepting() && part > 0) { closeMember(); closePart() }; finalized = true; io(IoOp.Manifest(manifest(true), true)) }
        } catch (t: Throwable) {
            runCatching { memberBuf.reset(); rawBuf.reset(); entBuf.reset(); indexBufs.clear() }; runCatching { log.error("[dc] recorder writer stopped", t) }
            ioFailed = ioFailed ?: "writer: $t"; stoppedReason = stoppedReason ?: "writer_error"; running = false
            runCatching { waitInFlight(); drainRemaining("writer_error", write = false) }; finalized = true; runCatching { io(IoOp.Manifest(manifest(true), true)) }
            runCatching { notify("§cDungeon Recorder stopped: internal error (${t.javaClass.simpleName}). What was written so far is kept.") }
        } finally { io(IoOp.Finish); runCatching { xz?.close() } }
    }
    private fun handle(job: Job) {
        lastLagMs = System.currentTimeMillis() - job.ms
        if (job is Job.Raw) { if (part == 0) openPart(job.seq); touchMemberStart(); RecorderFiles.rawRecord(rawBuf, job.seq, job.dirb, job.phase, job.bytes, job.withheld, job.len); val sz = 13L + (job.bytes?.size ?: 0); rawTotal += sz; partRaw += sz; return }
        if (job is Job.Idx) { if (part == 0) openPart(job.seq); touchMemberStart(); indexBufs.getOrPut(job.file) { StringBuilder() }.append(job.text).append('\n'); return }
        job as Job.Line; val now = System.currentTimeMillis()
        if (part == 0 || now - partOpenMs >= PART_MS || partRaw >= PART_RAW) { if (part > 0) { closeMember(); closePart() }; openPart(job.seq) }
        val t0 = System.nanoTime(); var failed = false
        val text = job.text ?: try { job.build!!() } catch (t: Throwable) {
            if (t is OutOfMemoryError) throw t; failed = true; errors.merge(job.typeTag, 1L, Long::plus)
            "${RecorderFiles.envelope("error", job.seq, job.t, job.n, job.ms, System.nanoTime() - startNs)},\"p\":${RecorderFiles.q(job.typeTag)},\"err\":${RecorderFiles.q(t.toString())}}"
        }
        serNs += System.nanoTime() - t0; if (job.kf >= 0) mKf = job.kf
        append(text, if (failed) "error" else job.typeTag, job.seq, job.t, job.n, job.ms, !failed && job.typeTag == "ent" && config().compactEntities)
    }
    private fun touchMemberStart() { if (mLines + mEntLines == 0 && rawBuf.size() == 0 && indexBufs.isEmpty()) mStartMs = System.currentTimeMillis() }
    private fun append(text: String, type: String, seq: Long, t: Int, n: Int, ms: Long, toEnt: Boolean = false) {
        touchMemberStart(); val bytes = text.toByteArray(Charsets.UTF_8)
        (if (toEnt) entBuf else memberBuf).apply { write(bytes); write('\n'.code) }; if (toEnt) mEntLines++ else mLines++
        lines++; partLines++; partRaw += bytes.size + 1; rawTotal += bytes.size + 1; counts.merge(type, 1L, Long::plus); mTypes.merge(type, 1, Int::plus)
        mSeqA = minOf(mSeqA, seq); mSeqB = maxOf(mSeqB, seq); partSeqMin = minOf(partSeqMin, seq); partSeqMax = maxOf(partSeqMax, seq)
        mTA = minOf(mTA, t); mTB = maxOf(mTB, t); mNA = minOf(mNA, n); mNB = maxOf(mNB, n); mMsA = minOf(mMsA, ms); mMsB = maxOf(mMsB, ms)
    }
    private fun selfLine(kind: String, body: String) { val seq = Rec.nextSeq(); val ms = System.currentTimeMillis(); append(envelope(kind, seq, ms) + if (body.isEmpty()) "}" else ",$body}", kind, seq, Rec.tick, Rec.serverTicks, ms) }
    private fun openPart(firstSeq: Long) {
        part++; partOpenMs = System.currentTimeMillis(); partRaw = 0; jsonOff = 0; rawOff = 0; entOff = 0
        partSeqA = firstSeq; partTA = Rec.tick; partNA = Rec.serverTicks; partMsA = partOpenMs; partSeqMin = Long.MAX_VALUE; partSeqMax = Long.MIN_VALUE; partLines = 0; partGz = 0; partRawGz = 0
        val name = RecorderFiles.partName(part, "jsonl.gz")
        val j = J(256).s("format", RecorderFiles.FORMAT).s("rec", id).n("part", part).n("firstSeq", firstSeq).s("prevPart", prevPart).s("tz", ZoneId.systemDefault().id).n("startMs", startMs).n("startNs", startNs).n("startT", startT).n("startN", startN)
        metaBody.trim().takeIf { it.isNotEmpty() }?.let { j.sb.append(',').append(RecorderFiles.members(it)) }
        selfLine("meta", j.toString()); prevPart = name; if (Rec.session === this) { Rec.requestKeyframe("part"); Rec.clearChanged() }
    }
    private fun closeMember() {
        if (mLines + mEntLines == 0 && rawBuf.size() == 0 && indexBufs.isEmpty()) return
        val g0 = System.nanoTime(); val json = if (mLines > 0) gzip(memberBuf) else ByteArray(0); val raw = if (rawBuf.size() > 0) gzip(rawBuf) else null; var ent: ByteArray? = null
        if (mEntLines > 0) { if (xz == null) { xzSink = ByteArrayOutputStream(1 shl 16); xz = XZOutputStream(xzSink, LZMA2Options(1)) }; entBuf.writeTo(xz!!); xz!!.endBlock(); ent = xzSink!!.toByteArray(); xzSink!!.reset() }
        gzNs += System.nanoTime() - g0
        val idx = J(256).n("off", jsonOff).n("len", json.size).n("raw", memberBuf.size()).n("lines", mLines).apply {
            if (mSeqA != Long.MAX_VALUE) { raw("seq", "[$mSeqA,$mSeqB]"); raw("t", "[$mTA,$mTB]"); raw("n", "[$mNA,$mNB]"); raw("ms", "[$mMsA,$mMsB]") }
            n("kf", if (mKf >= 0) mKf else null); if (raw != null) n("rawOff", rawOff).n("rawLen", raw.size).n("rawRaw", rawBuf.size()); if (ent != null) raw("ent", "[$entOff,${ent.size},$mEntLines]")
            obj("types") { mTypes.forEach { (k, v) -> n(k, v) } }
        }
        val index = indexBufs.mapValues { it.value.toString() }; while (ioBytes.get() > ioCap && ioAccepting()) Thread.sleep(5)
        if (!io(IoOp.Member(part, json, raw, ent, "{${idx}}", index, mSeqB, jsonOff, rawOff, entOff)) && mSeqA != Long.MAX_VALUE) recordGap("io_error", mSeqA, mSeqB, mMsA, mMsB, (mLines + mEntLines).toLong(), mTypes.mapValues { it.value.toLong() })
        jsonOff += json.size; rawOff += raw?.size ?: 0; entOff += ent?.size ?: 0; gzTotal += json.size + (raw?.size ?: 0) + (ent?.size ?: 0); partGz += json.size; partRawGz += raw?.size ?: 0
        memberBuf.reset(); rawBuf.reset(); entBuf.reset(); indexBufs.clear(); mLines = 0; mEntLines = 0; mKf = -1; mTypes.clear()
        mSeqA = Long.MAX_VALUE; mSeqB = Long.MIN_VALUE; mTA = Int.MAX_VALUE; mTB = Int.MIN_VALUE; mNA = Int.MAX_VALUE; mNB = Int.MIN_VALUE; mMsA = Long.MAX_VALUE; mMsB = Long.MIN_VALUE
    }
    private fun closePart() {
        xz?.let { x -> runCatching { x.finish() }; xzSink!!.toByteArray().takeIf { it.isNotEmpty() }?.let { io(IoOp.EntTail(part, it, entOff)); entOff += it.size } }; xz = null; xzSink = null
        val seqA = if (partSeqMin != Long.MAX_VALUE) partSeqMin else partSeqA; val seqB = if (partSeqMax != Long.MIN_VALUE) partSeqMax else partSeqA
        partsDone += "{\"name\":${RecorderFiles.q(RecorderFiles.partName(part, "jsonl.gz"))},\"seq\":[$seqA,$seqB],\"t\":[$partTA,${Rec.tick}],\"n\":[$partNA,${Rec.serverTicks}],\"ms\":[$partMsA,${System.currentTimeMillis()}],\"bytes\":$partGz,\"rawBytes\":$partRawGz,\"lines\":$partLines}"
        io(IoOp.ClosePart(part))
    }
    private fun gzip(b: ByteArrayOutputStream): ByteArray = ByteArrayOutputStream(b.size() / 4 + 64).also { out -> Gz6(out).use { b.writeTo(it) } }.toByteArray()
    private class Gz6(out: OutputStream) : GZIPOutputStream(out, 1 shl 16, false) { init { def.setLevel(6) } }
    private fun writeGaps(now: Long, force: Boolean = true) {
        if (!force && now - lastGapFlushMs < GAP_FLUSH_MS) return; lastGapFlushMs = now
        val pending = synchronized(gapLock) { if (gaps.isEmpty()) return; gaps.values.toList().also { gaps.clear() } }
        if (part == 0 && running) openPart(Rec.nextSeqPeek())
        for (g in pending) { gapHistory.add(g.why, g.seqA, g.seqB, g.msA, g.msB, g.lines, g.types); if (part > 0) selfLine("gap", J(128).raw("range", "[${g.seqA},${g.seqB}]").n("lines", g.lines).raw("msRange", "[${g.msA},${g.msB}]").s("why", g.why).obj("types") { g.types.forEach { (k, v) -> n(k, v) } }.toString()) }
        val overloaded = pending.any { it.why == "queue_full" }; if (overloaded) resyncDue = true
        if (!gapWarned && overloaded) { gapWarned = true; notify("§cDungeon Recorder: the recorder fell behind and skipped some lines (written as a gap in the file).") }
    }
    private fun telemetry(now: Long) {
        val dt = (now - lastTelemetryMs).coerceAtLeast(1); val perS = if (lastTelemetryMs == 0L) 0 else (lines - lastTelemetryLines) * 1000 / dt; lastTelemetryMs = now; lastTelemetryLines = lines
        selfLine("rec", J(192).n("q", queue.size).n("qBytes", pendingBytes.get()).n("lagMs", lastLagMs).n("lines", lines).n("rawBytes", rawTotal).n("gzBytes", gzTotal).n("serNs", serNs).n("gzNs", gzNs).n("ioNs", ioNs).n("ioQueueBytes", ioBytes.get()).n("freeDisk", freeDisk).n("linesPerS", perS).toString())
    }
    private fun stopFromGuard(why: String) {
        guardStop = null; if (stoppedReason != null) return; stoppedReason = why.substringBefore(':'); running = false; selfLine("stopped", why.substringAfter(':')); drainRemaining("stopped", write = true)
        notify("§cDungeon Recorder stopped: ${if (stoppedReason == "folder_cap") "the recordings folder reached its size limit" else "the disk is almost full"}.")
    }
    private fun drainRemaining(why: String, write: Boolean) {
        while (true) { val j = queue.poll() ?: break; if (j === Job.Wake) continue; pendingBytes.addAndGet(-(64L + j.est)); recordGap(j, why) }
        if (write) writeGaps(System.currentTimeMillis()) else synchronized(gapLock) { gaps.values.toList().also { gaps.clear() } }.forEach { g -> gapHistory.add(g.why, g.seqA, g.seqB, g.msA, g.msB, g.lines, g.types) }
    }
    private fun manifest(final: Boolean): String = GSON.toJson(JsonObject().apply {
        addProperty("format", RecorderFiles.FORMAT); addProperty("id", id)
        runCatching { metaBody.trim().takeIf { it.isNotEmpty() }?.let { JsonParser.parseString("{${RecorderFiles.members(it)}}").asJsonObject.entrySet().forEach { (k, v) -> add(k, v) } } }
        addProperty("label", label); addProperty("start", startMs); addProperty("startNs", startNs); addProperty("startT", startT); addProperty("startN", startN); if (final) addProperty("end", System.currentTimeMillis())
        add("parts", JsonArray().apply { partsDone.forEach { add(JsonParser.parseString(it)) } })
        if (!final && part > 0) add("openPart", JsonParser.parseString("{\"name\":${RecorderFiles.q(RecorderFiles.partName(part, "jsonl.gz"))},\"lines\":$partLines,\"bytes\":$jsonOff}"))
        add("counts", JsonObject().apply { counts.toSortedMap().forEach { (k, v) -> addProperty(k, v) } }); add("errors", JsonObject().apply { errors.toSortedMap().forEach { (k, v) -> addProperty(k, v) } })
        gapHistory.toJson(this); add("marks", JsonArray().apply { marks.forEach { add(JsonParser.parseString(it)) } }); addProperty("lines", lines); addProperty("gzBytes", gzTotal); addProperty("rawBytes", rawTotal)
    })
    private fun ioLoop() {
        var finished = false
        try {
            try { Files.createDirectories(dir); lock = RecorderFiles.lockDir(dir, create = true) } catch (e: Throwable) { fail(e, writeLine = false) }
            while (true) {
                val op = ioQueue.poll(1, TimeUnit.SECONDS); val now = System.currentTimeMillis()
                if (op != null) {
                    ioBytes.addAndGet(-op.bytes); if (op is IoOp.Finish) { finished = true; break }; if (abandoned) continue
                    if (ioFailed == null || op is IoOp.Manifest) { val t0 = System.nanoTime(); try { perform(op) } catch (e: Throwable) { if (op is IoOp.Manifest) log.warn("[dc] recorder manifest", e) else fail(e, writeLine = op !is IoOp.ClosePart) }; ioNs += System.nanoTime() - t0 }
                }
                if (abandoned) continue; if (now - lastForceMs >= FORCE_MS) { lastForceMs = now; channels.values.forEach { runCatching { it.force(false) } } }
                if (now - lastGuardMs >= GUARD_MS && running) { lastGuardMs = now; runCatching { diskGuard() } }
            }
        } catch (t: Throwable) { log.error("[dc] recorder io stopped", t); if (ioFailed == null) runCatching { fail(t, writeLine = false) } }
        finally {
            closeChannels()
            if (abandoned) { runCatching { lock?.release() }; lock = null; runCatching { RecorderFiles.deleteRecursively(dir) } }
            else { if (finished && finalName != null && dir.fileName.toString().startsWith(".")) runCatching { renameTo(finalName!!, 1) }; runCatching { lock?.release(delete = true) }; lock = null }
            OPEN.remove(this); if (!abandoned) runCatching { summary() }
        }
    }
    private fun renameTo(name: String, attempts: Int): Boolean {
        val target = dir.resolveSibling(name); runCatching { lock?.release() }; lock = null; var moved = false
        for (attempt in 0 until attempts) { try { try { Files.move(dir, target, StandardCopyOption.ATOMIC_MOVE) } catch (_: AtomicMoveNotSupportedException) { Files.move(dir, target) }; moved = true; break } catch (_: IOException) { if (attempt + 1 < attempts) Thread.sleep(minOf(5000L, 100L shl minOf(attempt, 6))) } }
        if (moved) dir = target; lock = runCatching { RecorderFiles.lockDir(dir, create = true) }.getOrNull(); return moved
    }
    private fun perform(op: IoOp) {
        when (op) {
            is IoOp.Member -> {
                val p = RecorderFiles.partName(op.part, ""); if (op.json.isNotEmpty()) writeAt("${p}jsonl.gz.part", op.json, op.jsonOff)
                op.raw?.let { writeAt("${p}raw.gz.part", it, op.rawOff) }; op.ent?.let { writeAt("${p}ent.xz.part", it, op.entOff) }
                for ((file, text) in op.index) { val name = "$file.jsonl"; val bytes = text.toByteArray(Charsets.UTF_8); val off = indexOffsets.getOrPut(name) { runCatching { Files.size(dir.resolve(name)) }.getOrDefault(0L) }; writeAt(name, bytes, off); indexOffsets[name] = off + bytes.size }
                val idx = "${op.idx}\n".toByteArray(Charsets.UTF_8); writeAt("${p}idx.jsonl", idx, idxOff); idxOff += idx.size
                ioPart = op.part; ioPartClosed = false; ioJsonEnd = op.jsonOff + op.json.size; lastGoodSeq = maxOf(lastGoodSeq, op.lastSeq)
            }
            is IoOp.EntTail -> writeAt("${RecorderFiles.partName(op.part, "")}ent.xz.part", op.bytes2, op.off)
            is IoOp.ClosePart -> {
                val p = RecorderFiles.partName(op.part, ""); idxOff = 0; ioJsonEnd = 0; ioPartClosed = true
                for (ext in listOf("jsonl.gz", "raw.gz", "ent.xz", "idx.jsonl")) {
                    val name = if (ext == "idx.jsonl") "$p$ext" else "$p$ext.part"
                    channels.remove(name)?.let { ch -> try { ch.force(true); ch.close() } catch (e: IOException) { anyCloseFailed = true; runCatching { ch.close() }; throw e } }
                    val path = dir.resolve(name); if (name.endsWith(".part") && Files.exists(path)) Files.move(path, dir.resolve(name.removeSuffix(".part")))
                }
            }
            is IoOp.Confirm -> { closeChannels(); runCatching { RecorderFiles.writeAtomically(dir.resolve("manifest.json"), "{\"format\":\"${RecorderFiles.FORMAT}\",\"id\":${RecorderFiles.q(id)},\"label\":${RecorderFiles.q(label)},\"confirmed\":true,\"finalName\":${RecorderFiles.q(op.finalName)},\"complete\":false}") }; if (!renameTo(op.finalName, 20)) log.warn("[dc] recorder could not rename $dir to ${op.finalName}; recovery will on next start"); lastSchema = -1 }
            is IoOp.Manifest -> {
                val m = JsonParser.parseString(op.text).asJsonObject; m.addProperty("complete", op.final && ioFailed == null && !anyCloseFailed)
                if (ioFailed != null || stoppedReason != null || anyCloseFailed) { m.addProperty("stoppedReason", stoppedReason ?: if (ioFailed != null) "io_error" else null); ioFailed?.let { m.addProperty("ioError", it) } }
                m.addProperty("crashed", false); m.addProperty("closed", op.final); m.addProperty("lastGoodSeq", lastGoodSeq); finalName?.let { m.addProperty("confirmed", true); m.addProperty("finalName", it) }
                RecorderFiles.writeAtomically(dir.resolve("manifest.json"), GSON.toJson(m))
                if (lastSchema != RecorderFiles.schemaVersion()) { lastSchema = RecorderFiles.schemaVersion(); RecorderFiles.writeAtomically(dir.resolve("schema.json"), RecorderFiles.schemaJson()) }
            }
            IoOp.Finish -> {}
        }
    }
    private fun writeAt(name: String, bytes: ByteArray, pos: Long) {
        var delay = 100L; var waited = 0L
        while (true) {
            try {
                val ch = channels.getOrPut(name) { val path = dir.resolve(name); if (Files.exists(path)) FileChannel.open(path, StandardOpenOption.WRITE) else FileChannel.open(path, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE) }
                val buf = ByteBuffer.wrap(bytes); var p = pos; while (buf.hasRemaining()) p += ch.write(buf, p); return
            } catch (e: IOException) {
                channels.remove(name)?.let { runCatching { it.close() } }; val usable = runCatching { Files.getFileStore(dir).usableSpace }.getOrDefault(Long.MAX_VALUE)
                val transient = e is AccessDeniedException || (e is FileSystemException && (e.reason ?: "").contains("used by another process", true))
                if (usable < bytes.size + 1024 * 1024 || !transient || waited > 60_000) throw e; Thread.sleep(delay); waited += delay; delay = minOf(5000L, delay * 2)
            }
        }
    }
    private fun fail(e: Throwable, writeLine: Boolean = true) { if (ioFailed != null) return; log.error("[dc] recorder io error in $dir", e); ioFailed = e.toString(); stoppedReason = "io_error"; running = false; if (writeLine && !ioPartClosed) runCatching { stoppedLine(e) }; notify("§cDungeon Recorder stopped: could not write to disk (${e.javaClass.simpleName}). What was written so far is kept.") }
    private fun stoppedLine(e: Throwable) {
        if (!Files.isDirectory(dir)) return; val p = RecorderFiles.partName(ioPart, ""); val seq = Rec.nextSeq(); val ms = System.currentTimeMillis(); val t = Rec.tick; val n = Rec.serverTicks
        val lb = "${RecorderFiles.envelope("stopped", seq, t, n, ms, System.nanoTime() - startNs)},\"why\":\"io_error\",\"error\":${RecorderFiles.q(e.toString())}}\n".toByteArray(Charsets.UTF_8)
        val gz = ByteArrayOutputStream().also { out -> Gz6(out).use { it.write(lb) } }.toByteArray()
        val idx = "{\"off\":$ioJsonEnd,\"len\":${gz.size},\"raw\":${lb.size},\"lines\":1,\"seq\":[$seq,$seq],\"t\":[$t,$t],\"n\":[$n,$n],\"ms\":[$ms,$ms],\"kf\":null,\"types\":{\"stopped\":1}}\n"
        fun put(name: String, path: Path, bytes: ByteArray, at: Long) { val held = channels[name]; val ch = held ?: FileChannel.open(path, StandardOpenOption.CREATE, StandardOpenOption.WRITE); try { val b = ByteBuffer.wrap(bytes); var pos = at; while (b.hasRemaining()) pos += ch.write(b, pos); ch.force(true) } finally { if (held == null) runCatching { ch.close() } } }
        put("${p}jsonl.gz.part", dir.resolve("${p}jsonl.gz.part"), gz, ioJsonEnd); put("${p}idx.jsonl", dir.resolve("${p}idx.jsonl"), idx.toByteArray(Charsets.UTF_8), idxOff)
    }
    private fun diskGuard() {
        val c = config(); val free = Files.getFileStore(dir).usableSpace; freeDisk = free; val minFree = (c.minFreeGb * RecorderFiles.GIB).toLong()
        if (free < minFree) { guardStop = "disk_free_below:\"why\":\"disk_free_below\",\"freeBytes\":$free,\"limitBytes\":$minFree"; queue.offer(Job.Wake); return }
        if (c.maxFolderGb > 0 && folderChecking.compareAndSet(false, true)) FOLDER_GUARD.execute {
            try { if (running) runCatching { val cap = (c.maxFolderGb * RecorderFiles.GIB).toLong(); var size = RecorderFiles.folderSize(root); if (size > cap && c.deleteOldest) { RecorderFiles.deleteOldest(root, liveDirs() + dir, size - cap); size = RecorderFiles.folderSize(root) }; if (size > cap && running) { guardStop = "folder_cap:\"why\":\"folder_cap\",\"freeBytes\":$free,\"folderBytes\":$size,\"limitBytes\":$cap"; queue.offer(Job.Wake) } } } finally { folderChecking.set(false) }
        }
    }
    private fun closeChannels() { channels.values.forEach { runCatching { it.force(true) }; runCatching { it.close() } }; channels.clear(); indexOffsets.clear() }
    private fun summary() { if (label == null) return; val g = gapTotal.get(); notify("§7Dungeon Recorder saved §f${dir.fileName}§7: ${"%.1f".format(Locale.ROOT, gzTotal / 1048576.0)} MB, $lines lines" + (if (g > 0) ", §c$g lines skipped§7" else "") + (stoppedReason?.let { " §c(stopped: $it)" } ?: "") + ".") }
    companion object {
        private val log = LoggerFactory.getLogger("devgineerclient"); private val GSON = GsonBuilder().setPrettyPrinting().serializeNulls().create()
        const val QUEUE_BYTES = 512L * 1024 * 1024; const val IO_QUEUE_BYTES = 256L * 1024 * 1024
        fun queueCapFor(maxMemory: Long) = minOf(QUEUE_BYTES, maxMemory / 8); fun ioCapFor(maxMemory: Long) = minOf(IO_QUEUE_BYTES, maxMemory / 16)
        const val GAP_FLUSH_MS = 1000L; const val MEMBER_RAW = 1 shl 20; const val MEMBER_MS = 1000L; const val PART_MS = 60 * 60 * 1000L; const val PART_RAW = 2L * 1024 * 1024 * 1024
        const val TELEMETRY_MS = 10_000L; const val MANIFEST_MS = 10_000L; const val GUARD_MS = 10_000L; const val FORCE_MS = 30_000L
        private val OPEN: MutableSet<RecorderSession> = ConcurrentHashMap.newKeySet(); private val hooked = AtomicBoolean()
        private val FOLDER_GUARD = Executors.newSingleThreadExecutor { Thread(it, "dc-recorder-guard").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
        fun liveDirs(): Set<Path> = OPEN.mapTo(HashSet()) { it.dir }
        private fun installHooks() { if (hooked.compareAndSet(false, true)) runCatching { Runtime.getRuntime().addShutdownHook(Thread({ shutdownAll(2500) }, "dc-recorder-shutdown")) } }
        fun shutdownAll(ms: Long) { val d = System.currentTimeMillis() + ms; val s = OPEN.toList(); s.forEach { runCatching { it.close() } }; s.forEach { runCatching { it.closeAndWait(maxOf(1, d - System.currentTimeMillis())) } } }
        private fun chat(text: String) { runCatching { com.devgineerclient.DevgineerClient.msg(text) } }
    }
}
internal class GapHistory {
    class Entry(val why: String, var seqA: Long, var seqB: Long, var msA: Long, var msB: Long, var lines: Long, val types: HashMap<String, Long>)
    class Overflow(var entries: Long = 0, var lines: Long = 0, var seqA: Long = Long.MAX_VALUE, var seqB: Long = Long.MIN_VALUE)
    val entries = ArrayDeque<Entry>(); val overflow = LinkedHashMap<String, Overflow>()
    fun add(why: String, seqA: Long, seqB: Long, msA: Long, msB: Long, lines: Long, types: Map<String, Long>) {
        val last = entries.lastOrNull()
        if (last != null && last.why == why && msA - last.msB <= MERGE_MS) { last.seqA = minOf(last.seqA, seqA); last.seqB = maxOf(last.seqB, seqB); last.msA = minOf(last.msA, msA); last.msB = maxOf(last.msB, msB); last.lines += lines; types.forEach { (k, v) -> last.types.merge(k, v, Long::plus) }; return }
        entries.addLast(Entry(why, seqA, seqB, msA, msB, lines, HashMap(types)))
        while (entries.size > CAP) { val o = entries.removeFirst(); overflow.getOrPut(o.why) { Overflow() }.apply { entries++; this.lines += o.lines; this.seqA = minOf(this.seqA, o.seqA); this.seqB = maxOf(this.seqB, o.seqB) } }
    }
    fun toJson(m: JsonObject) {
        m.add("gaps", JsonArray().apply { for (e in entries) add(JsonObject().apply { add("range", JsonArray().apply { add(e.seqA); add(e.seqB) }); addProperty("lines", e.lines); add("msRange", JsonArray().apply { add(e.msA); add(e.msB) }); addProperty("why", e.why); add("types", JsonObject().apply { e.types.toSortedMap().forEach { (k, v) -> addProperty(k, v) } }) }) })
        if (overflow.isNotEmpty()) m.add("gapsOverflow", JsonObject().apply { overflow.forEach { (why, f) -> add(why, JsonObject().apply { addProperty("entries", f.entries); addProperty("lines", f.lines); add("range", JsonArray().apply { add(f.seqA); add(f.seqB) }) }) } })
    }
    companion object { const val MERGE_MS = 2000L; const val CAP = 1000 }
}
