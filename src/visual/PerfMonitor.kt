package com.engineerclient.visual

import com.adm.utils.skyblock.LocationUtils; import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient; import com.engineerclient.EngineerClient.mc
import io.github.aeterna.GpuClock
import java.io.BufferedWriter; import java.lang.management.ManagementFactory; import java.nio.file.*
import java.time.LocalDateTime; import java.time.format.DateTimeFormatter; import java.util.concurrent.ConcurrentLinkedQueue
import java.util.function.LongConsumer; import javax.management.NotificationEmitter; import javax.management.openmbean.CompositeData

object PerfMonitor {
    @Volatile var on = false
        set(v) { field = v; GpuClock.totals = if (v) gpuSink else null }
    private const val HITCH_NS = 20_000_000L; private const val KEEP_FILES = 30
    const val PACKETS = 0; const val TASKS = 1; const val TICK = 2; const val ACQUIRE = 3; const val EXTRACT = 4
    const val RENDER = 5; const val WORLD = 6; const val GUI = 7; const val SUBMIT = 8; const val PRESENT = 9; const val LIMITER = 10
    private const val PHASES = 11; private val NAMES = arrayOf("packets", "tasks", "tick", "acquire", "extract", "render", "world", "gui", "submit", "present", "limiter")
    private val start = LongArray(PHASES); private val acc = LongArray(PHASES); private var tickStart = 0L

    @JvmStatic fun begin(i: Int) { if (on) start[i] = System.nanoTime() }
    @JvmStatic fun end(i: Int) { if (start[i] != 0L) { acc[i] += System.nanoTime() - start[i]; start[i] = 0L } }
    @JvmStatic fun tickBegin() { if (on) tickStart = System.nanoTime() }
    @JvmStatic fun tickEnd() { if (tickStart == 0L) return; val dt = System.nanoTime() - tickStart; tickStart = 0L; acc[TICK] += dt; win.ticks++; if (dt > win.tickMax) win.tickMax = dt }

    private val gpuSink = LongConsumer { ns -> val w = win; w.gpuSum += ns; w.gpuN++; if (ns > w.gpuMax) w.gpuMax = ns }
    private class Window(val startNs: Long) { val sum = LongArray(PHASES); val max = LongArray(PHASES); val frames = LongArray(4096); var n = 0; var ticks = 0; var tickMax = 0L; var gpuSum = 0L; var gpuN = 0; var gpuMax = 0L; var endNs = 0L; var place = ""; var screen = ""; var entities = -1; var chunks = -1; var sections = -1; var packetsIn = 0f; var packetsOut = 0f }
    private class Hitch(val endNs: Long, val dt: Long, val phases: LongArray, val place: String, val screen: String)
    private class Sample(val ns: Long, val bucket: String, val stack: String); private class Gc(val endNs: Long, val ms: Long, val name: String, val cause: String)

    private var win = Window(System.nanoTime()); private var lastFrame = 0L; private var main: Thread? = null
    private val windows = ConcurrentLinkedQueue<Window>(); private val hitches = ConcurrentLinkedQueue<Hitch>()
    private val samples = ConcurrentLinkedQueue<Sample>(); private val gcs = ConcurrentLinkedQueue<Gc>(); private val marks = ConcurrentLinkedQueue<Pair<String, Long>>()
    private var hitchesThisSecond = 0; private var paused = false; @Volatile private var rebase = false

    @JvmStatic fun frame() {
        if (!on) { lastFrame = 0L; paused = true; return }; val now = System.nanoTime()
        if (main == null) { main = Thread.currentThread(); startThreads() }
        if (paused) { paused = false; win = Window(now); acc.fill(0L); hitchesThisSecond = 0; rebase = true }
        val w = win
        if (lastFrame != 0L) {
            val dt = now - lastFrame; for (i in 0 until PHASES) { w.sum[i] += acc[i]; if (acc[i] > w.max[i]) w.max[i] = acc[i] }
            if (w.n < w.frames.size) w.frames[w.n++] = dt; if (dt >= HITCH_NS && hitchesThisSecond++ < 50) hitches += Hitch(now, dt, acc.copyOf(), place(), screen())
        }
        acc.fill(0L); lastFrame = now
        if (now - w.startNs >= 1_000_000_000L) {
            w.endNs = now; w.place = place(); w.screen = screen()
            runCatching {
                mc.level?.let { l -> w.entities = l.entityCount; w.chunks = l.chunkSource.loadedChunksCount; w.sections = runCatching { mc.levelRenderer.visibleSections().size }.getOrDefault(-1) }
                mc.connection?.connection?.let { w.packetsIn = it.averageReceivedPackets; w.packetsOut = it.averageSentPackets }
            }
            windows += w; win = Window(now); hitchesThisSecond = 0
        }
    }

