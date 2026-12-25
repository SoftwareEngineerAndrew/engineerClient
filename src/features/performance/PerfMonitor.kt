package adm.features.performance

import com.mojang.blaze3d.systems.RenderSystem
import com.sun.management.GarbageCollectionNotificationInfo
import net.minecraft.client.Minecraft
import net.minecraft.network.protocol.Packet
import java.lang.management.ManagementFactory
import java.util.Arrays
import java.util.IdentityHashMap
import javax.management.NotificationEmitter
import javax.management.NotificationListener
import javax.management.openmbean.CompositeData
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Extensive, zero-allocation-per-frame performance monitor focused on 0.1% low spike attribution,
 * per-stage exclusive budgets, packet CPU/spike profiling, and GC/allocation telemetry.
 */
object PerfMonitor {
    // --- Raw measured timers (may nest; collapsed into 16 mutually exclusive leaf stages at endFrame) ---
    const val RAW_TICK = 0
    const val RAW_PACKETS = 1
    const val RAW_LIGHT = 2
    const val RAW_EXT_ALL = 3
    const val RAW_EXT_WORLD = 4
    const val RAW_EXT_ENT = 5
    const val RAW_EXT_BE = 6
    const val RAW_EXT_PART = 7
    const val RAW_RND_ALL = 8
    const val RAW_RND_WORLD = 9
    const val RAW_CHK_COMP = 10
    const val RAW_CHK_UP = 11
    const val RAW_CHK_PREP = 12
    const val RAW_RND_ENT = 13
    const val RAW_RND_BE = 14
    const val RAW_RND_GUI = 15
    const val RAW_RENDER_FRAME = 16
    private const val NUM_RAW = 17

    // --- 16 mutually exclusive leaf stages whose sum equals total frame time ---
    const val ST_TICK = 0
    const val ST_PACKETS = 1
    const val ST_LIGHT = 2
    const val ST_EXT_WORLD = 3
    const val ST_EXT_ENT = 4
    const val ST_EXT_BE = 5
    const val ST_EXT_PART = 6
    const val ST_EXT_GUI = 7
    const val ST_CHK_COMP = 8
    const val ST_CHK_UP = 9
    const val ST_CHK_PREP = 10
    const val ST_RND_ENT = 11
    const val ST_RND_BE = 12
    const val ST_RND_WORLD = 13
    const val ST_RND_GUI = 14
    const val ST_SWAP = 15
    const val ST_OTHER = 16
    const val NUM_STAGES = 17
    const val CULPRIT_GC = 17

    // Color category buckets for sparkline & legend
    const val CAT_NORMAL = 0
    const val CAT_CHUNK = 1
    const val CAT_NET_TICK = 2
    const val CAT_RENDER = 3
    const val CAT_PRESENT = 4
    const val CAT_GC = 5

    val STAGE_NAMES = arrayOf(
        "tick",
        "packets",
        "light",
        "ext.world",
        "ext.ent",
        "ext.be",
        "ext.part",
        "ext.gui",
        "chk.comp",
        "chk.up",
        "chk.prep",
        "rnd.ent",
        "rnd.be",
        "rnd.world",
        "rnd.gui",
        "swap",
        "other",
    )

    val STAGE_CATEGORY = intArrayOf(
        CAT_NET_TICK, // tick
        CAT_NET_TICK, // packets
        CAT_CHUNK,    // light
        CAT_RENDER,   // ext.world
        CAT_RENDER,   // ext.ent
        CAT_RENDER,   // ext.be
        CAT_RENDER,   // ext.part
        CAT_RENDER,   // ext.gui
        CAT_CHUNK,    // chk.comp
        CAT_CHUNK,    // chk.up
        CAT_CHUNK,    // chk.prep
        CAT_RENDER,   // rnd.ent
        CAT_RENDER,   // rnd.be
        CAT_RENDER,   // rnd.world
        CAT_RENDER,   // rnd.gui
        CAT_PRESENT,  // swap
        CAT_PRESENT,  // other
    )

    // Single volatile gate checked by all hooks (~0.3 ns predicted branch when off).
    @JvmField @Volatile var active: Boolean = false
    @JvmField @Volatile var renderThread: Thread? = null

    private const val RING_CAP = 4096
    private const val RING_MASK = RING_CAP - 1
    private const val WINDOW_NS = 2_500_000_000L
    private const val SNAPSHOT_INTERVAL_NS = 250_000_000L
    private const val SPARK_COLS = 180
    private const val SPIKE_CAP = 64

    // Active frame timing accumulators (render thread only)
    private val rawStart = LongArray(NUM_RAW)
    private val rawDepth = IntArray(NUM_RAW)
    private val rawAcc = LongArray(NUM_RAW)
    private var lightInTickNs = 0L
    private var lightInPacketsNs = 0L
    private var chkUpInCompNs = 0L
    private var frameStartNs = 0L
    private var framePrevStartNs = 0L
    private var framePktCount = 0
    private var frameSlowPktClass: Class<*>? = null
    private var frameSlowPktNs = 0L
    private var frameChunkUploads = 0

