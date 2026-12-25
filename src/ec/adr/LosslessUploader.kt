package com.engineerclient.adr

import com.engineerclient.EngineerClient
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean

// Background uploader for lossless dungeon logs (.admp.xz + .manifest.json) to undonecoffee.com/lossless.
// Reuses ADR's install owner token (X-Run-Owner) and Mojang session auth (X-ADR-Auth). Runs strictly off the game thread.
object LosslessUploader {
    private const val RUNS_URL = "https://${ADR.SITE}/lossless/api/runs"
    private const val MAX_PACKED_BYTES = 4L shl 20
    private const val MIN_TICKS = 100
    private const val AUTO_DAYS = 3L
    private const val KEEP_DAYS = 30L
    private const val TMP_EXPIRE_MS = 24 * 3_600_000L
    private const val RATE_BACKOFF_MS = 15 * 60_000L
    private const val MAX_DIR_BYTES = 2L shl 30
    private const val HAVE_BATCH = 200
    private val RETRY_MS = longArrayOf(60_000L, 5 * 60_000L)

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    @Volatile private var sessionBlocked = false
    @Volatile private var backoffUntil = 0L
    private val catchUpStarted = AtomicBoolean(false)
    private val upkeepStarted = AtomicBoolean(false)
    @Volatile private var upkeep: Thread? = null

    private enum class Result { DONE, FAILED, RETRY }

    private fun manifestPathFor(xzPath: Path): Path {
        val name = xzPath.fileName.toString()
        val base = name.removeSuffix(".admp.xz")
        return xzPath.resolveSibling("$base.manifest.json")
    }

    fun uploadAsync(xzPath: Path) {
        if (!xzPath.fileName.toString().endsWith(".admp.xz")) return
        if (sessionBlocked || System.currentTimeMillis() < backoffUntil) return
        Thread.ofPlatform().name("ec-lossless-upload").daemon(true).priority(Thread.MIN_PRIORITY).start {
            for (wait in RETRY_MS) {
                if (uploadOne(xzPath, quiet = false) != Result.RETRY) return@start
                Thread.sleep(wait)
                if (!ADR.enabled || !ADR.sendLosslessLogs || sessionBlocked) return@start
            }
            uploadOne(xzPath, quiet = false)
        }
    }

    // Once a launch: save what the last game left behind (Log.salvage), then age and size pruning.
    fun scheduleUpkeep(dir: Path) {
        if (!upkeepStarted.compareAndSet(false, true)) return
        if (!Files.isDirectory(dir)) return
        val launched = System.currentTimeMillis()
        upkeep = Thread.ofPlatform().name("ec-lossless-upkeep").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                val saved = adm.line.Log.salvage(dir, launched).size
                if (saved > 0) EngineerClient.logger.info("[ec] lossless: saved $saved log(s) the last game left unfinished")
                val deleted = pruneOldLogs(dir)
                if (deleted > 0) EngineerClient.logger.info("[ec] lossless: pruned $deleted old file(s)")
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] lossless upkeep failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun runKey(name: String): String? = when {
        name.endsWith(".admp.xz") -> name.removeSuffix(".admp.xz")
        name.endsWith(".admlog") -> name.removeSuffix(".admlog")
        name.endsWith(".manifest.json") -> name.removeSuffix(".manifest.json")
        else -> null
    }