    private fun place() = when { mc.level == null -> if (mc.gui.overlay() != null) "loading" else "menu"; DungeonUtils.inBoss -> "boss"; DungeonUtils.inDungeons -> "dungeon"; LocationUtils.isInSkyblock -> "skyblock"; else -> "lobby" }
    private fun screen() = mc.gui.screen()?.javaClass?.simpleName ?: ""
    private val startMs = ProcessHandle.current().info().startInstant().map { it.toEpochMilli() }.orElse(ManagementFactory.getRuntimeMXBean().startTime)
    private fun tMs() = System.currentTimeMillis() - startMs; private fun tOf(ns: Long) = tMs() - (System.nanoTime() - ns) / 1_000_000; @Volatile private var skyblockAt = -1L
    fun mark(name: String) { if (!on) return; val t = tMs(); marks += name to t; if (name == "sb-world" && skyblockAt < 0) skyblockAt = t }

    private fun startThreads() {
        val m = main ?: return
        Thread({ while (true) { val s = Performance.sampling; if (s) runCatching { classify(m.stackTrace) }.getOrNull()?.let { samples += it }; try { Thread.sleep(if (s) 10 else 250) } catch (_: InterruptedException) { break } } }, "ec perf sampler").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }
        Thread({ while (true) { try { Thread.sleep(250) } catch (_: InterruptedException) { break }; runCatching { drain() }.onFailure { EngineerClient.logger.warn("[perf] writer", it) } } }, "ec perf writer").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }
        for (bean in ManagementFactory.getGarbageCollectorMXBeans()) (bean as? NotificationEmitter)?.addNotificationListener({ n, _ -> runCatching { val d = n.userData as CompositeData; val info = d.get("gcInfo") as CompositeData; gcs += Gc(System.nanoTime(), info.get("duration") as Long, d.get("gcName") as String, d.get("gcCause") as String) } }, { it.type == "com.sun.management.gc.notification" }, null)
    }

    private val infra = arrayOf("java.", "jdk.", "sun.", "kotlin.", "kotlinx.", "org.lwjgl.", "com.mojang.", "net.minecraft.", "it.unimi.", "com.google.", "org.joml.", "io.netty.", "org.prismlauncher.", "org.multimc.", "cpw.", "org.spongepowered.", "net.fabricmc.", "org.slf4j.", "org.apache.", "com.llamalad7.", "oshi.", "com.sun.")
    private val mixinHandlers = setOf("handler", "redirect", "modify", "wrapOperation", "wrapWithCondition", "localvar", "constant", "modifyExpressionValue", "modifyReturnValue", "modifyArg", "modifyArgs", "modifyVariable")
    private fun modOf(cls: String, method: String): String? {
        val parts = method.split('$'); if (parts.size >= 4 && parts[0] in mixinHandlers) return "mixin " + parts[2]
        val pkg = cls.split('.'); if (pkg.size > 2 && pkg[0] == "com" && pkg[1].endsWith("client")) return pkg[1].removeSuffix("client") + "/" + pkg[2]
        if (infra.any { cls.startsWith(it) }) return null
        return when { cls.startsWith("com.odtheking.") -> "ADM"; cls.startsWith("net.caffeinemc.") -> "Sodium"; else -> if (pkg.size > 3) pkg.take(3).joinToString(".") else pkg.dropLast(1).joinToString(".") }
    }
    private fun classify(st: Array<StackTraceElement>): Sample? {
        if (st.isEmpty()) return null; val stack = st.take(10).joinToString(" < ") { it.className.substringAfterLast('.') + "." + it.methodName }
        for (e in st) modOf(e.className, e.methodName)?.let { return Sample(System.nanoTime(), it, stack) }
        val waiting = st.take(12).any { it.methodName in setOf("limitDisplayFPS", "present", "acquireNextTexture", "sleep", "park") }
        return Sample(System.nanoTime(), if (waiting) "waiting" else if (st[0].className.startsWith("org.lwjgl.")) "GL/driver" else "Minecraft", stack)
    }

    private var out: BufferedWriter? = null; private var retryAt = 0L; private var warned = false
    private val recentSamples = ArrayDeque<Sample>(); private val recentGcs = ArrayDeque<Gc>(); private val bucketCount = HashMap<String, Int>(); private var bucketN = 0
    private fun open(): BufferedWriter? {
        out?.let { return it }; if (System.currentTimeMillis() < retryAt) return null
        return runCatching {
            val dir = mc.gameDirectory.toPath().resolve("logs").resolve("perf"); Files.createDirectories(dir)
            val name = "perf-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss")) + ".jsonl"
            runCatching { Files.list(dir).use { s -> s.filter { it.fileName.toString().startsWith("perf-") }.sorted(Comparator.reverseOrder()).skip(KEEP_FILES - 1L).forEach { Files.deleteIfExists(it) } } }
            Files.newBufferedWriter(dir.resolve(name), StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }.onFailure { retryAt = System.currentTimeMillis() + 30_000L; if (!warned) { warned = true; EngineerClient.logger.warn("[perf] can't open the perf log", it) } }.getOrNull()?.also { out = it }
    }
    private fun drain() {
        val w = open() ?: run { samples.clear(); gcs.clear(); marks.clear(); hitches.clear(); windows.clear(); return }
        if (rebase) { rebase = false; allocLast = -1L; mainAllocLast = -1L; classesLast = -1L; jitLast = -1L; gcLast.clear(); taskCpuLast.clear(); bucketCount.clear(); bucketN = 0 }
        val now = System.nanoTime()
        while (true) { val s = samples.poll() ?: break; recentSamples.addLast(s); bucketCount.merge(s.bucket, 1, Int::plus); bucketN++ }
        while (true) { val g = gcs.poll() ?: break; recentGcs.addLast(g); w.write("{\"gc\":\"${esc(g.name)}\",\"t\":${tOf(g.endNs)},\"ms\":${g.ms},\"cause\":\"${esc(g.cause)}\"}\n") }
        while (true) { val (name, t) = marks.poll() ?: break; w.write("{\"mark\":\"${esc(name)}\",\"t\":$t}\n") }
        while (true) { val h = hitches.peek() ?: break; if (now - h.endNs < 50_000_000L) break; hitches.poll(); writeHitch(w, h) }
        while (true) { val s = windows.poll() ?: break; writeSecond(w, s) }
        while (recentSamples.isNotEmpty() && now - recentSamples.first().ns > 3_000_000_000L) recentSamples.removeFirst()
        while (recentGcs.isNotEmpty() && now - recentGcs.first().endNs > 3_000_000_000L) recentGcs.removeFirst(); firstMinute(w); w.flush()
    }

    private fun writeHitch(w: BufferedWriter, h: Hitch) {
        val from = h.endNs - h.dt; val sb = StringBuilder(512).append("{\"hitch\":").append(ms(h.dt)).append(",\"t\":").append(tOf(h.endNs)).append(",\"place\":\"").append(h.place).append('"')
        if (h.screen.isNotEmpty()) sb.append(",\"screen\":\"").append(esc(h.screen)).append('"'); sb.append(",\"phases\":{"); var first = true
        for (i in 0 until PHASES) if (h.phases[i] >= 500_000L) { if (!first) sb.append(','); first = false; sb.append('"').append(NAMES[i]).append("\":").append(ms(h.phases[i])) }; sb.append('}')
        recentGcs.filter { it.endNs >= from && it.endNs - it.ms * 1_000_000 <= h.endNs }.takeIf { it.isNotEmpty() }?.let { sb.append(",\"gc\":[").append(it.joinToString(",") { g -> "{\"name\":\"${esc(g.name)}\",\"ms\":${g.ms}}" }).append(']') }
        recentSamples.filter { it.ns in from..h.endNs }.takeIf { it.isNotEmpty() }?.let { sb.append(",\"stacks\":[").append(it.joinToString(",") { s -> "\"" + esc(s.bucket + ": " + s.stack) + "\"" }).append(']') }
        w.write(sb.append("}\n").toString())
    }

    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val osBean = ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean
    private val classBean = ManagementFactory.getClassLoadingMXBean(); private val jitBean = ManagementFactory.getCompilationMXBean()
    private var allocLast = -1L; private var mainAllocLast = -1L; private var classesLast = -1L; private var jitLast = -1L
    private val gcLast = HashMap<String, LongArray>(); private val taskCpuLast = HashMap<String, Long>()

    private fun writeSecond(w: BufferedWriter, s: Window) {
        val secs = (s.endNs - s.startNs) / 1e9; val n = s.n.coerceAtLeast(1); val sorted = s.frames.copyOf(s.n).also { it.sort() }
        val sb = StringBuilder(1024).append("{\"s\":").append(tOf(s.endNs)).append(",\"place\":\"").append(s.place).append('"')
        if (s.screen.isNotEmpty()) sb.append(",\"screen\":\"").append(esc(s.screen)).append('"'); sb.append(",\"fps\":").append("%.0f".format(s.n / secs))
        if (s.n > 0) sb.append(",\"frame\":").append(ms(sorted.sum() / n)).append(",\"p99\":").append(ms(sorted[((s.n - 1) * 0.99).toInt()])).append(",\"worst\":").append(ms(sorted[s.n - 1])).append(",\"hitches\":").append(sorted.count { it >= HITCH_NS })
        sb.append(",\"phases\":{"); for (i in 0 until PHASES) { if (i > 0) sb.append(','); sb.append('"').append(NAMES[i]).append("\":[").append(ms(s.sum[i] / n)).append(',').append(ms(s.max[i])).append(']') }
        sb.append("},\"ticks\":").append(s.ticks).append(",\"tickWorst\":").append(ms(s.tickMax)); if (s.gpuN > 0) sb.append(",\"gpu\":[").append(ms(s.gpuSum / s.gpuN)).append(',').append(ms(s.gpuMax)).append(']')
        val heap = ManagementFactory.getMemoryMXBean().heapMemoryUsage; sb.append(",\"heapMB\":[").append(heap.used shr 20).append(',').append(heap.committed shr 20).append(']')
        runCatching { val alloc = threadBean.totalThreadAllocatedBytes; if (allocLast >= 0) sb.append(",\"allocMBs\":").append("%.0f".format((alloc - allocLast) / secs / 1048576)); allocLast = alloc; main?.let { val m = threadBean.getThreadAllocatedBytes(it.threadId()); if (mainAllocLast >= 0) sb.append(",\"mainAllocMBs\":").append("%.0f".format((m - mainAllocLast) / secs / 1048576)); mainAllocLast = m } }
        val gcParts = ManagementFactory.getGarbageCollectorMXBeans().mapNotNull { gc -> val prev = gcLast.getOrPut(gc.name) { longArrayOf(gc.collectionCount, gc.collectionTime) }; val dc = gc.collectionCount - prev[0]; val dt = gc.collectionTime - prev[1]; prev[0] = gc.collectionCount; prev[1] = gc.collectionTime; if (dc > 0) "\"${esc(gc.name)}\":[$dc,$dt]" else null }
        if (gcParts.isNotEmpty()) sb.append(",\"gc\":{").append(gcParts.joinToString(",")).append('}')
        val classes = classBean.totalLoadedClassCount; if (classesLast >= 0 && classes != classesLast) sb.append(",\"classes\":").append(classes - classesLast); classesLast = classes
        runCatching { val jit = jitBean.totalCompilationTime; if (jitLast >= 0 && jit != jitLast) sb.append(",\"jitMs\":").append(jit - jitLast); jitLast = jit }
        osBean?.let { sb.append(",\"cpu\":[").append("%.0f".format(it.processCpuLoad * 100 * Runtime.getRuntime().availableProcessors())).append(',').append("%.0f".format(it.cpuLoad * 100)).append(']') }; rssMb()?.let { sb.append(",\"rssMB\":").append(it) }
        threadCpu(secs).takeIf { it.isNotEmpty() }?.let { t -> sb.append(",\"threads\":{").append(t.take(6).joinToString(",") { "\"${esc(it.first)}\":${"%.0f".format(it.second)}" }).append('}') }
        if (bucketN > 0) { sb.append(",\"where\":{").append(bucketCount.entries.sortedByDescending { it.value }.take(8).joinToString(",") { "\"${esc(it.key)}\":${it.value * 100 / bucketN}" }).append('}'); bucketCount.clear(); bucketN = 0 }
        if (s.entities >= 0) sb.append(",\"entities\":").append(s.entities).append(",\"chunks\":").append(s.chunks).append(",\"sections\":").append(s.sections)
        sb.append(",\"pktIn\":").append("%.0f".format(s.packetsIn)).append(",\"pktOut\":").append("%.0f".format(s.packetsOut)).append("}\n"); w.write(sb.toString())
        if (!firstDone && skyblockAt >= 0 && tOf(s.endNs) >= skyblockAt) for (i in 0 until s.n) firstFrameTimes += s.frames[i]
    }

    private val WHITESPACE = Regex("\\s+"); private val THREAD_NUMBER = Regex("[-# ]?\\d+$")
    private fun rssMb() = runCatching { Files.readAllLines(Path.of("/proc/self/status")).first { it.startsWith("VmRSS:") }.split(WHITESPACE)[1].toLong() / 1024 }.getOrNull()
    private fun threadCpu(secs: Double): List<Pair<String, Double>> = runCatching {
        val out = HashMap<String, Double>(); val seen = HashSet<String>()
        Files.list(Path.of("/proc/self/task")).use { tasks ->
            for (task in tasks) {
                val stat = runCatching { Files.readString(task.resolve("stat")) }.getOrNull() ?: continue; val name = stat.substring(stat.indexOf('(') + 1, stat.lastIndexOf(')'))
                val f = stat.substring(stat.lastIndexOf(')') + 2).split(' '); val cpu = f[11].toLong() + f[12].toLong(); val key = task.fileName.toString(); seen += key
                val prev = taskCpuLast.put(key, cpu) ?: continue; out.merge(name.replace(THREAD_NUMBER, ""), (cpu - prev) / 100.0 / secs * 100, Double::plus)
            }
        }
        taskCpuLast.keys.retainAll(seen); out.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }.getOrDefault(emptyList())

    private val firstFrameTimes = ArrayList<Long>(); private var firstDone = false
    private fun firstMinute(w: BufferedWriter) {
        if (firstDone || skyblockAt < 0 || tMs() - skyblockAt < 61_000 || firstFrameTimes.isEmpty()) return; firstDone = true; val f = firstFrameTimes.toLongArray().also { it.sort() }
        val line = "frames %d · avg %s ms · 1%% low %.0f fps · worst %s ms · hitches ≥20 ms %d, ≥50 ms %d, ≥100 ms %d".format(
            f.size, ms(f.sum() / f.size), 1e9 / f.takeLast((f.size / 100).coerceAtLeast(1)).average(), ms(f.last()), f.count { it >= 20_000_000L }, f.count { it >= 50_000_000L }, f.count { it >= 100_000_000L })
        w.write("{\"first\":\"${esc(line)}\",\"skyblockAt\":$skyblockAt}\n")
        runCatching { Files.writeString(mc.gameDirectory.toPath().resolve("logs").resolve("perf").resolve("summary.log"), "${LocalDateTime.now().withNano(0)}  skyblock at ${"%.1f".format(skyblockAt / 1000.0)} s · first minute: $line\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND) }
    }
    private fun ms(ns: Long) = "%.2f".format(ns / 1e6); private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}