package adm.features.performance

import adm.features.screens.SkullCache
import adm.kit.Feature
import adm.kit.HudPhase
import adm.kit.menu.Canvas
import adm.line.Login
import adm.line.Rtt
import adm.line.World
import net.hypixel.modapi.HypixelModAPI
import net.hypixel.modapi.packet.impl.serverbound.ServerboundPingPacket
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientPacketListener
import net.minecraft.network.chat.Component
import net.minecraft.network.protocol.ping.ServerboundPingRequestPacket
import net.minecraft.util.Util
import java.util.Arrays
import kotlin.math.ln
import kotlin.math.roundToInt

object Performance : Feature("performance") {
    val performanceHud by toggle("performance HUD", true, moveable = true)
    val performanceMonitor by toggle("performance monitor", false, moveable = true)
    val horizontal by toggle("horizontal layout", true)
    val showBackground by toggle("show background", false)
    val showPing by toggle("show ping", false)
    val nameColor = colourVal("nameColor", "Label color", 0xFF3296DC.toInt(), visible = true)
    val valueColor = colourVal("valueColor", "Value color", 0xFFFFFFFF.toInt(), visible = true)
    val dungeonCulling by toggle("dungeon culling", false)
    val framePacing by toggle("frame pacing", true)
    val lightBypass by toggle("light bypass", true)

    @JvmStatic
    fun dungeonCullingOn(): Boolean = enabled && dungeonCulling

    // 8192-sample ring buffer -> covers >2.5s even at 3000+ FPS, zero allocations per frame.
    private const val CAP = 8192
    private const val MASK = CAP - 1
    private const val WINDOW_NS = 2_000_000_000L
    private const val CURRENT_WINDOW_NS = 500_000_000L
    private const val UPDATE_INTERVAL_NS = 250_000_000L

    private const val VANILLA_PROBE_MS = 2_000L
    private const val HYPIXEL_PROBE_MS = 5_000L

    private val frameNs = LongArray(CAP)
    private val scratch = LongArray(CAP)
    private val topHeap = LongArray(128)
    private var writeIdx = 0
    private var filled = 0
    private var lastFrameNs = 0L
    private var lastUpdateNs = 0L

    @Volatile var currentFps = 0; private set
    @Volatile var low1Fps = 0; private set
    @Volatile var low01Fps = 0; private set
    @Volatile var pingMs = -1; private set

    @Volatile private var rttMs = -1L
    @Volatile private var rttAtMs = 0L
    @Volatile private var lastVanillaPongMs = 0L
    @Volatile private var hypixelPingSentMs = 0L

    private var lastConn: ClientPacketListener? = null
    private var lastVanillaProbeMs = 0L
    private var lastHypixelProbeMs = 0L
    private var vanillaMissed = 0

    private const val BG = 0xC8101319.toInt()
    private const val BG_INNER = 0xAA0A0C10.toInt()
    private const val BORDER = 0x55FFFFFF
    private const val SEP = 0x26FFFFFF
    private const val LABEL_COL = 0xFF9AA3B2.toInt()
    private const val DIM_COL = 0xFF6B7382.toInt()
    private const val VALUE_COL = 0xFFF2F5FA.toInt()
    private const val ACCENT_COL = 0xFF7CE8A8.toInt()

    private const val COL_NORMAL = 0xFF5EE698.toInt()
    private const val COL_CHUNK = 0xFF56CCF2.toInt()
    private const val COL_NET_TICK = 0xFFF5C26B.toInt()
    private const val COL_RENDER = 0xFFC58BF2.toInt()
    private const val COL_PRESENT = 0xFF8FA8FF.toInt()
    private const val COL_GC = 0xFFFF5C6C.toInt()

