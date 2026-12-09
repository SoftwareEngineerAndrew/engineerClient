package com.engineerclient.adr

import com.engineerclient.EngineerClient
import com.google.gson.JsonArray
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
    private const val PART_EXPIRE_MS = 24 * 3_600_000L
    private const val RATE_BACKOFF_MS = 15 * 60_000L

    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(15))
        .build()

    @Volatile private var sessionBlocked = false
    @Volatile private var backoffUntil = 0L
    private val catchUpStarted = AtomicBoolean(false)
    private val pruneStarted = AtomicBoolean(false)

    private fun manifestPathFor(xzPath: Path): Path {
        val name = xzPath.fileName.toString()
        val base = name.removeSuffix(".admp.xz")
        return xzPath.resolveSibling("$base.manifest.json")
    }

    fun uploadAsync(xzPath: Path) {
        if (!xzPath.fileName.toString().endsWith(".admp.xz")) return
        if (sessionBlocked || System.currentTimeMillis() < backoffUntil) return
        Thread.ofPlatform().name("ec-lossless-upload").daemon(true).priority(Thread.MIN_PRIORITY).start {
            uploadOne(xzPath, quiet = false)
        }
    }

    fun schedulePrune(dir: Path) {
        if (!pruneStarted.compareAndSet(false, true)) return
        if (!Files.isDirectory(dir)) return
        Thread.ofPlatform().name("ec-lossless-prune").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                val deleted = pruneOldLogs(dir)
                if (deleted > 0) {
                    EngineerClient.logger.info("[ec] lossless: pruned $deleted file(s) older than $KEEP_DAYS days")
                }
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] lossless prune failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    internal fun pruneOldLogs(dir: Path, nowMs: Long = System.currentTimeMillis()): Int {
        if (!Files.isDirectory(dir)) return 0
        val logCutoff = nowMs - KEEP_DAYS * 86_400_000L
        val partCutoff = nowMs - PART_EXPIRE_MS
        val entries = Files.list(dir).use { it.toList() }
        var deleted = 0
        for (p in entries) {
            if (!Files.isRegularFile(p)) continue
            val name = p.fileName.toString()
            val cutoff = when {
                name.endsWith(".admp.xz") || name.endsWith(".admlog") || name.endsWith(".manifest.json") -> logCutoff
                name.endsWith(".admlog.part") || name.endsWith(".admp.xz.tmp") || name.endsWith(".manifest.json.tmp") -> partCutoff
                else -> continue
            }
            val mtime = runCatching { Files.getLastModifiedTime(p).toMillis() }.getOrNull() ?: continue
            if (mtime < cutoff && runCatching { Files.deleteIfExists(p) }.getOrDefault(false)) {
                deleted++
            }
        }
        return deleted
    }

    fun scheduleCatchUp(dir: Path) {
        if (sessionBlocked || !catchUpStarted.compareAndSet(false, true)) return
        Thread.ofPlatform().name("ec-lossless-catchup").daemon(true).priority(Thread.MIN_PRIORITY).start {
            try {
                Thread.sleep(45_000L)
                if (!ADR.enabled || !ADR.sendLosslessLogs || sessionBlocked) return@start
                if (!Files.isDirectory(dir)) return@start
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
                    if (ticks >= MIN_TICKS && rawSha.length == 64) {
                        byHash.putIfAbsent(rawSha, xz)
                    }
                }
                if (byHash.isEmpty()) return@start

                val ask = JsonArray().apply { byHash.keys.take(200).forEach(::add) }
                val haveRes = http.send(
                    HttpRequest.newBuilder(URI.create("$RUNS_URL/have"))
                        .header("Content-Type", "application/json")
                        .timeout(Duration.ofSeconds(30))
                        .POST(HttpRequest.BodyPublishers.ofString(ask.toString()))
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
                if (haveRes.statusCode() != 200) return@start
                val onSite = JsonParser.parseString(haveRes.body()).asJsonArray.mapTo(HashSet()) { it.asString }
                val missing = byHash.entries.filter { it.key !in onSite }.map { it.value }
                if (missing.isEmpty()) return@start

                var uploaded = 0
                for (xz in missing) {
                    if (sessionBlocked || System.currentTimeMillis() < backoffUntil) break
                    if (uploadOne(xz, quiet = true)) uploaded++
                }
                if (uploaded > 0) {
                    EngineerClient.logger.info("[ec] lossless catch-up: uploaded $uploaded/${missing.size} missing run(s)")
                }
            } catch (t: Throwable) {
                EngineerClient.logger.warn("[ec] lossless catch-up failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        }
    }

    private fun uploadOne(xzPath: Path, quiet: Boolean): Boolean {
        return try {
            if (!Files.isRegularFile(xzPath)) return false
            val mPath = manifestPathFor(xzPath)
            if (!Files.isRegularFile(mPath)) return false
            val size = Files.size(xzPath)
            if (size !in 32L..MAX_PACKED_BYTES) {
                if (!quiet) EngineerClient.logger.warn("[ec] lossless upload skipped (${xzPath.fileName}): size $size out of range")
                return false
            }
            val manifestStr = Files.readString(mPath, StandardCharsets.UTF_8)
            val mObj = JsonParser.parseString(manifestStr).asJsonObject
            val ticks = mObj["client_ticks"]?.asInt ?: 0
            if (ticks < MIN_TICKS) return false

            val selfName = runCatching { EngineerClient.mc.user.name }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: runCatching { mObj["party_roster"]?.asJsonArray?.firstOrNull()?.asJsonObject?.get("username")?.asString }.getOrNull()
                ?: ""

            val auth = selfName.takeIf { it.isNotBlank() }?.let(ADRAuth::headerFor)
            if (auth == null) {
                if (!quiet) EngineerClient.logger.warn("[ec] lossless upload skipped (${xzPath.fileName}): Mojang auth token (X-ADR-Auth) unavailable")
                return false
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
                    true
                }
                409 -> {
                    if (!quiet) EngineerClient.logger.info("[ec] lossless: ${xzPath.fileName} already uploaded (409)")
                    false
                }
                403 -> {
                    sessionBlocked = true
                    EngineerClient.logger.warn("[ec] lossless upload refused (403): ${res.body().trim().take(120)}")
                    false
                }
                429 -> {
                    backoffUntil = System.currentTimeMillis() + RATE_BACKOFF_MS
                    EngineerClient.logger.warn("[ec] lossless upload rate-limited (429): ${res.body().trim().take(120)}")
                    false
                }
                else -> {
                    EngineerClient.logger.warn("[ec] lossless upload failed (${res.statusCode()}): ${res.body().trim().take(120)}")
                    false
                }
            }
        } catch (t: Throwable) {
            EngineerClient.logger.warn("[ec] lossless upload error (${xzPath.fileName}): ${t.javaClass.simpleName}: ${t.message}")
            false
        }
    }
}
