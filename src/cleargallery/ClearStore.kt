package com.engineerclient.cleargallery

import com.engineerclient.EngineerClient
import java.nio.file.Files
import java.nio.file.Path

object ClearStore {
    private const val REJOIN_MS = 2 * 3_600_000L

    val dir: Path get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("adr").resolve("clears")
    val runsDir: Path get() = dir.resolveSibling("runs")

    private fun fileOf(recording: String): Path = dir.resolve(recording.removeSuffix(".jsonl.gz") + ".json")

    // single thread: late viewer-id write can't resurrect a clear a rejoin removed
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "engineerclient-clears").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private fun io(block: () -> Unit) {
        worker.execute { runCatching(block).onFailure { EngineerClient.logger.warn("[ec] clears: $it") } }
    }

    // on ADR writer thread, before run upload can request this file
    fun save(c: Clear) {
        Files.createDirectories(dir)
        Files.writeString(fileOf(c.recording), ClearFile.write(c))
    }

    // newest first; read off game thread, callback on it
    fun load(done: (List<Clear>) -> Unit) = worker.execute {
        val list = runCatching { readAll() }.getOrElse { EngineerClient.logger.warn("[ec] clears: $it"); emptyList() }
        EngineerClient.mc.execute { done(list) }
    }

    private fun readAll(): List<Clear> {
        return if (!Files.isDirectory(dir)) emptyList() else Files.list(dir).use { s ->
            s.filter { it.fileName.toString().endsWith(".json") }.toList()
        }.mapNotNull { f -> runCatching { ClearFile.read(Files.readString(f)) }.getOrNull() }.sortedByDescending { it.startMs }
    }

    fun setViewer(recording: String, id: String) = io {
        val f = fileOf(recording)
        if (!Files.exists(f)) return@io
        val c = ClearFile.read(Files.readString(f)) ?: return@io
        Files.writeString(f, ClearFile.write(c.copy(viewer = id)))
    }

    // dungeon rejoined after clear saved: that clear was only part of run
    fun takeBack(lobby: String, gameTime: Long, now: Long) = io {
        if (!Files.isDirectory(dir)) return@io
        val files = Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".json") }.toList() }
        for (f in files) {
            val saved = Files.getLastModifiedTime(f).toMillis()
            if (now - saved > REJOIN_MS) continue
            val c = ClearFile.read(Files.readString(f)) ?: continue
            if (rejoins(c, saved, lobby, gameTime, now) && Files.deleteIfExists(f)) EngineerClient.msg("§7Clear Gallery: rejoined, so that run isn't a clear")
        }
    }

    // game time counts from server world creation: smaller = later dungeon on same server
    fun rejoins(c: Clear, savedAt: Long, lobby: String, gameTime: Long, now: Long): Boolean =
        c.lobby != null && c.lobby == lobby && gameTime >= c.gameTime && now - savedAt <= REJOIN_MS
}
