package com.devgineerclient.recorder

import com.google.gson.GsonBuilder
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.time.format.DateTimeFormatter
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.name

// Recorder on-disk side: names, line envelope, raw sidecar layout, schema.json, atomic writes, disk-guard sums, crash recovery. No MC/Odin deps -> headless unit tests.
object RecorderFiles {

    const val FORMAT = "recorder-2"
    const val GIB = 1024L * 1024 * 1024
    val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")

    // 6 hex: two recordings in same second never share dir
    fun newHexId(): String = HexFormat.of().formatHex(ByteArray(3).also { ThreadLocalRandom.current().nextBytes(it) })

    fun sanitizeLabel(s: String?): String = (s ?: "").replace(Regex("[^A-Za-z0-9]+"), "").take(40).ifEmpty { "rec" }

    fun pendingName(id: String) = ".pending-$id"
    fun finalName(stamp: String, label: String, hex: String) = "${stamp}_${sanitizeLabel(label)}_$hex"

    // zero-padded -> parts sort by name
    fun partName(part: Int, ext: String) = "part%04d.%s".format(part, ext)

    // line prefix, no closing brace: kind, global seq, client tick, server-ping count, wall ms, monotonic ns since session start
    fun envelope(kind: String, seq: Long, t: Int, n: Int, ms: Long, ns: Long): String =
        StringBuilder(64 + kind.length).append("{\"k\":").append(q(kind)).append(",\"seq\":").append(seq)
            .append(",\"t\":").append(t).append(",\"n\":").append(n).append(",\"ms\":").append(ms).append(",\"ns\":").append(ns).toString()

    fun q(s: String?): String = if (s == null) "null" else JsonPrimitive(s).toString()

    fun members(json: String): String {
        val t = json.trim()
        return if (t.startsWith("{") && t.endsWith("}")) t.substring(1, t.length - 1).trim() else t
    }

    // raw sidecar record: [u32 len][varint seq][u8 dir][u8 phase][u8 flags][bytes]; len = original len; flags bit0 = withheld -> payload omitted
    fun rawRecord(out: ByteArrayOutputStream, seq: Long, dir: Int, phase: Int, bytes: ByteArray?, withheld: Boolean, originalLen: Int = bytes?.size ?: 0) {
        val len = if (withheld) originalLen else (bytes?.size ?: 0)
        out.write(len ushr 24); out.write(len ushr 16); out.write(len ushr 8); out.write(len)
        varLong(out, seq)
        out.write(dir); out.write(phase); out.write(if (withheld) 1 else 0)
        if (!withheld && bytes != null) out.write(bytes, 0, bytes.size)
    }

    fun varLong(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while (v and 0x7FL.inv() != 0L) { out.write(((v and 0x7F) or 0x80).toInt()); v = v ushr 7 }
        out.write(v.toInt())
    }

    private val classes = ConcurrentHashMap<String, List<String>>()
    private val enums = ConcurrentHashMap<String, List<String>>()
    private val schemaVersion = AtomicInteger()

    // called on PacketJson's first reflection of a class: field names in written order
    fun noteClass(cls: Class<*>, fieldNames: List<String>) {
        if (classes.putIfAbsent(cls.name, fieldNames.toList()) == null) schemaVersion.incrementAndGet()
    }

    // ordinal order -> raw-data ordinals nameable
    fun noteEnum(cls: Class<*>) {
        val constants = runCatching { cls.enumConstants }.getOrNull() ?: return
        if (enums.putIfAbsent(cls.name, constants.map { (it as Enum<*>).name }) == null) schemaVersion.incrementAndGet()
    }

    fun schemaVersion() = schemaVersion.get()

    fun schemaJson(): String {
        val o = JsonObject()
        o.addProperty("format", FORMAT)
        o.add("classes", JsonObject().also { c -> classes.toSortedMap().forEach { (k, v) -> c.add(k, com.google.gson.JsonArray().also { a -> v.forEach(a::add) }) } })
        o.add("enums", JsonObject().also { c -> enums.toSortedMap().forEach { (k, v) -> c.add(k, com.google.gson.JsonArray().also { a -> v.forEach(a::add) }) } })
        return GsonBuilder().setPrettyPrinting().create().toJson(o)
    }