    init {
        on<Rtt> { e ->
            onVanillaPong(e.ms)
        }
        on<Login> {
            SkullCache.clearWorldCaches()
            DungeonCull.reset()
            FramePacer.reset()
        }
        on<World> {
            SkullCache.clearWorldCaches()
            DungeonCull.reset()
            FramePacer.reset()
        }

        hudElement(
            id = "perf_hud",
            label = "Performance",
            phase = HudPhase.BOTH,
            x = 8,
            y = 8,
            enabledWhen = { performanceHud && !ecOn("performance") },
            stateHash = {
                var h = (currentFps.toLong() shl 42) xor
                    (low1Fps.toLong() shl 28) xor
                    (low01Fps.toLong() shl 14) xor
                    (pingMs.toLong() and 0x3FFFL)
                h = h * 31L + (if (horizontal) 1L else 0L)
                h = h * 31L + (if (showBackground) 2L else 0L)
                h = h * 31L + (if (showPing) 4L else 0L)
                h = h * 31L + nameColor.value.toLong()
                h = h * 31L + valueColor.value.toLong()
                h
            },
            bake = { c, preview -> bakeHud(c, preview) },
        )

        hudElement(
            id = "perf_monitor",
            label = "Perf Monitor",
            phase = HudPhase.BOTH,
            x = 8,
            y = 74,
            enabledWhen = { performanceMonitor },
            stateHash = {
                val snap = PerfMonitor.snapshot
                (snap?.version ?: 0L) xor (if (PerfMonitor.capturing) 0x5A5A5A5AL else 0L)
            },
            bake = { c, preview -> bakeMonitor(c, preview) },
        )
    }

    @JvmStatic
    fun onVanillaPong(ms: Long) {
        if (ms in 0..9999) {
            val now = System.currentTimeMillis()
            rttMs = ms
            rttAtMs = now
            lastVanillaPongMs = now
            vanillaMissed = 0
            adm.ec.utils.ServerUtils.onPing(ms)
        }
    }

    @JvmStatic
    fun onHypixelPong() {
        val sent = hypixelPingSentMs
        if (sent <= 0L) return
        val now = System.currentTimeMillis()
        val ms = now - sent
        hypixelPingSentMs = 0L
        if (ms in 0..9999) {
            rttMs = ms
            rttAtMs = now
            adm.ec.utils.ServerUtils.onPing(ms)
        }
    }

    @JvmStatic
    fun recordFrame() {
        PerfMonitor.syncActive(enabled && performanceMonitor)
        PerfMonitor.onFrameStart()

        val now = System.nanoTime()
        val prev = lastFrameNs
        lastFrameNs = now
        if (prev == 0L) return
        val dt = now - prev
        // Ignore pauses / alt-tab stalls > 2s so they don't poison the window.
        if (dt <= 0L || dt > 2_000_000_000L) return

        frameNs[writeIdx] = dt
        writeIdx = (writeIdx + 1) and MASK
        if (filled < CAP) filled++

        val ecWantsPing = com.engineerclient.visual.Performance.wantsPing
        if ((!enabled || !performanceHud) && !ecWantsPing) return
        if (now - lastUpdateNs >= UPDATE_INTERVAL_NS) {
            lastUpdateNs = now
            if (enabled && performanceHud && !ecOn("performance")) {
                recompute()
            } else {
                probePingIfDue()
                pingMs = readPing()
                if (pingMs > 0 && adm.ec.utils.ServerUtils.currentPing == 0) {
                    adm.ec.utils.ServerUtils.onPing(pingMs)
                }
            }
        }
    }

    fun chat(msg: String) {
        Minecraft.getInstance().execute {
            Minecraft.getInstance().gui.chatListener().handleSystemMessage(Component.literal("§b[ADM Perf] §f$msg"), false)
        }
    }