    // SoA ring buffer for rolling window (zero GC)
    private val ringFrameNs = LongArray(RING_CAP)
    private val ringStagesNs = LongArray(RING_CAP * NUM_STAGES)
    private val ringCulprit = ByteArray(RING_CAP)
    private val ringGcFlag = BooleanArray(RING_CAP)
    private var ringWrite = 0
    private var ringFilled = 0
    private var totalFrames = 0L

    // Scratch arrays reused at 4 Hz (zero alloc)
    private val scratchIdx = IntArray(RING_CAP)
    private val scratchVals = LongArray(RING_CAP)
    private val stageTmp = LongArray(NUM_STAGES)
    private var lastMedianNs = 500_000L
    private var lastSnapshotNs = 0L

    // Per-packet profiler (render thread only; IdentityHashMap avoids hashCode/equals)
    class PacketStat(val cls: Class<*>) {
        val simpleName: String = cleanPacketName(cls.simpleName)
        var winCount = 0
        var winTotalNs = 0L
        var winMaxNs = 0L
        var sesCount = 0L
        var sesTotalNs = 0L
        var sesMaxNs = 0L
    }

    private val packetStats = IdentityHashMap<Class<*>, PacketStat>(128)
    private var pktWinStartNs = System.nanoTime()
    private var pktWinCountTotal = 0
    private var pktPerSec = 0
    private var pktHandleStartNs = 0L

    // Pre-allocated spike ring buffer
    class SpikeRecord {
        var timestampMs = 0L
        var frameNs = 0L
        var culprit = 0
        var gcName = ""
        var gcMs = 0L
        var s1Idx = 0; var s1Ns = 0L
        var s2Idx = 0; var s2Ns = 0L
        var s3Idx = 0; var s3Ns = 0L
        var pktCount = 0
        var slowPktName = ""
        var slowPktNs = 0L
        var chkQueue = 0
        var visSections = 0
        var entities = 0
        var heapMb = 0
    }

    private val spikes = Array(SPIKE_CAP) { SpikeRecord() }
    private var spikeWrite = 0
    private var spikeCount = 0

    // Timed capture mode (/adm perf capture [s]) — records up to 65,536 frames without wraparound
    private const val CAPTURE_MAX = 65_536
    @Volatile var capturing: Boolean = false; private set
    private var captureEndNs = 0L
    private var captureStartMs = 0L
    private var captureFrameNs: LongArray? = null
    private var captureStagesNs: LongArray? = null
    private var captureGcFlag: BooleanArray? = null
    private var captureCount = 0
    private var onCaptureDone: ((String) -> Unit)? = null

    // GC & allocation rate telemetry
    @Volatile private var gcInstalled = false
    @Volatile private var pendingGcName = ""
    @Volatile private var pendingGcMs = 0L
    @Volatile private var pendingGcAtNs = 0L
    @Volatile private var sessionGcCount = 0
    @Volatile private var sessionGcTotalMs = 0L
    @Volatile private var sessionGcWorstMs = 0L
    @Volatile private var sessionGcLastName = ""
    private val gcByCollector = HashMap<String, GcCollectorStat>()

    class GcCollectorStat(val name: String) {
        var count = 0
        var totalMs = 0L
        var worstMs = 0L
    }

    private var threadMxBean: com.sun.management.ThreadMXBean? = null
    private var renderThreadId = -1L
    private var lastAllocBytes = -1L
    private var lastAllocPollNs = 0L
    @Volatile var allocMbPerSec: Double = 0.0; private set

    // Snapshot for HUD rendering (published at 4 Hz)
    class StageSummary(
        val idx: Int,
        val name: String,
        val category: Int,
        val avgUs: Double,
        val p99Us: Double,
        val at01Us: Double,
        val maxUs: Double,
    )

    class PacketSummary(
        val name: String,
        val perSec: Int,
        val usPerSec: Int,
        val maxUs: Int,
        val sesCount: Long,
        val sesTotalUs: Long,
        val sesMaxUs: Int,
    )

    class SpikeView(
        val timestampMs: Long,
        val frameMs: Double,
        val culpritName: String,
        val culpritCat: Int,
        val detail: String,
    )

    class Snapshot(
        val version: Long,
        val sampleCount: Int,
        val fps: Int,
        val low1Fps: Int,
        val low01Fps: Int,
        val medUs: Int,
        val p99Us: Int,
        val maxMs: Double,
        val allocMbSec: Double,
        val gcCount: Int,
        val gcWorstMs: Long,
        val heapUsedMb: Int,
        val heapMaxMb: Int,
        val pktsPerSec: Int,
        val chkQueue: Int,
        val freeBufs: Int,
        val visSections: Int,
        val totSections: Int,
        val entities: Int,
        val particles: String,
        val stagesByImpact: List<StageSummary>,
        val allStages: List<StageSummary>,
        val topPackets: List<PacketSummary>,
        val recentSpikes: List<SpikeView>,
        val sparkMs: FloatArray,
        val sparkCat: ByteArray,
        val sparkLen: Int,
        val capturing: Boolean,
        val captureRemainSec: Int,
    )