    // .tmp beside + move -> reader never sees half file
    fun writeAtomically(path: Path, text: String) {
        val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
        Files.write(tmp, text.toByteArray(Charsets.UTF_8))
        try {
            Files.move(tmp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } catch (_: Exception) {
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun deleteRecursively(p: Path) {
        if (!Files.exists(p)) return
        Files.walk(p).use { s -> s.sorted(Comparator.reverseOrder()).forEach { runCatching { Files.deleteIfExists(it) } } }
    }

    fun folderSize(p: Path): Long {
        if (!Files.isDirectory(p)) return 0
        var total = 0L
        Files.walk(p).use { s -> s.forEach { f -> if (Files.isRegularFile(f)) total += runCatching { Files.size(f) }.getOrDefault(0L) } }
        return total
    }

    val FINAL_NAME = Regex("""^\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}_[A-Za-z0-9]+_[0-9a-f]{6}$""")

    // deletable by folder cap: final-named, manifest closed|crashed, no live `.part`, lock free
    fun isFinishedRecording(d: Path): Boolean {
        if (!FINAL_NAME.matches(d.name)) return false
        val m = readManifest(d) ?: return false
        if (m.get("format")?.takeIf { it.isJsonPrimitive }?.asString != FORMAT) return false
        val closed = m.get("closed")?.takeIf { it.isJsonPrimitive }?.asBoolean == true || m.get("crashed")?.takeIf { it.isJsonPrimitive }?.asBoolean == true
        if (!closed) return false
        if (Files.list(d).use { s -> s.anyMatch { it.name.endsWith(".part") } }) return false
        return !lockedByOther(d)
    }

    // oldest first until bytesToFree; never unrelated/pending/keep (still writing). Returns bytes freed
    fun deleteOldest(root: Path, keep: Set<Path>, bytesToFree: Long): Long {
        if (!Files.isDirectory(root) || bytesToFree <= 0) return 0
        val keepAbs = keep.map { it.toAbsolutePath().normalize() }.toSet()
        val dirs = Files.list(root).use { s -> s.filter { Files.isDirectory(it) && !it.name.startsWith(".") && it.toAbsolutePath().normalize() !in keepAbs }.toList() }
            .sortedBy { it.name } // names start with the start time
        var freed = 0L
        for (d in dirs) {
            if (freed >= bytesToFree) break
            if (!runCatching { isFinishedRecording(d) }.getOrDefault(false)) continue
            val size = folderSize(d)
            deleteRecursively(d)
            freed += size
        }
        return freed
    }

    const val LOCK = ".lock"

    class DirLock(private val path: Path, private val ch: FileChannel, private val lock: FileLock) {
        fun release(delete: Boolean = false) {
            runCatching { lock.release() }
            runCatching { ch.close() }
            if (delete) runCatching { Files.deleteIfExists(path) }
        }
    }

    // Without [create], a directory with no lock file has no owner and gets an empty lock.
    fun lockDir(d: Path, create: Boolean): DirLock? {
        val p = d.resolve(LOCK)
        if (!create && !Files.exists(p)) return null
        val ch = try { FileChannel.open(p, StandardOpenOption.CREATE, StandardOpenOption.WRITE) } catch (_: IOException) { return null }
        val l = try { ch.tryLock() } catch (_: OverlappingFileLockException) { null } catch (_: IOException) { null }
        if (l == null) { runCatching { ch.close() }; return null }
        return DirLock(p, ch, l)
    }

    fun lockedByOther(d: Path): Boolean {
        if (!Files.exists(d.resolve(LOCK))) return false
        val l = lockDir(d, create = false) ?: return true
        l.release()
        return false
    }

    private fun lastWriteMs(d: Path): Long {
        var t = 0L
        Files.list(d).use { s -> s.forEach { f -> if (f.name == "manifest.json" || f.name.endsWith(".part")) t = maxOf(t, runCatching { Files.getLastModifiedTime(f).toMillis() }.getOrDefault(0L)) } }
        return t
    }

    // Startup, before any recording opens. Leftover `.part` cut to end of last member its index lists (listed member written whole before its index line), renamed final, manifest marked crashed w/ last on-disk seq.
    // pending dirs (unconfirmed) >1h deleted; pending w/ manifest confirmed (rename failed) renamed instead.
    fun recover(root: Path, idleMs: Long = RECOVER_IDLE_MS): List<String> {
        val report = ArrayList<String>()
        if (!Files.isDirectory(root)) return report
        val dirs = Files.list(root).use { s -> s.filter { Files.isDirectory(it) }.toList() }
        for (d0 in dirs) {
            // other instance (same game dir) may be writing: its IO thread holds lock + refreshes manifest every 10s (for FS w/o locks)
            val hasLock = Files.exists(d0.resolve(LOCK))
            val lock = if (hasLock) lockDir(d0, create = false) else null
            if (hasLock && lock == null) { report += "in use ${d0.name}"; continue }
            try {
                if (System.currentTimeMillis() - runCatching { lastWriteMs(d0) }.getOrDefault(0L) < idleMs) { report += "skipped recent ${d0.name}"; continue }
                var d = d0
                if (d.name.startsWith(".pending-")) {
                    val manifest = readManifest(d)
                    if (manifest?.get("confirmed")?.takeIf { it.isJsonPrimitive }?.asBoolean == true) {
                        val confirmedName = usableName(d, manifest)
                        val target = d.resolveSibling(confirmedName)
                        if (!Files.exists(target)) {
                            lock?.release(delete = true)
                            Files.move(d, target); d = target; report += "renamed ${d0.name} -> $confirmedName"
                        }
                    } else {
                        val age = System.currentTimeMillis() - Files.getLastModifiedTime(d).toMillis()
                        if (age > 60 * 60 * 1000L) { lock?.release(); deleteRecursively(d); report += "deleted stale ${d.name}" }
                        continue
                    }
                }
                recoverDir(d)?.let { report += it }
            } catch (t: Throwable) {
                report += "failed ${d0.name}: $t"
            } finally {
                lock?.release(delete = true)
            }
        }
        return report
    }

    // recovery skips recording whose manifest/part changed this recently
    const val RECOVER_IDLE_MS = 2 * 60 * 1000L

    // manifest finalName unless missing/unusable (empty, hidden, path, pending name) -> rebuilt from dir id + manifest label
    fun usableName(d: Path, manifest: JsonObject): String {
        val n = manifest.get("finalName")?.takeIf { it.isJsonPrimitive }?.asString
        if (n != null && n.isNotBlank() && !n.startsWith(".") && '/' !in n && '\\' !in n && n != d.name) return n
        val id = d.name.removePrefix(".pending-")
        val label = manifest.get("label")?.takeIf { it.isJsonPrimitive }?.asString
        return finalName(id.substringBeforeLast('_'), label ?: "rec", id.substringAfterLast('_'))
    }

    fun recoverDir(d: Path): String? {
        val parts = Files.list(d).use { s -> s.filter { it.name.endsWith(".part") }.toList() }
        val manifest = readManifest(d)
        val unclosed = manifest != null && manifest.get("complete")?.asBoolean == false && manifest.get("crashed")?.asBoolean != true &&
            manifest.get("closed")?.asBoolean != true
        if (parts.isEmpty() && !unclosed) return null
        var lostAfter = -1L
        for (p in parts) {
            val name = p.name.removeSuffix(".part")
            val partNo = Regex("""^part(\d+)\.""").find(name)?.groupValues?.get(1) ?: continue
            val idx = d.resolve("part$partNo.idx.jsonl")
            val ends = indexedEnds(idx)
            lostAfter = maxOf(lostAfter, ends.lastSeq)
            val end = when {
                name.endsWith(".jsonl.gz") -> ends.json
                name.endsWith(".raw.gz") -> ends.raw
                name.endsWith(".ent.xz") -> ends.ent
                else -> null
            }
            if (end != null) FileChannel.open(p, StandardOpenOption.WRITE).use { ch -> if (ch.size() > end) ch.truncate(end) }
            val target = p.resolveSibling(name)
            if (!Files.exists(target)) Files.move(p, target)
        }
        val m = manifest ?: JsonObject().also { it.addProperty("format", FORMAT); it.addProperty("id", d.name) }
        m.addProperty("complete", false)
        // disk-error stop != crash: files just never renamed
        if (m.get("stoppedReason")?.takeIf { it.isJsonPrimitive } == null) m.addProperty("crashed", true)
        if (lostAfter < 0) lostAfter = m.get("lastGoodSeq")?.takeIf { it.isJsonPrimitive }?.asLong ?: -1L
        m.addProperty("lostAfterSeq", lostAfter)
        writeAtomically(d.resolve("manifest.json"), GsonBuilder().setPrettyPrinting().create().toJson(m))
        return "recovered ${d.name} (${parts.size} unfinished files, lost after seq $lostAfter)"
    }

    class Ends(val json: Long, val raw: Long, val ent: Long, val lastSeq: Long)

    // end of last indexed member per stream; torn last index line ignored
    fun indexedEnds(idx: Path): Ends {
        var json = 0L; var raw = 0L; var ent = 0L; var last = -1L
        if (Files.exists(idx)) Files.readAllLines(idx).forEach { line ->
            val o = runCatching { JsonParser.parseString(line).asJsonObject }.getOrNull() ?: return@forEach
            json = maxOf(json, o["off"].asLong + o["len"].asLong)
            o["rawOff"]?.let { raw = maxOf(raw, it.asLong + o["rawLen"].asLong) }
            o["ent"]?.asJsonArray?.let { ent = maxOf(ent, it[0].asLong + it[1].asLong) }
            o["seq"]?.asJsonArray?.let { last = maxOf(last, it[1].asLong) }
        }
        return Ends(json, raw, ent, last)
    }

    private fun readManifest(d: Path): JsonObject? = runCatching {
        JsonParser.parseString(Files.readString(d.resolve("manifest.json"))).asJsonObject
    }.getOrNull()
}