    private fun recompute() {
        val n = filled
        if (n <= 0) return

        // Walk backwards from most recent frame collecting up to WINDOW_NS (2s) of samples.
        var count = 0
        var windowSum = 0L
        var recentCount = 0
        var recentSum = 0L
        var idx = (writeIdx - 1) and MASK
        while (count < n) {
            val dt = frameNs[idx]
            if (count > 0 && windowSum + dt > WINDOW_NS) break
            scratch[count++] = dt
            windowSum += dt
            if (recentSum < CURRENT_WINDOW_NS) {
                recentSum += dt
                recentCount++
            }
            idx = (idx - 1) and MASK
        }
        if (count == 0) return

        val fps = if (recentSum > 0L) ((recentCount.toDouble() * 1_000_000_000.0) / recentSum.toDouble()).roundToInt() else 0

        val slow1 = (count / 100).coerceAtLeast(1)
        val slow01 = (count / 1000).coerceAtLeast(1)
        val (sum1, sum01) = topSlowSums(scratch, count, slow1, slow01)
        val fps1 = if (sum1 > 0L) ((slow1.toDouble() * 1_000_000_000.0) / sum1.toDouble()).roundToInt() else 0
        val fps01 = if (sum01 > 0L) ((slow01.toDouble() * 1_000_000_000.0) / sum01.toDouble()).roundToInt() else 0

        currentFps = fps
        low1Fps = fps1
        low01Fps = fps01
        probePingIfDue()
        pingMs = readPing()
        if (pingMs > 0 && adm.ec.utils.ServerUtils.currentPing == 0) {
            adm.ec.utils.ServerUtils.onPing(pingMs)
        }
    }

    /** Computes (sum of slowest slow1 values, sum of slowest slow01 values) in O(N) using a bounded min-heap. */
    internal fun topSlowSums(values: LongArray, count: Int, slow1: Int, slow01: Int): Pair<Long, Long> {
        val k = slow1.coerceIn(1, count.coerceAtMost(topHeap.size))
        val k01 = slow01.coerceIn(1, k)
        val heap = topHeap
        for (i in 0 until k) {
            heap[i] = values[i]
        }
        // Build min-heap over heap[0 until k].
        for (i in (k ushr 1) - 1 downTo 0) {
            siftDown(heap, i, k)
        }
        for (i in k until count) {
            val v = values[i]
            if (v > heap[0]) {
                heap[0] = v
                siftDown(heap, 0, k)
            }
        }
        Arrays.sort(heap, 0, k)
        var sum1 = 0L
        for (i in 0 until k) sum1 += heap[i]
        var sum01 = 0L
        for (i in (k - k01) until k) sum01 += heap[i]
        return sum1 to sum01
    }

    private fun siftDown(heap: LongArray, start: Int, size: Int) {
        var idx = start
        val value = heap[idx]
        val half = size ushr 1
        while (idx < half) {
            var child = (idx shl 1) + 1
            var minVal = heap[child]
            val right = child + 1
            if (right < size && heap[right] < minVal) {
                child = right
                minVal = heap[right]
            }
            if (value <= minVal) break
            heap[idx] = minVal
            idx = child
        }
        heap[idx] = value
    }

    private fun probePingIfDue() {
        val mc = Minecraft.getInstance()
        val conn = mc.connection
        if (conn !== lastConn) {
            lastConn = conn
            rttMs = -1L
            rttAtMs = 0L
            lastVanillaPongMs = 0L
            lastVanillaProbeMs = 0L
            lastHypixelProbeMs = 0L
            hypixelPingSentMs = 0L
            vanillaMissed = 0
            adm.ec.utils.ServerUtils.reset()
        }
        if (conn == null || mc.player == null || mc.isLocalServer) return

        val now = System.currentTimeMillis()
        if (now - lastVanillaProbeMs >= VANILLA_PROBE_MS) {
            if (lastVanillaProbeMs > 0L && lastVanillaPongMs < lastVanillaProbeMs) {
                vanillaMissed++
            }
            lastVanillaProbeMs = now
            runCatching { conn.send(ServerboundPingRequestPacket(Util.getMillis())) }
        }
        // Fallback for proxies that drop vanilla PingRequest: use Hypixel Mod API ping (rate-limited, 5s interval).
        if (vanillaMissed >= 2 && now - lastHypixelProbeMs >= HYPIXEL_PROBE_MS && adm.line.Log.isHypixelHost(mc.currentServer?.ip)) {
            lastHypixelProbeMs = now
            hypixelPingSentMs = now
            runCatching { HypixelModAPI.getInstance().sendPacket(ServerboundPingPacket()) }
        }
    }