    // Older than KEEP_DAYS goes; then whole runs, oldest first, until the folder is under maxBytes. Live .part files stay.
    internal fun pruneOldLogs(dir: Path, nowMs: Long = System.currentTimeMillis(), maxBytes: Long = MAX_DIR_BYTES): Int {
        if (!Files.isDirectory(dir)) return 0
        val logCutoff = nowMs - KEEP_DAYS * 86_400_000L
        val tmpCutoff = nowMs - TMP_EXPIRE_MS
        val entries = Files.list(dir).use { it.toList() }
        var deleted = 0
        class Run(var mtime: Long = Long.MAX_VALUE, var bytes: Long = 0L, val files: MutableList<Path> = ArrayList())
        val runs = HashMap<String, Run>()
        for (p in entries) {
            if (!Files.isRegularFile(p)) continue
            val name = p.fileName.toString()
            val mtime = runCatching { Files.getLastModifiedTime(p).toMillis() }.getOrNull() ?: continue
            val key = runKey(name)
            val cutoff = when {
                key != null -> logCutoff
                name.endsWith(".admp.xz.tmp") || name.endsWith(".manifest.json.tmp") -> tmpCutoff
                else -> continue
            }
            if (mtime < cutoff) {
                if (runCatching { Files.deleteIfExists(p) }.getOrDefault(false)) deleted++
                continue
            }
            if (key == null) continue
            val r = runs.getOrPut(key) { Run() }
            r.mtime = minOf(r.mtime, mtime)
            r.bytes += runCatching { Files.size(p) }.getOrDefault(0L)
            r.files.add(p)
        }
        var total = runs.values.sumOf { it.bytes }
        if (total <= maxBytes) return deleted
        for (r in runs.values.sortedBy { it.mtime }) {
            if (total <= maxBytes) break
            for (p in r.files) if (runCatching { Files.deleteIfExists(p) }.getOrDefault(false)) deleted++
            total -= r.bytes
        }
        return deleted
    }

    // A run recorded on another account isn't this account's to sign: the recorder is always in its own party list.
    internal fun playedBy(manifest: JsonObject, name: String): Boolean =
        manifest["party_roster"]?.takeIf { it.isJsonArray }?.asJsonArray?.any {
            it.isJsonObject && it.asJsonObject["username"]?.asString.equals(name, ignoreCase = true)
        } == true

