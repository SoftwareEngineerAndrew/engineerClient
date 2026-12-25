package adm.features.performance

import adm.line.Rooms
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import net.fabricmc.loader.api.FabricLoader
import net.minecraft.client.Minecraft
import java.lang.management.ManagementFactory
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Arrays
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Exports comprehensive Markdown + JSON profiling reports to `<gameDir>/adm/perf/`
 * focused on 0.1% low attribution, chunk-load spikes, packet cost, and GC pauses.
 */
object PerfReport {
    private val TS_FMT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")
    private val GSON = GsonBuilder().setPrettyPrinting().create()

    fun writeReport(
        frames: LongArray,
        stages: LongArray,
        gcFlags: BooleanArray,
        count: Int,
        durationMs: Long,
        packets: List<PerfMonitor.PacketStat>,
        spikes: List<PerfMonitor.SpikeRecord>,
        gcStats: List<PerfMonitor.GcCollectorStat>,
        allocMbSec: Double,
        sourceLabel: String,
    ): String {
        val dir = FabricLoader.getInstance().gameDir.resolve("adm/perf")
        runCatching { Files.createDirectories(dir) }
        val stamp = LocalDateTime.now().format(TS_FMT)
        val mdPath = dir.resolve("perf-$stamp.md")
        val jsonPath = dir.resolve("perf-$stamp.json")

        val sortedFrames = frames.copyOf(count)
        Arrays.sort(sortedFrames)

        var totalNs = 0L
        var gcFrameCount = 0
        for (i in 0 until count) {
            totalNs += frames[i]
            if (gcFlags[i]) gcFrameCount++
        }
        val avgNs = totalNs.toDouble() / count.toDouble()
        val avgFps = if (avgNs > 0.0) (1e9 / avgNs).roundToInt() else 0

        val p50Ns = sortedFrames[pctIdx(count, 50.0)]
        val p90Ns = sortedFrames[pctIdx(count, 90.0)]
        val p95Ns = sortedFrames[pctIdx(count, 95.0)]
        val p99Ns = sortedFrames[pctIdx(count, 99.0)]
        val p995Ns = sortedFrames[pctIdx(count, 99.5)]
        val p999Ns = sortedFrames[pctIdx(count, 99.9)]
        val maxNs = sortedFrames[count - 1]
        val minNs = sortedFrames[0]

        val slow1 = max(1, count / 100)
        var sum1 = 0L
        for (i in (count - slow1) until count) sum1 += sortedFrames[i]
        val low1Fps = if (sum1 > 0L) ((slow1 * 1e9) / sum1).roundToInt() else 0

        val slow01 = max(1, ceil(count * 0.001).toInt())
        val thresh01Ns = sortedFrames[count - slow01]
        var sum01 = 0L
        for (i in (count - slow01) until count) sum01 += sortedFrames[i]
        val low01Fps = if (sum01 > 0L) ((slow01 * 1e9) / sum01).roundToInt() else 0
        val avg01Us = (sum01.toDouble() / slow01.toDouble()) / 1000.0

        data class StageRow(
            val idx: Int,
            val name: String,
            val avgUs: Double,
            val p50Us: Double,
            val p95Us: Double,
            val p99Us: Double,
            val at01Us: Double,
            val maxUs: Double,
            val pctAvg: Double,
            val pct01: Double,
        )

        val stageRows = ArrayList<StageRow>(PerfMonitor.NUM_STAGES)
        val colScratch = LongArray(count)
        for (s in 0 until PerfMonitor.NUM_STAGES) {
            var sSum = 0L
            var s01Sum = 0L
            var s01Cnt = 0
            for (i in 0 until count) {
                val v = stages[i * PerfMonitor.NUM_STAGES + s]
                colScratch[i] = v
                sSum += v
                if (frames[i] >= thresh01Ns) {
                    s01Sum += v
                    s01Cnt++
                }
            }
            Arrays.sort(colScratch)
            val sAvgUs = (sSum.toDouble() / count.toDouble()) / 1000.0
            val sAt01Us = if (s01Cnt > 0) (s01Sum.toDouble() / s01Cnt.toDouble()) / 1000.0 else 0.0
            stageRows += StageRow(
                idx = s,
                name = PerfMonitor.STAGE_NAMES[s],
                avgUs = sAvgUs,
                p50Us = colScratch[pctIdx(count, 50.0)] / 1000.0,
                p95Us = colScratch[pctIdx(count, 95.0)] / 1000.0,
                p99Us = colScratch[pctIdx(count, 99.0)] / 1000.0,
                at01Us = sAt01Us,
                maxUs = colScratch[count - 1] / 1000.0,
                pctAvg = if (avgNs > 0.0) (sAvgUs / (avgNs / 1000.0)) * 100.0 else 0.0,
                pct01 = if (avg01Us > 0.0) (sAt01Us / avg01Us) * 100.0 else 0.0,
            )
        }
        val stagesBy01 = stageRows.sortedByDescending { it.at01Us }
        val stagesByAvg = stageRows.sortedByDescending { it.avgUs }

        val mc = Minecraft.getInstance()
        val gpu = PerfMonitor.gpuSummary()
        val presentMode = PerfMonitor.presentModeSummary()
        val mdi = runCatching { mc.levelRenderer.isChunkRenderingUsingMultiDrawIndirect }.getOrDefault(false)
        val visSec = runCatching { mc.levelExtractor.countRenderedSections() }.getOrDefault(0)
        val totSec = runCatching { mc.levelExtractor.totalSections().roundToInt() }.getOrDefault(0)
        val entities = runCatching { mc.level?.entityCount ?: 0 }.getOrDefault(0)
        val rt = Runtime.getRuntime()
        val heapUsed = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
        val heapMax = rt.maxMemory() / (1024L * 1024L)
        val jvmArgs = runCatching { ManagementFactory.getRuntimeMXBean().inputArguments.joinToString(" ") }.getOrDefault("")
        val durSec = max(0.1, durationMs / 1000.0)

        val md = StringBuilder(8192)
        md.append("# ADM Performance Profile ($stamp)\n\n")
        md.append("- **Source:** $sourceLabel (${String.format("%.2fs", durSec)})\n")
        md.append("- **In Dungeon:** ${Rooms.on} | **Ping:** ${Performance.pingMs}ms\n")
        md.append("- **GPU / Backend:** $gpu | **MDI:** $mdi | **PresentMode:** `$presentMode`\n")
        md.append("- **ADM Opts:** cull=${Performance.dungeonCullingOn()} (sec ${DungeonCull.lastSecCulled}/${DungeonCull.lastSecOffered}, ent -${DungeonCull.lastEntCulled}, be -${DungeonCull.lastBeCulled}, part -${DungeonCull.lastPartCulled}) | pace=${FramePacer.pacingOn()} (paced=${FramePacer.totalPacedChunks}, defQ=${FramePacer.currentDeferredQueue}) | lightBypass=${FramePacer.lightBypassOn()}\n")
        md.append("- **World Snapshot:** sections $visSec/$totSec | entities $entities | heap ${heapUsed}/${heapMax} MB | alloc ${String.format("%.1f", allocMbSec)} MB/s\n")
        md.append("- **Java:** ${System.getProperty("java.version")} | **Flags:** `$jvmArgs`\n\n")

        md.append("## Frame-Time Summary\n\n")
        md.append("| Metric | FPS | Frame Time |\n|---|---:|---:|\n")
        md.append("| Average | **$avgFps** | ${fmtUs(avgNs / 1000.0)} |\n")
        md.append("| 1% Low | **$low1Fps** | ${fmtUs((sum1.toDouble() / slow1) / 1000.0)} |\n")
        md.append("| **0.1% Low** | **$low01Fps** | **${fmtUs(avg01Us)}** |\n")
        md.append("| Min / Median (p50) | ${(1e9 / max(1L, p50Ns)).roundToInt()} | ${fmtUs(minNs / 1000.0)} / ${fmtUs(p50Ns / 1000.0)} |\n")
        md.append("| p90 / p95 / p99 | ${(1e9 / max(1L, p99Ns)).roundToInt()} | ${fmtUs(p90Ns / 1000.0)} / ${fmtUs(p95Ns / 1000.0)} / ${fmtUs(p99Ns / 1000.0)} |\n")
        md.append("| p99.5 / p99.9 / Max | ${(1e9 / max(1L, maxNs)).roundToInt()} | ${fmtUs(p995Ns / 1000.0)} / ${fmtUs(p999Ns / 1000.0)} / ${fmtUs(maxNs / 1000.0)} |\n\n")

        md.append("## Automated Diagnosis\n\n")
        val topAvg = stagesByAvg.firstOrNull()
        val top01 = stagesBy01.firstOrNull()
        if (topAvg != null) {
            md.append("- **#1 Average FPS Bottleneck:** `${topAvg.name}` (${fmtUs(topAvg.avgUs)}, ${String.format("%.1f%%", topAvg.pctAvg)} of avg frame)\n")
        }
        if (top01 != null) {
            md.append("- **#1 0.1% Low Culprit:** `${top01.name}` (${fmtUs(top01.at01Us)} during worst 0.1% frames, ${String.format("%.1f%%", top01.pct01)} of 0.1% frame; max ${fmtUs(top01.maxUs)})\n")
        }
        if (gcFrameCount > 0) {
            val worstGc = gcStats.maxOfOrNull { it.worstMs } ?: 0L
            md.append("- **GC Impact:** $gcFrameCount frames overlapped GC pauses (worst ${worstGc}ms, alloc ${String.format("%.1f", allocMbSec)} MB/s)\n")
        }
        md.append("\n")

        md.append("## Stage Breakdown (Mutually Exclusive, Sorted by @0.1% Impact)\n\n")
        md.append("| Stage | avg | p50 | p95 | p99 | **@0.1%** | max | % avg | % @0.1% |\n")
        md.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|\n")
        for (r in stagesBy01) {
            md.append("| `${r.name}` | ${fmtUs(r.avgUs)} | ${fmtUs(r.p50Us)} | ${fmtUs(r.p95Us)} | ${fmtUs(r.p99Us)} | **${fmtUs(r.at01Us)}** | ${fmtUs(r.maxUs)} | ${String.format("%.1f%%", r.pctAvg)} | ${String.format("%.1f%%", r.pct01)} |\n")
        }
        md.append("\n")

        md.append("## Top Packets by Single-Packet Spike (Network Voiding Targets)\n\n")
        val byPktMax = packets.filter { it.sesCount > 0 }.sortedByDescending { it.sesMaxNs }.take(20)
        md.append("| Packet | count | /s | total ms | avg | **max spike** |\n|---|---:|---:|---:|---:|---:|\n")
        for (p in byPktMax) {
            val avgP = (p.sesTotalNs.toDouble() / p.sesCount.toDouble()) / 1000.0
            md.append("| `${p.simpleName}` | ${p.sesCount} | ${String.format("%.1f", p.sesCount / durSec)} | ${String.format("%.2f", p.sesTotalNs / 1e6)} | ${fmtUs(avgP)} | **${fmtUs(p.sesMaxNs / 1000.0)}** |\n")
        }
        md.append("\n")

        md.append("## Top Packets by Total Main-Thread CPU\n\n")
        val byPktTotal = packets.filter { it.sesCount > 0 }.sortedByDescending { it.sesTotalNs }.take(20)
        md.append("| Packet | count | /s | **total ms** | avg | max |\n|---|---:|---:|---:|---:|---:|\n")
        for (p in byPktTotal) {
            val avgP = (p.sesTotalNs.toDouble() / p.sesCount.toDouble()) / 1000.0
            md.append("| `${p.simpleName}` | ${p.sesCount} | ${String.format("%.1f", p.sesCount / durSec)} | **${String.format("%.2f", p.sesTotalNs / 1e6)}** | ${fmtUs(avgP)} | ${fmtUs(p.sesMaxNs / 1000.0)} |\n")
        }
        md.append("\n")

        md.append("## Worst Frame Spikes (Top 25)\n\n")
        md.append("| # | Frame | Culprit | Top Stages | Packet Info | World |\n|---:|---:|---|---|---|---|\n")
        for ((i, s) in spikes.take(25).withIndex()) {
            val cul = if (s.culprit == PerfMonitor.CULPRIT_GC) "**GC (${s.gcName} ${s.gcMs}ms)**"
            else "`${PerfMonitor.STAGE_NAMES[s.culprit.coerceIn(0, PerfMonitor.NUM_STAGES - 1)]}`"
            val topSt = "${PerfMonitor.STAGE_NAMES[s.s1Idx]} ${fmtUs(s.s1Ns / 1000.0)}, ${PerfMonitor.STAGE_NAMES[s.s2Idx]} ${fmtUs(s.s2Ns / 1000.0)}, ${PerfMonitor.STAGE_NAMES[s.s3Idx]} ${fmtUs(s.s3Ns / 1000.0)}"
            val pktInfo = if (s.slowPktName.isNotEmpty()) "${s.pktCount} pkts (max `${s.slowPktName}` ${fmtUs(s.slowPktNs / 1000.0)})" else "${s.pktCount} pkts"
            md.append("| ${i + 1} | **${fmtUs(s.frameNs / 1000.0)}** | $cul | $topSt | $pktInfo | Q=${s.chkQueue} sec=${s.visSections} ent=${s.entities} ${s.heapMb}MB |\n")
        }
        md.append("\n")

        md.append("## GC & Allocation Summary\n\n")
        md.append("- Render-thread allocation rate: **${String.format("%.1f", allocMbSec)} MB/s**\n")
        if (gcStats.isEmpty()) {
            md.append("- No GC pauses observed during session.\n")
        } else {
            md.append("| Collector | Pauses | Total ms | Worst ms |\n|---|---:|---:|---:|\n")
            for (g in gcStats) {
                md.append("| `${g.name}` | ${g.count} | ${g.totalMs} | ${g.worstMs} |\n")
            }
        }

        // Also build JSON for programmatic diffing across optimization runs
        val root = JsonObject()
        root.addProperty("timestamp", stamp)
        root.addProperty("source", sourceLabel)
        root.addProperty("durationSec", durSec)
        root.addProperty("frames", count)
        root.addProperty("inDungeon", Rooms.on)
        root.addProperty("gpu", gpu)
        root.addProperty("presentMode", presentMode)
        root.addProperty("mdi", mdi)
        root.addProperty("avgFps", avgFps)
        root.addProperty("low1Fps", low1Fps)
        root.addProperty("low01Fps", low01Fps)
        root.addProperty("p50Us", p50Ns / 1000.0)
        root.addProperty("p99Us", p99Ns / 1000.0)
        root.addProperty("p999Us", p999Ns / 1000.0)
        root.addProperty("maxUs", maxNs / 1000.0)
        root.addProperty("allocMbSec", allocMbSec)
        val jStages = JsonArray()
        for (r in stagesBy01) {
            val o = JsonObject()
            o.addProperty("name", r.name)
            o.addProperty("avgUs", r.avgUs)
            o.addProperty("p99Us", r.p99Us)
            o.addProperty("at01Us", r.at01Us)
            o.addProperty("maxUs", r.maxUs)
            jStages.add(o)
        }
        root.add("stages", jStages)
        val jPkts = JsonArray()
        for (p in byPktMax) {
            val o = JsonObject()
            o.addProperty("name", p.simpleName)
            o.addProperty("count", p.sesCount)
            o.addProperty("totalUs", p.sesTotalNs / 1000.0)
            o.addProperty("maxUs", p.sesMaxNs / 1000.0)
            jPkts.add(o)
        }
        root.add("topPackets", jPkts)

        runCatching { Files.writeString(mdPath, md.toString(), StandardCharsets.UTF_8) }
        runCatching { Files.writeString(jsonPath, GSON.toJson(root), StandardCharsets.UTF_8) }

        val topCulprit = top01?.let { "${it.name} ${fmtUs(it.at01Us)}" } ?: "-"
        return "Saved ${mdPath.fileName} | FPS $avgFps | 1% $low1Fps | 0.1% $low01Fps | #1 @0.1%: $topCulprit"
    }

    private fun pctIdx(n: Int, pct: Double): Int =
        ((n - 1) * (pct / 100.0)).toInt().coerceIn(0, n - 1)

    private fun fmtUs(us: Double): String = when {
        us >= 10_000.0 -> String.format("%.2fms", us / 1000.0)
        us >= 1_000.0 -> String.format("%.2fms", us / 1000.0)
        else -> String.format("%.0fus", us)
    }
}
