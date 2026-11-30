package com.engineerclient.cleargallery

import com.engineerclient.EngineerClient
import java.nio.file.Files
import java.nio.file.Path

object ClearStore {
    private const val REJOIN_MS = 2 * 3_600_000L

    val dir: Path get() = EngineerClient.mc.gameDirectory.toPath().resolve("config").resolve("engineerclient").resolve("adr").resolve("clears")
    val runsDir: Path get() = dir.resolveSibling("runs")

    private fun fileOf(recording: String): Path = dir.resolve(recording.removeSuffix(".jsonl.gz") + ".json")

    // One thread, so a viewer id written late can't bring back a clear a rejoin took away.
    private val worker = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "engineerclient-clears").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private fun io(block: () -> Unit) {
        worker.execute { runCatching(block).onFailure { EngineerClient.logger.warn("[ec] clears: $it") } }
    }

    /** On ADR's writer thread, before the run's upload can ask for this file. */
    fun save(c: Clear) {
        Files.createDirectories(dir)
        Files.writeString(fileOf(c.recording), ClearFile.write(c))
    }

    /** Every clear, newest first, read off the game thread and handed back on it. */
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

    /** A dungeon joined again after its clear was saved: that clear was only part of the run. */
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

    // Game time counts from when the server made the world, so a smaller one is a later dungeon on the same server.
    fun rejoins(c: Clear, savedAt: Long, lobby: String, gameTime: Long, now: Long): Boolean =
        c.lobby != null && c.lobby == lobby && gameTime >= c.gameTime && now - savedAt <= REJOIN_MS
}
