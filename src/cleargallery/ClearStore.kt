package com.engineerclient.cleargallery

import com.engineerclient.EngineerClient
import java.nio.file.*
import java.util.concurrent.Executors

object ClearStore {
    private const val REJOIN_MS = 2 * 3_600_000L
    val dir: Path get() = EngineerClient.mc.gameDirectory.toPath().resolve("config/engineerclient/adr/clears")
    val runsDir: Path get() = dir.resolveSibling("runs")
    private fun fileOf(recording: String) = dir.resolve(recording.removeSuffix(".jsonl.gz") + ".json")
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "engineerclient-clears").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    private fun io(block: () -> Unit) = worker.execute { runCatching(block).onFailure { EngineerClient.logger.warn("[ec] clears: $it") } }

    fun save(c: Clear) { Files.createDirectories(dir); Files.writeString(fileOf(c.recording), ClearFile.write(c)) }
    fun load(done: (List<Clear>) -> Unit) = worker.execute {
        val list = runCatching { readAll() }.getOrElse { EngineerClient.logger.warn("[ec] clears: $it"); emptyList() }
        EngineerClient.mc.execute { done(list) }
    }
    private fun readAll(): List<Clear> = if (!Files.isDirectory(dir)) emptyList() else
        Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".json") }.toList() }
            .mapNotNull { runCatching { ClearFile.read(Files.readString(it)) }.getOrNull() }.sortedByDescending { it.startMs }

    fun setViewer(recording: String, id: String) = io {
        val f = fileOf(recording); if (!Files.exists(f)) return@io
        ClearFile.read(Files.readString(f))?.let { Files.writeString(f, ClearFile.write(it.copy(viewer = id))) }
    }

    fun takeBack(lobby: String, gameTime: Long, now: Long) = io {
        if (!Files.isDirectory(dir)) return@io
        val files = Files.list(dir).use { s -> s.filter { it.fileName.toString().endsWith(".json") }.toList() }
        for (f in files) {
            val saved = Files.getLastModifiedTime(f).toMillis(); if (now - saved > REJOIN_MS) continue
            val c = ClearFile.read(Files.readString(f)) ?: continue
            if (rejoins(c, saved, lobby, gameTime, now) && Files.deleteIfExists(f)) EngineerClient.msg("§7Clear Gallery: rejoined, so that run isn't a clear")
        }
    }

    fun rejoins(c: Clear, savedAt: Long, lobby: String, gameTime: Long, now: Long): Boolean =
        c.lobby != null && c.lobby == lobby && gameTime >= c.gameTime && now - savedAt <= REJOIN_MS
}