    fun scheduleCatchUp(dir: Path) {
        if (sessionBlocked || !catchUpStarted.compareAndSet(false, true)) return
        Thread.ofPlatform().name("ec-lossless-catchup").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                Thread.sleep(45_000L)
                upkeep?.join()
                if (!ADR.enabled || !ADR.sendLosslessLogs || sessionBlocked) return@start
                if (!Files.isDirectory(dir)) return@start
                val self = runCatching { EngineerClient.mc.user.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@start
                val since = System.currentTimeMillis() - AUTO_DAYS * 86_400_000L
                val candidates = Files.list(dir).use { s ->
                    s.filter {
                        it.fileName.toString().endsWith(".admp.xz") &&
                            runCatching { Files.getLastModifiedTime(it).toMillis() > since }.getOrDefault(false)
                    }.sorted().toList()
                }
                if (candidates.isEmpty()) return@start

                val byHash = LinkedHashMap<String, Path>()
                for (xz in candidates) {
                    val mPath = manifestPathFor(xz)
                    if (!Files.isRegularFile(mPath)) continue
                    val size = runCatching { Files.size(xz) }.getOrDefault(0L)
                    if (size !in 32L..MAX_PACKED_BYTES) continue
                    val obj = runCatching { JsonParser.parseString(Files.readString(mPath)).asJsonObject }.getOrNull() ?: continue
                    val ticks = obj["client_ticks"]?.asInt ?: 0
                    val rawSha = obj["raw_sha256"]?.asString ?: continue
                    if (ticks >= MIN_TICKS && rawSha.length == 64 && playedBy(obj, self)) {
                        byHash.putIfAbsent(rawSha, xz)
                    }
                }
                if (byHash.isEmpty()) return@start

                val onSite = HashSet<String>()
                for (batch in byHash.keys.chunked(HAVE_BATCH)) {
                    val ask = JsonArray().apply { batch.forEach(::add) }
                    val haveRes = http.send(
                        HttpRequest.newBuilder(URI.create("$RUNS_URL/have"))
                            .header("Content-Type", "application/json")
                            .timeout(Duration.ofSeconds(30))
                            .POST(HttpRequest.BodyPublishers.ofString(ask.toString()))
                            .build(),
                        HttpResponse.BodyHandlers.ofString(),
                    )
                    if (haveRes.statusCode() != 200) return@start
                    JsonParser.parseString(haveRes.body()).asJsonArray.mapTo(onSite) { it.asString }
                }
                val missing = byHash.entries.filter { it.key !in onSite }.map { it.value }
                if (missing.isEmpty()) return@start

                var uploaded = 0
                for (xz in missing) {
                    if (sessionBlocked || System.currentTimeMillis() < backoffUntil) break
                    if (uploadOne(xz, quiet = true) == Result.DONE) uploaded++
                }
                if (uploaded > 0) {
                    EngineerClient.logger.info("[ec] lossless catch-up: uploaded $uploaded/${missing.size} missing run(s)")
                }
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] lossless catch-up failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun uploadOne(xzPath: Path, quiet: Boolean): Result {
        return try {
            if (!Files.isRegularFile(xzPath)) return Result.FAILED
            val mPath = manifestPathFor(xzPath)
            if (!Files.isRegularFile(mPath)) return Result.FAILED
            val size = Files.size(xzPath)
            if (size !in 32L..MAX_PACKED_BYTES) {
                if (!quiet) EngineerClient.logger.warn("[ec] lossless upload skipped (${xzPath.fileName}): size $size out of range")
                return Result.FAILED
            }
            val manifestStr = Files.readString(mPath, StandardCharsets.UTF_8)
            val mObj = JsonParser.parseString(manifestStr).asJsonObject
            val ticks = mObj["client_ticks"]?.asInt ?: 0
            if (ticks < MIN_TICKS) return Result.FAILED

            val selfName = runCatching { EngineerClient.mc.user.name }.getOrNull()?.takeIf { it.isNotBlank() } ?: ""
            val auth = selfName.takeIf { it.isNotBlank() }?.let(ADRAuth::headerFor)
            if (auth == null) {
                if (!quiet) EngineerClient.logger.warn("[ec] lossless upload skipped (${xzPath.fileName}): Mojang auth token (X-ADR-Auth) unavailable")
                return Result.RETRY
            }
            val manifestB64 = Base64.getEncoder().encodeToString(mObj.toString().toByteArray(StandardCharsets.UTF_8))

            val req = HttpRequest.newBuilder(URI.create(RUNS_URL))
                .header("Content-Type", "application/octet-stream")
                .header("X-Lossless-Manifest", manifestB64)
                .header("X-Run-Owner", ADR.token())
                .header("X-ADR-Auth", auth)
                .apply {
                    if (selfName.isNotBlank()) header("X-Lossless-Self", selfName)
                }
                .timeout(Duration.ofMinutes(2))
                .POST(HttpRequest.BodyPublishers.ofFile(xzPath))
                .build()

            val res = http.send(req, HttpResponse.BodyHandlers.ofString())
            when (res.statusCode()) {
                200 -> {
                    val body = runCatching { JsonParser.parseString(res.body()).asJsonObject }.getOrNull()
                    val id = body?.get("id")?.asString ?: "?"
                    val verified = body?.get("verified")?.asBoolean ?: false
                    EngineerClient.logger.info("[ec] lossless: uploaded ${xzPath.fileName} -> https://${ADR.SITE}/lossless?run=$id (verified=$verified)")
                    Result.DONE
                }
                409 -> {
                    if (!quiet) EngineerClient.logger.info("[ec] lossless: ${xzPath.fileName} already uploaded (409)")
                    Result.FAILED
                }
                403 -> {
                    sessionBlocked = true
                    EngineerClient.logger.warn("[ec] lossless upload refused (403): ${res.body().trim().take(120)}")
                    Result.FAILED
                }
                429 -> {
                    backoffUntil = System.currentTimeMillis() + RATE_BACKOFF_MS
                    EngineerClient.logger.warn("[ec] lossless upload rate-limited (429): ${res.body().trim().take(120)}")
                    Result.FAILED
                }
                else -> {
                    EngineerClient.logger.warn("[ec] lossless upload failed (${res.statusCode()}): ${res.body().trim().take(120)}")
                    if (res.statusCode() >= 500) Result.RETRY else Result.FAILED
                }
            }
        } catch (t: java.io.IOException) {
            EngineerClient.logger.warn("[ec] lossless upload error (${xzPath.fileName}): ${t.javaClass.simpleName}: ${t.message}")
            Result.RETRY
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] lossless upload error (${xzPath.fileName}): ${t.javaClass.simpleName}: ${t.message}")
            Result.FAILED
        }
    }
}
