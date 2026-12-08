package com.engineerclient.debug

import com.engineerclient.EngineerClient
import org.lwjgl.system.*
import java.nio.file.*
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

object MemReport {
    fun write(say: (String) -> Unit) {
        if (!Configuration.DEBUG_MEMORY_ALLOCATOR.get(false)) {
            say("§cnot tracking native memory: start the game with §f-Dorg.lwjgl.util.DebugAllocator=true§c (and §f-Dorg.lwjgl.util.DebugAllocator.internal=true§c)"); return
        }
        say("§7collecting LWJGL's live allocations...")
        Thread({
            EngineerClient.safely("memreport") {
                val sites = HashMap<String, LongArray>(); val threads = HashMap<String, Long>()
                var total = 0L; var count = 0L
                MemoryUtil.memReport { _, mem, _, tn, st ->
                    total += mem; count++; threads.merge(tn ?: "?", mem, Long::plus)
                    val frames = st.orEmpty().dropWhile { it.className.startsWith("org.lwjgl.") }.take(14)
                    val key = if (frames.isEmpty()) "(no stack trace)" else frames.joinToString("\n") { "    at $it" }
                    sites.getOrPut(key) { LongArray(2) }.let { it[0] += mem; it[1]++ }
                }
                val ranked = sites.entries.sortedByDescending { it.value[0] }
                val anon = runCatching { Files.readAllLines(Path.of("/proc/self/status")).firstOrNull { it.startsWith("RssAnon") }?.trim() }.getOrNull()
                val rt = Runtime.getRuntime()
                val out = buildString {
                    append("LWJGL native memory still allocated: ${mb(total)} in $count allocations, ${sites.size} call sites\n")
                    append("process ${anon ?: "RssAnon ?"}; Java heap used ${mb(rt.totalMemory() - rt.freeMemory())} of ${mb(rt.maxMemory())}\n")
                    append("by thread: ${threads.entries.sortedByDescending { it.value }.take(8).joinToString { "${it.key} ${mb(it.value)}" }}\n\n")
                    ranked.forEach { (stack, a) -> append("${mb(a[0])} in ${a[1]} allocations\n$stack\n\n") }
                }
                val dir = EngineerClient.mc.gameDirectory.toPath().resolve("logs/engineerclient").also { Files.createDirectories(it) }
                val file = dir.resolve("memreport-${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))}.txt")
                Files.writeString(file, out)
                say("§7LWJGL native memory: §f${mb(total)}§7 in $count allocations. Top call sites:")
                ranked.take(3).forEach { (stack, a) -> say("§f ${mb(a[0])} §7(${a[1]}) §8${stack.lineSequence().firstOrNull()?.trim()?.removePrefix("at ") ?: "?"}") }
                say("§7full report: §f$file")
            }
        }, "engineerclient-memreport").apply { isDaemon = true }.start()
    }
    private fun mb(bytes: Long) = String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0)
}