    private fun readPing(): Int {
        val mc = Minecraft.getInstance()
        if (mc.isLocalServer) return 0
        val nowMs = System.currentTimeMillis()
        if (rttMs >= 0L && nowMs - rttAtMs < 15_000L) return rttMs.toInt()
        val player = mc.player ?: return -1
        val conn = mc.connection ?: return -1
        val info = conn.getPlayerInfo(player.uuid) ?: return -1
        // Hypixel spoofs tab-list latency to 1ms for everyone; ignore it and wait for real RTT.
        val lat = info.latency
        return if (lat > 1) lat else -1
    }

    private fun bakeHud(c: Canvas, preview: Boolean): Pair<Int, Int> {
        val fps = if (preview) 3240 else currentFps
        val p1 = if (preview) 2610 else low1Fps
        val p01 = if (preview) 1980 else low01Fps
        val ping = if (preview) 36 else pingMs

        val rows = buildList {
            add("FPS" to fps.toString())
            add("1%" to p1.toString())
            add("0.1%" to p01.toString())
            if (showPing) add("Ping" to if (ping >= 0) "${ping}ms" else "--")
        }

        if (horizontal) {
            val padX = if (showBackground) 4 else 1
            val padY = if (showBackground) 2 else 0
            val itemGap = 6
            var w = padX
            for ((i, pair) in rows.withIndex()) {
                if (i > 0) w += itemGap
                w += c.width("${pair.first} ") + c.width(pair.second)
            }
            w += padX
            val h = padY * 2 + c.line
            if (showBackground) {
                c.fill(0, 0, w, h, BG)
                c.border(0, 0, w, h, BORDER)
            }
            var x = padX
            for ((i, pair) in rows.withIndex()) {
                if (i > 0) x += itemGap
                val lbl = "${pair.first} "
                c.text(lbl, x, padY, nameColor.value, shadow = false)
                x += c.width(lbl)
                c.text(pair.second, x, padY, valueColor.value, shadow = false)
                x += c.width(pair.second)
            }
            return w to h
        }

        val padX = if (showBackground) 6 else 1
        val padY = if (showBackground) 4 else 0
        val rowH = c.line + 2
        val gap = 10
        var maxLabel = 0
        var maxVal = 0
        for ((k, v) in rows) {
            val lw = c.width(k)
            val vw = c.width(v)
            if (lw > maxLabel) maxLabel = lw
            if (vw > maxVal) maxVal = vw
        }
        val w = padX * 2 + maxLabel + gap + maxVal
        val h = padY * 2 + rows.size * rowH - 2

        if (showBackground) {
            c.fill(0, 0, w, h, BG)
            c.border(0, 0, w, h, BORDER)
        }

        var y = padY
        for (pair in rows) {
            val (k, v) = pair
            c.text(k, padX, y, nameColor.value, shadow = false)
            val vw = c.width(v)
            c.text(v, w - padX - vw, y, valueColor.value, shadow = false)
            y += rowH
        }
        return w to h
    }

    private fun catColor(cat: Int): Int = when (cat) {
        PerfMonitor.CAT_NORMAL -> COL_NORMAL
        PerfMonitor.CAT_CHUNK -> COL_CHUNK
        PerfMonitor.CAT_NET_TICK -> COL_NET_TICK
        PerfMonitor.CAT_RENDER -> COL_RENDER
        PerfMonitor.CAT_PRESENT -> COL_PRESENT
        PerfMonitor.CAT_GC -> COL_GC
        else -> VALUE_COL
    }

    private fun fmtUsShort(us: Double): String = when {
        us >= 10_000.0 -> String.format("%.1fm", us / 1000.0)
        us >= 1_000.0 -> String.format("%.2fm", us / 1000.0)
        else -> "${us.roundToInt()}u"
    }