    @Volatile var snapshot: Snapshot? = null; private set
    private var snapshotVersion = 0L

    fun syncActive(enabled: Boolean) {
        val want = enabled || capturing
        if (want && !gcInstalled) installGcWatcher()
        active = want
    }

    private fun installGcWatcher() {
        synchronized(this) {
            if (gcInstalled) return
            gcInstalled = true
            runCatching {
                val tb = ManagementFactory.getThreadMXBean()
                if (tb is com.sun.management.ThreadMXBean && tb.isThreadAllocatedMemorySupported) {
                    if (!tb.isThreadAllocatedMemoryEnabled) tb.isThreadAllocatedMemoryEnabled = true
                    threadMxBean = tb
                }
            }
            runCatching {
                val listener = NotificationListener { notif, _ ->
                    if (notif.type == GarbageCollectionNotificationInfo.GARBAGE_COLLECTION_NOTIFICATION) {
                        val info = GarbageCollectionNotificationInfo.from(notif.userData as CompositeData)
                        val dur = info.gcInfo.duration
                        val isConcurrentCycle = info.gcName.contains("Cycles", true)
                        synchronized(gcByCollector) {
                            val st = gcByCollector.getOrPut(info.gcName) { GcCollectorStat(info.gcName) }
                            st.count++
                            st.totalMs += dur
                            if (dur > st.worstMs) st.worstMs = dur
                        }
                        if (!isConcurrentCycle) {
                            val name = shortenGcName(info.gcName)
                            pendingGcName = name
                            pendingGcMs = max(pendingGcMs, dur)
                            pendingGcAtNs = System.nanoTime()
                            sessionGcCount++
                            sessionGcTotalMs += dur
                            if (dur > sessionGcWorstMs) sessionGcWorstMs = dur
                            sessionGcLastName = name
                        }
                    }
                }
                for (gc in ManagementFactory.getGarbageCollectorMXBeans()) {
                    if (gc is NotificationEmitter) {
                        gc.addNotificationListener(listener, null, null)
                    }
                }
            }
        }
    }

    // --- Hot-path frame hooks (zero allocations) ---

    @JvmStatic
    fun onFrameStart() {
        val t = Thread.currentThread()
        if (renderThread !== t) {
            renderThread = t
            renderThreadId = t.threadId()
        }
        val now = System.nanoTime()
        if (!active) {
            framePrevStartNs = now
            return
        }
        if (frameStartNs != 0L) {
            commitFrame(now)
        }
        frameStartNs = now
        framePrevStartNs = now
        Arrays.fill(rawAcc, 0L)
        Arrays.fill(rawDepth, 0)
        lightInTickNs = 0L
        lightInPacketsNs = 0L
        chkUpInCompNs = 0L
        framePktCount = 0
        frameSlowPktClass = null
        frameSlowPktNs = 0L
        frameChunkUploads = 0
    }

    @JvmStatic
    fun beginStage(id: Int) {
        if (!active) return
        if (id == RAW_LIGHT && Thread.currentThread() !== renderThread) return
        val d = rawDepth[id]
        rawDepth[id] = d + 1
        if (d == 0) {
            rawStart[id] = System.nanoTime()
        }
    }

    @JvmStatic
    fun endStage(id: Int) {
        if (!active) return
        if (id == RAW_LIGHT && Thread.currentThread() !== renderThread) return
        val d = rawDepth[id]
        if (d <= 0) return
        rawDepth[id] = d - 1
        if (d == 1) {
            val dt = System.nanoTime() - rawStart[id]
            if (dt > 0L) {
                rawAcc[id] += dt
                if (id == RAW_LIGHT) {
                    if (rawDepth[RAW_TICK] > 0) lightInTickNs += dt
                    else if (rawDepth[RAW_PACKETS] > 0) lightInPacketsNs += dt
                } else if (id == RAW_CHK_UP) {
                    frameChunkUploads++
                    if (rawDepth[RAW_CHK_COMP] > 0) chkUpInCompNs += dt
                }
            }
        }
    }

    @JvmStatic
    fun beginPacket() {
        if (!active) return
        pktHandleStartNs = System.nanoTime()
    }

