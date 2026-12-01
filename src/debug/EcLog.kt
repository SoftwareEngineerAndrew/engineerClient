package com.engineerclient.debug

import java.io.PrintWriter
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Timer
import kotlin.concurrent.timerTask

// One file per game session under logs/engineerclient, for bug reports. Lines are
// "HH:mm:ss.SSS<TAB>TAG<TAB>text": SESSION (version, player), MARK (/adm log mark notes),
// CHAT-HIDE (lines Chat Hider hid, when Visibility logs them), TPMAZE (teleport maze).
object EcLog {

    private const val KEEP = 15
    private val stamp = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private var out: PrintWriter? = null
    private var flushedAt = 0L
    private var dirty = false
    private var hooked = false

    var path: Path? = null
        private set

    /** Open a fresh session file under [gameDir]/logs/engineerclient, keeping only the last [KEEP]. */
    @Synchronized
    fun open(gameDir: Path, header: List<String>) {
        close()
        try {
            val dir = gameDir.resolve("logs").resolve("engineerclient")
            Files.createDirectories(dir)
            val file = dir.resolve("ec-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + ".log")
            out = PrintWriter(Files.newBufferedWriter(file), false)
            path = file
            if (!hooked) {
                hooked = true
                Runtime.getRuntime().addShutdownHook(Thread({ close() }, "ec log close"))
                Timer("ec log flush", true).schedule(timerTask { synchronized(this@EcLog) { if (dirty) { out?.flush(); dirty = false } } }, 1000, 1000)
            }
            header.forEach { log("SESSION", it) }
            prune(dir)
        } catch (t: Throwable) {
            out = null
            path = null
        }
    }

    fun log(tag: String, message: String) {
        synchronized(this) {
            out?.println(LocalTime.now().format(stamp) + "\t" + tag + "\t" + message.replace('\n', ' '))
            // flushed at most once a second, except marks
            val now = System.currentTimeMillis()
            if (now - flushedAt > 1000 || tag == "MARK") { out?.flush(); flushedAt = now; dirty = false } else dirty = true
        }
    }

    @Synchronized
    fun close() {
        out?.flush()
        out?.close()
        out = null
    }

    private fun prune(dir: Path) {
        try {
            Files.list(dir).use { s ->
                s.filter { it.fileName.toString().startsWith("ec-") && it.fileName.toString().endsWith(".log") }
                    .sorted { a, b -> b.fileName.toString().compareTo(a.fileName.toString()) }
                    .skip(KEEP.toLong())
                    .forEach { Files.deleteIfExists(it) }
            }
        } catch (_: Throwable) {
        }
    }
}