    private fun bakeMonitor(c: Canvas, preview: Boolean): Pair<Int, Int> {
        val snap = if (preview) null else PerfMonitor.snapshot
        val w = 264
        val padX = 6
        val padY = 5
        val rowH = c.line + 1

        val fps = snap?.fps ?: 3120
        val low1 = snap?.low1Fps ?: 2180
        val low01 = snap?.low01Fps ?: 940
        val medUs = snap?.medUs ?: 315
        val maxMs = snap?.maxMs ?: 2.4
        val alloc = snap?.allocMbSec ?: 42.5
        val gcCnt = snap?.gcCount ?: 1
        val gcWorst = snap?.gcWorstMs ?: 4L
        val heapU = snap?.heapUsedMb ?: 740
        val heapM = snap?.heapMaxMb ?: 4096
        val pkts = snap?.pktsPerSec ?: 620
        val chkQ = snap?.chkQueue ?: 0
        val visSec = snap?.visSections ?: 96
        val totSec = snap?.totSections ?: 240
        val ents = snap?.entities ?: 48

        val stages = snap?.stagesByImpact?.take(8) ?: listOf(
            PerfMonitor.StageSummary(PerfMonitor.ST_CHK_UP, "chk.up", PerfMonitor.CAT_CHUNK, 12.0, 95.0, 840.0, 1420.0),
            PerfMonitor.StageSummary(PerfMonitor.ST_PACKETS, "packets", PerfMonitor.CAT_NET_TICK, 28.0, 140.0, 410.0, 620.0),
            PerfMonitor.StageSummary(PerfMonitor.ST_SWAP, "swap", PerfMonitor.CAT_PRESENT, 85.0, 180.0, 320.0, 480.0),
            PerfMonitor.StageSummary(PerfMonitor.ST_RND_WORLD, "rnd.world", PerfMonitor.CAT_RENDER, 74.0, 120.0, 160.0, 210.0),
            PerfMonitor.StageSummary(PerfMonitor.ST_EXT_ENT, "ext.ent", PerfMonitor.CAT_RENDER, 42.0, 78.0, 125.0, 190.0),
            PerfMonitor.StageSummary(PerfMonitor.ST_RND_GUI, "rnd.gui", PerfMonitor.CAT_RENDER, 38.0, 65.0, 95.0, 140.0),
        )
        val topPkts = snap?.topPackets ?: listOf(
            PerfMonitor.PacketSummary("LevelChunkWithLight", 4, 1820, 940, 12, 5400, 940),
            PerfMonitor.PacketSummary("SetEntityData", 190, 980, 110, 820, 4100, 110),
            PerfMonitor.PacketSummary("MoveEntity\$PosRot", 240, 410, 45, 960, 1600, 45),
        )
        val recentSpikes = snap?.recentSpikes ?: listOf(
            PerfMonitor.SpikeView(0L, 2.4, "chk.up", PerfMonitor.CAT_CHUNK, "chk.up 1.4ms | packets 410us"),
            PerfMonitor.SpikeView(0L, 1.8, "packets", PerfMonitor.CAT_NET_TICK, "packets 1.1ms (LevelChunkWithLight 940us)"),
        )

        val graphH = 38
        val headerLines = 3
        val stageRows = stages.size + 1
        val pktRows = if (topPkts.isEmpty()) 0 else topPkts.size + 1
        val spikeRows = if (recentSpikes.isEmpty()) 0 else recentSpikes.size + 1

        var totalH = padY * 2 + headerLines * rowH + 4 + graphH + rowH + 4 + stageRows * rowH
        if (pktRows > 0) totalH += 5 + pktRows * rowH
        if (spikeRows > 0) totalH += 5 + spikeRows * rowH

        c.fill(0, 0, w, totalH, BG)
        c.border(0, 0, w, totalH, BORDER)

        var y = padY

        // Row 1: FPS / 1% / 0.1% / Med / Max (+ capture indicator)
        val titleLine = "FPS $fps  1% $low1  0.1% $low01"
        c.text(titleLine, padX, y, ACCENT_COL, shadow = true)
        val rightTop = if (snap?.capturing == true) "REC ${snap.captureRemainSec}s"
        else "med ${medUs}u  max ${String.format("%.1fm", maxMs)}"
        val rTopCol = if (snap?.capturing == true) COL_GC else LABEL_COL
        c.text(rightTop, w - padX - c.width(rightTop), y, rTopCol, shadow = true)
        y += rowH

        // Row 2: System / World telemetry
        val sysLeft = "Alloc ${String.format("%.0f", alloc)}M/s  GC $gcCnt(${gcWorst}m)  ${heapU}/${heapM}M"
        c.text(sysLeft, padX, y, LABEL_COL, shadow = true)
        val sysRight = "Pkt $pkts/s  Q$chkQ  S$visSec/$totSec  E$ents"
        c.text(sysRight, w - padX - c.width(sysRight), y, DIM_COL, shadow = true)
        y += rowH

        // Row 3: Dungeon Culling & Pacing telemetry
        val secPct = if (DungeonCull.lastSecOffered > 0) (DungeonCull.lastSecCulled * 100) / DungeonCull.lastSecOffered else 0
        val cullLeft = if (DungeonCull.inDungeonAny) {
            "Cull S-${secPct}%  E-${DungeonCull.lastEntCulled}  BE-${DungeonCull.lastBeCulled}  P-${DungeonCull.lastPartCulled}"
        } else {
            "Cull idle (not in dungeon)"
        }
        c.text(cullLeft, padX, y, if (DungeonCull.inDungeonAny) COL_CHUNK else DIM_COL, shadow = true)
        val paceRight = "Paced ${FramePacer.totalPacedChunks} (Q${FramePacer.currentDeferredQueue})"
        c.text(paceRight, w - padX - c.width(paceRight), y, DIM_COL, shadow = true)
        y += rowH + 3

        // Sparkline box (log-scaled 0..10ms so both 0.33ms and 6ms spikes read clearly!)
        val gx = padX
        val gw = w - padX * 2
        c.fill(gx, y, gw, graphH, BG_INNER)
        c.border(gx, y, gw, graphH, 0x33FFFFFF)

        // Subtle reference lines: 0.33ms (3000 FPS), 1.0ms (1000 FPS), 4.0ms (250 FPS)
        val y033 = y + graphH - msToGraphPx(0.33f, graphH)
        val y100 = y + graphH - msToGraphPx(1.0f, graphH)
        val y400 = y + graphH - msToGraphPx(4.0f, graphH)
        c.fill(gx + 1, y033, gw - 2, 1, 0x225EE698)
        c.fill(gx + 1, y100, gw - 2, 1, 0x28F5C26B)
        c.fill(gx + 1, y400, gw - 2, 1, 0x30FF5C6C)

        val plotW = gw - 2
        if (snap != null && snap.sparkLen > 0) {
            val len = snap.sparkLen
            for (px in 0 until plotW) {
                val idx = (px * len) / plotW
                val ms = snap.sparkMs[idx]
                val bh = msToGraphPx(ms, graphH - 2).coerceIn(1, graphH - 2)
                val col = catColor(snap.sparkCat[idx].toInt())
                c.fill(gx + 1 + px, y + graphH - 1 - bh, 1, bh, col)
            }
        } else {
            // Preview sparkline
            for (px in 0 until plotW) {
                val ms = when {
                    px == 62 -> 2.4f
                    px == 145 -> 1.8f
                    px % 19 == 0 -> 0.85f
                    else -> 0.32f + ((px * 7) % 10) * 0.015f
                }
                val bh = msToGraphPx(ms, graphH - 2).coerceIn(1, graphH - 2)
                val col = when {
                    px == 62 -> COL_CHUNK
                    px == 145 -> COL_NET_TICK
                    else -> COL_NORMAL
                }
                c.fill(gx + 1 + px, y + graphH - 1 - bh, 1, bh, col)
            }
        }
        // Reference labels on right edge of graph
        c.text("4m", gx + gw - 16, y400 - 3, 0x99FF5C6C.toInt(), shadow = false)
        c.text("1m", gx + gw - 16, y100 - 3, 0x99F5C26B.toInt(), shadow = false)
        y += graphH + 2

        // Legend row
        val legend = arrayOf(
            "norm" to COL_NORMAL,
            "chunk" to COL_CHUNK,
            "net/tk" to COL_NET_TICK,
            "rnd" to COL_RENDER,
            "pres" to COL_PRESENT,
            "GC" to COL_GC,
        )
        var lx = padX
        for ((name, col) in legend) {
            c.fill(lx, y + 2, 4, 4, col)
            c.text(name, lx + 6, y, DIM_COL, shadow = false)
            lx += 6 + c.width(name) + 6
        }
        y += rowH + 2

        // Stage Breakdown Table
        c.fill(padX, y - 1, w - padX * 2, 1, SEP)
        val colAvg = w - padX - 126
        val colP99 = w - padX - 84
        val col01 = w - padX - 42
        val colMax = w - padX
        c.text("Stage", padX, y + 1, LABEL_COL, shadow = true)
        drawRight(c, "avg", colAvg, y + 1, LABEL_COL)
        drawRight(c, "p99", colP99, y + 1, LABEL_COL)
        drawRight(c, "@0.1%", col01, y + 1, COL_NET_TICK)
        drawRight(c, "max", colMax, y + 1, LABEL_COL)
        y += rowH + 1

        for (st in stages) {
            c.fill(padX, y + 2, 3, 5, catColor(st.category))
            c.text(st.name, padX + 6, y, VALUE_COL, shadow = true)
            drawRight(c, fmtUsShort(st.avgUs), colAvg, y, LABEL_COL)
            drawRight(c, fmtUsShort(st.p99Us), colP99, y, LABEL_COL)
            val c01 = if (st.at01Us >= 500.0) COL_GC else if (st.at01Us >= 200.0) COL_NET_TICK else VALUE_COL
            drawRight(c, fmtUsShort(st.at01Us), col01, y, c01)
            drawRight(c, fmtUsShort(st.maxUs), colMax, y, DIM_COL)
            y += rowH
        }

        // Top Packets Table
        if (topPkts.isNotEmpty()) {
            y += 3
            c.fill(padX, y, w - padX * 2, 1, SEP)
            y += 2
            val pColRate = w - padX - 84
            val pColCpu = w - padX - 40
            val pColMax = w - padX
            c.text("Hot Packets", padX, y, LABEL_COL, shadow = true)
            drawRight(c, "/s", pColRate, y, LABEL_COL)
            drawRight(c, "cpu/s", pColCpu, y, LABEL_COL)
            drawRight(c, "max", pColMax, y, COL_NET_TICK)
            y += rowH
            for (p in topPkts) {
                val nm = if (p.name.length > 22) p.name.substring(0, 21) + "…" else p.name
                c.text(nm, padX, y, VALUE_COL, shadow = true)
                drawRight(c, p.perSec.toString(), pColRate, y, DIM_COL)
                drawRight(c, fmtUsShort(p.usPerSec.toDouble()), pColCpu, y, LABEL_COL)
                val mcCol = if (p.maxUs >= 500) COL_GC else if (p.maxUs >= 150) COL_NET_TICK else VALUE_COL
                drawRight(c, fmtUsShort(p.maxUs.toDouble()), pColMax, y, mcCol)
                y += rowH
            }
        }

        // Recent Worst Spikes
        if (recentSpikes.isNotEmpty()) {
            y += 3
            c.fill(padX, y, w - padX * 2, 1, SEP)
            y += 2
            c.text("Recent Spikes (/adm perf dump | capture)", padX, y, LABEL_COL, shadow = true)
            y += rowH
            for (sp in recentSpikes) {
                val col = catColor(sp.culpritCat)
                val msTxt = String.format("%.1fm", sp.frameMs)
                c.text(msTxt, padX, y, col, shadow = true)
                val maxChars = 36
                val det = if (sp.detail.length > maxChars) sp.detail.substring(0, maxChars - 1) + "…" else sp.detail
                c.text(det, padX + 32, y, VALUE_COL, shadow = true)
                y += rowH
            }
        }

        return w to totalH
    }

    private fun drawRight(c: Canvas, text: String, rightX: Int, y: Int, col: Int) {
        c.text(text, rightX - c.width(text), y, col, shadow = true)
    }

    private fun msToGraphPx(ms: Float, maxPx: Int): Int {
        if (ms <= 0f) return 0
        // Log scale: ln(1 + ms * 3) / ln(1 + 12 * 3) -> maps 0..12ms smoothly so 0.33ms, 1ms, 4ms, 12ms are all legible.
        val norm = (ln(1.0 + ms.coerceAtMost(12f) * 3.0) / ln(1.0 + 12.0 * 3.0)).coerceIn(0.0, 1.0)
        return (norm * maxPx).roundToInt()
    }
}