    @JvmStatic
    fun endPacket(packet: Packet<*>) {
        if (!active) return
        val t0 = pktHandleStartNs
        if (t0 == 0L) return
        pktHandleStartNs = 0L
        val dt = System.nanoTime() - t0
        if (dt < 0L) return

        framePktCount++
        pktWinCountTotal++
        val cls: Class<*> = packet.javaClass
        if (dt > frameSlowPktNs) {
            frameSlowPktNs = dt
            frameSlowPktClass = cls
        }
        var st = packetStats[cls]
        if (st == null) {
            st = PacketStat(cls)
            packetStats[cls] = st
        }
        st.winCount++
        st.winTotalNs += dt
        if (dt > st.winMaxNs) st.winMaxNs = dt
        st.sesCount++
        st.sesTotalNs += dt
        if (dt > st.sesMaxNs) st.sesMaxNs = dt
    }

    private fun commitFrame(nowNs: Long) {
        val dt = nowNs - frameStartNs
        // Ignore alt-tab / pause stalls > 2s
        if (dt <= 0L || dt > 2_000_000_000L) {
            frameStartNs = 0L
            return
        }

        // Collapse raw nested timers into 16 mutually exclusive leaf stages
        val sTick = max(0L, rawAcc[RAW_TICK] - lightInTickNs)
        val sPkts = max(0L, rawAcc[RAW_PACKETS] - lightInPacketsNs)
        val sLight = rawAcc[RAW_LIGHT]
        val sExtEnt = rawAcc[RAW_EXT_ENT]
        val sExtBe = rawAcc[RAW_EXT_BE]
        val sExtPart = rawAcc[RAW_EXT_PART]
        val sExtWorld = max(0L, rawAcc[RAW_EXT_WORLD] - sExtEnt - sExtBe - sExtPart)
        val sExtGui = max(0L, rawAcc[RAW_EXT_ALL] - rawAcc[RAW_EXT_WORLD])
        val sChkUp = rawAcc[RAW_CHK_UP]
        val sChkComp = max(0L, rawAcc[RAW_CHK_COMP] - chkUpInCompNs)
        val sChkPrep = rawAcc[RAW_CHK_PREP]
        val sRndEnt = rawAcc[RAW_RND_ENT]
        val sRndBe = rawAcc[RAW_RND_BE]
        val chkUpOutsideComp = max(0L, sChkUp - chkUpInCompNs)
        val sRndWorld = max(0L, rawAcc[RAW_RND_WORLD] - rawAcc[RAW_CHK_COMP] - chkUpOutsideComp - sChkPrep - sRndEnt - sRndBe)
        val sRndGui = rawAcc[RAW_RND_GUI]

        stageTmp[ST_TICK] = sTick
        stageTmp[ST_PACKETS] = sPkts
        stageTmp[ST_LIGHT] = sLight
        stageTmp[ST_EXT_WORLD] = sExtWorld
        stageTmp[ST_EXT_ENT] = sExtEnt
        stageTmp[ST_EXT_BE] = sExtBe
        stageTmp[ST_EXT_PART] = sExtPart
        stageTmp[ST_EXT_GUI] = sExtGui
        stageTmp[ST_CHK_COMP] = sChkComp
        stageTmp[ST_CHK_UP] = sChkUp
        stageTmp[ST_CHK_PREP] = sChkPrep
        stageTmp[ST_RND_ENT] = sRndEnt
        stageTmp[ST_RND_BE] = sRndBe
        stageTmp[ST_RND_WORLD] = sRndWorld
        stageTmp[ST_RND_GUI] = sRndGui
        val sSwap = max(0L, rawAcc[RAW_RENDER_FRAME] - rawAcc[RAW_EXT_ALL] - rawAcc[RAW_RND_ALL])
        stageTmp[ST_SWAP] = sSwap

        var accounted = 0L
        for (i in 0 until ST_OTHER) accounted += stageTmp[i]
        stageTmp[ST_OTHER] = max(0L, dt - accounted)

        // Check whether a GC notification overlapped this frame
        val gcAt = pendingGcAtNs
        var gcHit = false
        var gcMs = 0L
        var gcName = ""
        if (gcAt != 0L && gcAt >= frameStartNs - 2_000_000L && gcAt <= nowNs + 2_000_000L) {
            gcHit = true
            gcMs = pendingGcMs
            gcName = pendingGcName
            pendingGcAtNs = 0L
            pendingGcMs = 0L
        }

        // Identify primary culprit stage
        var maxIdx = ST_SWAP
        var maxVal = -1L
        for (i in 0 until NUM_STAGES) {
            if (stageTmp[i] > maxVal) {
                maxVal = stageTmp[i]
                maxIdx = i
            }
        }
        val culprit = if (gcHit && gcMs * 1_000_000L >= dt / 3L) CULPRIT_GC else maxIdx

        // Store into rolling SoA ring buffer
        val slot = ringWrite
        ringFrameNs[slot] = dt
        ringCulprit[slot] = culprit.toByte()
        ringGcFlag[slot] = gcHit
        val base = slot * NUM_STAGES
        System.arraycopy(stageTmp, 0, ringStagesNs, base, NUM_STAGES)
        ringWrite = (slot + 1) and RING_MASK
        if (ringFilled < RING_CAP) ringFilled++
        totalFrames++

        // Store into timed capture buffer if capturing
        if (capturing) {
            val cf = captureFrameNs
            val cs = captureStagesNs
            val cg = captureGcFlag
            if (cf != null && cs != null && cg != null && captureCount < CAPTURE_MAX) {
                val ci = captureCount++
                cf[ci] = dt
                cg[ci] = gcHit
                System.arraycopy(stageTmp, 0, cs, ci * NUM_STAGES, NUM_STAGES)
            }
            if (nowNs >= captureEndNs || captureCount >= CAPTURE_MAX) {
                finishCapture()
            }
        }

        // Adaptive spike detector for Spike Tape (triggers even when VSync/monitor caps median)
        val spikeThresh = max(2_000_000L, minOf((lastMedianNs * 5L) / 2L, lastMedianNs + 4_000_000L))
        if (dt >= spikeThresh || (gcHit && gcMs >= 2L)) {
            recordSpike(dt, culprit, gcName, gcMs)
        }

        // Refresh rolling HUD snapshot at 4 Hz
        if (nowNs - lastSnapshotNs >= SNAPSHOT_INTERVAL_NS) {
            lastSnapshotNs = nowNs
            pollAllocRate(nowNs)
            recomputeSnapshot(nowNs)
        }
    }

