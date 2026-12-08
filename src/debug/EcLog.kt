package com.engineerclient.debug

import java.io.PrintWriter
import java.nio.file.*
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Timer
import kotlin.concurrent.timerTask

object EcLog {
    private const val KEEP = 15
    private val stamp = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    private var out: PrintWriter? = null
    private var flushedAt = 0L
    private var dirty = false
    private var hooked = false
    var path: Path? = null; private set

    @Synchronized fun open(gameDir: Path, header: List<String>) {
        close()
        runCatching {
            val dir = gameDir.resolve("logs/engineerclient")
            Files.createDirectories(dir)
            val file = dir.resolve("ec-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.log")
            out = PrintWriter(Files.newBufferedWriter(file), false); path = file
            if (!hooked) {
                hooked = true
                Runtime.getRuntime().addShutdownHook(Thread({ close() }, "ec log close"))
                Timer("ec log flush", true).schedule(timerTask { synchronized(this@EcLog) { if (dirty) { out?.flush(); dirty = false } } }, 1000, 1000)
            }
            header.forEach { log("SESSION", it) }
            runCatching { Files.list(dir).use { s -> s.filter { it.fileName.toString().let { n -> n.startsWith("ec-") && n.endsWith(".log") } }
                .sorted { a, b -> b.fileName.toString().compareTo(a.fileName.toString()) }.skip(KEEP.toLong()).forEach(Files::deleteIfExists) } }
        }.onFailure { out = null; path = null }
    }

    fun log(tag: String, message: String) = synchronized(this) {
        out?.println("${LocalTime.now().format(stamp)}\t$tag\t${message.replace('\n', ' ')}")
        val now = System.currentTimeMillis()
        if (now - flushedAt > 1000 || tag == "MARK") { out?.flush(); flushedAt = now; dirty = false } else dirty = true
    }

    @Synchronized fun close() { out?.flush(); out?.close(); out = null }
}