    private fun recordSpike(dt: Long, culprit: Int, gcName: String, gcMs: Long) {
        val rec = spikes[spikeWrite]
        spikeWrite = (spikeWrite + 1) % SPIKE_CAP
        if (spikeCount < SPIKE_CAP) spikeCount++

        rec.timestampMs = System.currentTimeMillis()
        rec.frameNs = dt
        rec.culprit = culprit
        rec.gcName = gcName
        rec.gcMs = gcMs
        rec.pktCount = framePktCount
        rec.slowPktName = frameSlowPktClass?.let { cleanPacketName(it.simpleName) } ?: ""
        rec.slowPktNs = frameSlowPktNs

        // Find top 3 stages in this frame without allocating
        var i1 = 0; var v1 = -1L
        var i2 = 0; var v2 = -1L
        var i3 = 0; var v3 = -1L
        for (i in 0 until NUM_STAGES) {
            val v = stageTmp[i]
            if (v > v1) {
                i3 = i2; v3 = v2
                i2 = i1; v2 = v1
                i1 = i; v1 = v
            } else if (v > v2) {
                i3 = i2; v3 = v2
                i2 = i; v2 = v
            } else if (v > v3) {
                i3 = i; v3 = v
            }
        }
        rec.s1Idx = i1; rec.s1Ns = v1
        rec.s2Idx = i2; rec.s2Ns = v2
        rec.s3Idx = i3; rec.s3Ns = v3

        val mc = Minecraft.getInstance()
        val lr = mc.levelRenderer
        rec.chkQueue = runCatching { lr.sectionRenderDispatcher()?.compileQueueSize ?: 0 }.getOrDefault(0)
        rec.visSections = runCatching { mc.levelExtractor.countRenderedSections() }.getOrDefault(0)
        rec.entities = runCatching { mc.level?.entityCount ?: 0 }.getOrDefault(0)
        val rt = Runtime.getRuntime()
        rec.heapMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).toInt()
    }

    private fun pollAllocRate(nowNs: Long) {
        val tb = threadMxBean ?: return
        val tid = renderThreadId
        if (tid < 0L) return
        val cur = runCatching { tb.getThreadAllocatedBytes(tid) }.getOrDefault(-1L)
        if (cur < 0L) return
        if (lastAllocBytes >= 0L && nowNs > lastAllocPollNs) {
            val deltaB = cur - lastAllocBytes
            val deltaS = (nowNs - lastAllocPollNs) / 1_000_000_000.0
            if (deltaB >= 0L && deltaS > 0.05) {
                val instant = (deltaB / (1024.0 * 1024.0)) / deltaS
                allocMbPerSec = if (allocMbPerSec == 0.0) instant else allocMbPerSec * 0.6 + instant * 0.4
            }
        }
        lastAllocBytes = cur
        lastAllocPollNs = nowNs
    }

    private fun recomputeSnapshot(nowNs: Long) {
        val n = ringFilled
        if (n <= 0) return

        // Collect frames within last WINDOW_NS (newest -> oldest)
        var count = 0
        var sumNs = 0L
        var idx = (ringWrite - 1) and RING_MASK
        while (count < n) {
            val dt = ringFrameNs[idx]
            if (count > 0 && sumNs + dt > WINDOW_NS) break
            scratchIdx[count] = idx
            scratchVals[count] = dt
            sumNs += dt
            count++
            idx = (idx - 1) and RING_MASK
        }
        if (count == 0) return

        // Build 180-column worst-of-bucket sparkline (left = oldest, right = newest)
        val sparkCols = minOf(SPARK_COLS, count)
        val sparkMs = FloatArray(sparkCols)
        val sparkCat = ByteArray(sparkCols)
        for (col in 0 until sparkCols) {
            // Map col 0..sparkCols-1 to oldest..newest in scratchIdx (which is newest..oldest)
            val fromOld = (col * count) / sparkCols
            val toOld = max(fromOld + 1, ((col + 1) * count) / sparkCols)
            var worstDt = 0L
            var worstSlot = scratchIdx[count - 1 - fromOld]
            for (k in fromOld until toOld) {
                val slot = scratchIdx[count - 1 - k]
                val dt = ringFrameNs[slot]
                if (dt > worstDt) {
                    worstDt = dt
                    worstSlot = slot
                }
            }
            sparkMs[col] = (worstDt / 1_000_000.0).toFloat()
            val c = ringCulprit[worstSlot].toInt()
            val cat = when {
                ringGcFlag[worstSlot] || c == CULPRIT_GC -> CAT_GC
                worstDt < 1_000_000L -> CAT_NORMAL
                c in 0 until NUM_STAGES -> STAGE_CATEGORY[c]
                else -> CAT_PRESENT
            }
            sparkCat[col] = cat.toByte()
        }

        // Frame-time percentiles (sort scratchVals ascending)
        Arrays.sort(scratchVals, 0, count)
        val medNs = scratchVals[count / 2]
        lastMedianNs = medNs
        val p99Ns = scratchVals[((count - 1) * 99) / 100]
        val maxNs = scratchVals[count - 1]

        val fps = if (sumNs > 0L) ((count.toDouble() * 1e9) / sumNs.toDouble()).roundToInt() else 0
        val slow1 = max(1, count / 100)
        var sum1 = 0L
        for (i in (count - slow1) until count) sum1 += scratchVals[i]
        val low1 = if (sum1 > 0L) ((slow1.toDouble() * 1e9) / sum1.toDouble()).roundToInt() else 0

        val slow01 = max(1, ceil(count * 0.001).toInt())
        val thresh01Ns = scratchVals[count - slow01]
        var sum01 = 0L
        for (i in (count - slow01) until count) sum01 += scratchVals[i]
        val low01 = if (sum01 > 0L) ((slow01.toDouble() * 1e9) / sum01.toDouble()).roundToInt() else 0

        // Compute per-stage avg, p99, @0.1% (mean specifically during worst 0.1% frames!), and max
        val allStages = ArrayList<StageSummary>(NUM_STAGES)
        for (s in 0 until NUM_STAGES) {
            var sSum = 0L
            var s01Sum = 0L
            var s01Cnt = 0
            for (k in 0 until count) {
                val slot = scratchIdx[k]
                val v = ringStagesNs[slot * NUM_STAGES + s]
                scratchVals[k] = v
                sSum += v
                if (ringFrameNs[slot] >= thresh01Ns) {
                    s01Sum += v
                    s01Cnt++
                }
            }
            Arrays.sort(scratchVals, 0, count)
            val sAvgUs = (sSum.toDouble() / count.toDouble()) / 1000.0
            val sP99Us = scratchVals[((count - 1) * 99) / 100] / 1000.0
            val sMaxUs = scratchVals[count - 1] / 1000.0
            val sAt01Us = if (s01Cnt > 0) (s01Sum.toDouble() / s01Cnt.toDouble()) / 1000.0 else 0.0
            allStages += StageSummary(s, STAGE_NAMES[s], STAGE_CATEGORY[s], sAvgUs, sP99Us, sAt01Us, sMaxUs)
        }
        val stagesByImpact = allStages.sortedByDescending { it.at01Us * 2.0 + it.avgUs }

        // Packet stats rolling window (rotate every ~2s)
        val pktElapsedSec = max(0.25, (nowNs - pktWinStartNs) / 1e9)
        pktPerSec = (pktWinCountTotal / pktElapsedSec).roundToInt()
        val topPackets = packetStats.values
            .filter { it.winCount > 0 || it.sesMaxNs > 0L }
            .sortedByDescending { it.winMaxNs + (it.winTotalNs / max(1.0, pktElapsedSec)).toLong() }
            .take(5)
            .map { st ->
                PacketSummary(
                    name = st.simpleName,
                    perSec = (st.winCount / pktElapsedSec).roundToInt(),
                    usPerSec = ((st.winTotalNs / 1000.0) / pktElapsedSec).roundToInt(),
                    maxUs = (st.winMaxNs / 1000L).toInt(),
                    sesCount = st.sesCount,
                    sesTotalUs = st.sesTotalNs / 1000L,
                    sesMaxUs = (st.sesMaxNs / 1000L).toInt(),
                )
            }
        if (nowNs - pktWinStartNs >= 2_500_000_000L) {
            pktWinStartNs = nowNs
            pktWinCountTotal = 0
            for (st in packetStats.values) {
                st.winCount = 0
                st.winTotalNs = 0L
                st.winMaxNs = 0L
            }
        }

        // Recent spikes (newest 4)
        val recentSpikes = ArrayList<SpikeView>(4)
        val takeSpikes = minOf(4, spikeCount)
        for (i in 0 until takeSpikes) {
            val sIdx = (spikeWrite - 1 - i + SPIKE_CAP) % SPIKE_CAP
            val r = spikes[sIdx]
            recentSpikes += formatSpikeView(r)
        }

        // World / JVM counters
        val mc = Minecraft.getInstance()
        val lr = mc.levelRenderer
        val chkQueue = runCatching { lr.sectionRenderDispatcher()?.compileQueueSize ?: 0 }.getOrDefault(0)
        val freeBufs = runCatching { lr.sectionRenderDispatcher()?.freeBufferCount ?: 0 }.getOrDefault(0)
        val visSec = runCatching { mc.levelExtractor.countRenderedSections() }.getOrDefault(0)
        val totSec = runCatching { mc.levelExtractor.totalSections().roundToInt() }.getOrDefault(0)
        val entities = runCatching { mc.level?.entityCount ?: 0 }.getOrDefault(0)
        val particles = runCatching { mc.particleEngine.countParticles() }.getOrDefault("0")
        val rt = Runtime.getRuntime()
        val usedMb = ((rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)).toInt()
        val maxMb = (rt.maxMemory() / (1024L * 1024L)).toInt()
        val capRemain = if (capturing) max(0, ((captureEndNs - nowNs) / 1_000_000_000L).toInt() + 1) else 0

        snapshotVersion++
        snapshot = Snapshot(
            version = snapshotVersion,
            sampleCount = count,
            fps = fps,
            low1Fps = low1,
            low01Fps = low01,
            medUs = (medNs / 1000L).toInt(),
            p99Us = (p99Ns / 1000L).toInt(),
            maxMs = maxNs / 1_000_000.0,
            allocMbSec = allocMbPerSec,
            gcCount = sessionGcCount,
            gcWorstMs = sessionGcWorstMs,
            heapUsedMb = usedMb,
            heapMaxMb = maxMb,
            pktsPerSec = pktPerSec,
            chkQueue = chkQueue,
            freeBufs = freeBufs,
            visSections = visSec,
            totSections = totSec,
            entities = entities,
            particles = particles,
            stagesByImpact = stagesByImpact,
            allStages = allStages,
            topPackets = topPackets,
            recentSpikes = recentSpikes,
            sparkMs = sparkMs,
            sparkCat = sparkCat,
            sparkLen = sparkCols,
            capturing = capturing,
            captureRemainSec = capRemain,
        )
    }

    private fun formatSpikeView(r: SpikeRecord): SpikeView {
        val frameMs = r.frameNs / 1_000_000.0
        val culpritName: String
        val culpritCat: Int
        val detail: String
        if (r.culprit == CULPRIT_GC) {
            culpritName = "GC"
            culpritCat = CAT_GC
            detail = "${r.gcName} ${r.gcMs}ms"
        } else {
            val cIdx = r.culprit.coerceIn(0, NUM_STAGES - 1)
            culpritName = STAGE_NAMES[cIdx]
            culpritCat = STAGE_CATEGORY[cIdx]
            val sb = StringBuilder(48)
            sb.append(STAGE_NAMES[r.s1Idx]).append(' ').append(fmtShortDur(r.s1Ns))
            if (r.s2Ns >= 150_000L) {
                sb.append(" | ").append(STAGE_NAMES[r.s2Idx]).append(' ').append(fmtShortDur(r.s2Ns))
            }
            if (r.culprit == ST_PACKETS && r.slowPktName.isNotEmpty()) {
                sb.append(" (").append(r.slowPktName).append(' ').append(fmtShortDur(r.slowPktNs)).append(')')
            } else if ((r.culprit == ST_CHK_COMP || r.culprit == ST_CHK_UP) && r.chkQueue > 0) {
                sb.append(" (Q=").append(r.chkQueue).append(')')
            }
            detail = sb.toString()
        }
        return SpikeView(r.timestampMs, frameMs, culpritName, culpritCat, detail)
    }

    private fun fmtShortDur(ns: Long): String {
        val us = ns / 1000.0
        return if (us >= 1000.0) String.format("%.1fms", us / 1000.0) else "${us.roundToInt()}us"
    }

    // --- Control & Export API ---

    fun reset() {
        ringWrite = 0
        ringFilled = 0
        totalFrames = 0L
        spikeWrite = 0
        spikeCount = 0
        packetStats.clear()
        pktWinStartNs = System.nanoTime()
        pktWinCountTotal = 0
        pktPerSec = 0
        sessionGcCount = 0
        sessionGcTotalMs = 0L
        sessionGcWorstMs = 0L
        sessionGcLastName = ""
        synchronized(gcByCollector) { gcByCollector.clear() }
        snapshot = null
        snapshotVersion++
    }

    fun startCapture(seconds: Int, onDone: (String) -> Unit) {
        val clamped = seconds.coerceIn(2, 120)
        if (!gcInstalled) installGcWatcher()
        reset()
        captureFrameNs = LongArray(CAPTURE_MAX)
        captureStagesNs = LongArray(CAPTURE_MAX * NUM_STAGES)
        captureGcFlag = BooleanArray(CAPTURE_MAX)
        captureCount = 0
        captureStartMs = System.currentTimeMillis()
        captureEndNs = System.nanoTime() + clamped.toLong() * 1_000_000_000L
        onCaptureDone = onDone
        capturing = true
        active = true
    }

    fun stopCapture(): Boolean {
        if (!capturing) return false
        finishCapture()
        return true
    }

    private fun finishCapture() {
        val frames = captureFrameNs
        val stages = captureStagesNs
        val gcFlags = captureGcFlag
        val count = captureCount
        val startMs = captureStartMs
        val cb = onCaptureDone

        capturing = false
        captureFrameNs = null
        captureStagesNs = null
        captureGcFlag = null
        captureCount = 0
        onCaptureDone = null
        syncActive(Performance.enabled && Performance.performanceMonitor)

        if (frames != null && stages != null && gcFlags != null && count > 0) {
            val report = PerfReport.writeReport(
                frames = frames,
                stages = stages,
                gcFlags = gcFlags,
                count = count,
                durationMs = max(1L, System.currentTimeMillis() - startMs),
                packets = snapshotAllPacketStats(),
                spikes = snapshotAllSpikes(),
                gcStats = snapshotGcStats(),
                allocMbSec = allocMbPerSec,
                sourceLabel = "capture (${count} frames)",
            )
            cb?.invoke(report)
        } else {
            cb?.invoke("No frames captured.")
        }
    }

    fun dumpRollingReport(): String {
        val n = ringFilled
        if (n <= 0) return "No performance samples yet — enable performance monitor or run /adm perf capture."
        val frames = LongArray(n)
        val stages = LongArray(n * NUM_STAGES)
        val gcFlags = BooleanArray(n)
        var sumNs = 0L
        val oldest = if (ringFilled < RING_CAP) 0 else ringWrite
        for (i in 0 until n) {
            val slot = (oldest + i) and RING_MASK
            val dt = ringFrameNs[slot]
            frames[i] = dt
            gcFlags[i] = ringGcFlag[slot]
            sumNs += dt
            System.arraycopy(ringStagesNs, slot * NUM_STAGES, stages, i * NUM_STAGES, NUM_STAGES)
        }
        return PerfReport.writeReport(
            frames = frames,
            stages = stages,
            gcFlags = gcFlags,
            count = n,
            durationMs = max(1L, sumNs / 1_000_000L),
            packets = snapshotAllPacketStats(),
            spikes = snapshotAllSpikes(),
            gcStats = snapshotGcStats(),
            allocMbSec = allocMbPerSec,
            sourceLabel = "rolling ($n frames)",
        )
    }

    private fun snapshotAllPacketStats(): List<PacketStat> = packetStats.values.toList()

    private fun snapshotAllSpikes(): List<SpikeRecord> {
        val list = ArrayList<SpikeRecord>(spikeCount)
        for (i in 0 until spikeCount) {
            val sIdx = (spikeWrite - 1 - i + SPIKE_CAP) % SPIKE_CAP
            list += spikes[sIdx]
        }
        return list.sortedByDescending { it.frameNs }
    }

    private fun snapshotGcStats(): List<GcCollectorStat> = synchronized(gcByCollector) {
        gcByCollector.values.toList()
    }

    fun gpuSummary(): String = runCatching {
        val info = RenderSystem.getDevice().deviceInfo
        "${info.backendName()} | ${info.name()} (${info.driverInfo()})"
    }.getOrDefault("unknown")

    fun presentModeSummary(): String = runCatching {
        val surf = Minecraft.getInstance().windowSurface()
        val cur = surf.currentConfiguration().map { it.presentMode().name }.orElse("UNSET")
        val sup = surf.supportedPresentModes().joinToString(",") { it.name }
        "$cur [$sup]"
    }.getOrDefault("unknown")

    private fun cleanPacketName(raw: String): String {
        var s = raw
        if (s.startsWith("Clientbound")) s = s.substring("Clientbound".length)
        else if (s.startsWith("Serverbound")) s = s.substring("Serverbound".length)
        if (s.endsWith("Packet")) s = s.substring(0, s.length - "Packet".length)
        return s.ifEmpty { raw }
    }

    private fun shortenGcName(raw: String): String = when {
        raw.contains("Young", true) -> "Young"
        raw.contains("Old", true) -> "Old"
        raw.contains("ZGC", true) -> "ZGC"
        raw.contains("Shenandoah", true) -> "Shen"
        else -> raw.take(12)
    }
}
