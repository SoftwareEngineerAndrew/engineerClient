package com.engineerclient.performance

import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.culling.CullTunables
import com.engineerclient.culling.DungeonCullEngine
import com.engineerclient.culling.LinkStats
import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.Aeterna
import io.github.aeterna.Tunables
import io.github.aeterna.gpu.SodiumRendererPool
import io.github.aeterna.gui.GuiTileMask
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale

// Project I: Sodium chunk-build stalls (refresh-deadline waits), dungeon pre-meshing + reveal tracking, stale-graph fallback,
// graph-skip experiment, event-driven doorway links (switches in Chunk Culling), renderer buffer pools across level swaps,
// HUD tile blits (switch in Render Engine). "Chunk Build HUD" debug overlay + /aeterna prof "chunkBuild" section + a per-second
// fragment on every windows.jsonl line. Module off = every switched path on its old behaviour.
@AlwaysActive
object ChunkBuildEngine : Module(
    name = "Chunk Build Engine",
    category = Category.custom("Performance", 10, 260),
    description = "Keeps Sodium's chunk building from stalling frames and pre-builds every dungeon room so doors never open onto holes. Off = old behaviour (for A/B testing).",
    key = null,
    toggled = true,
) {
    private val waitsDropdown by DropdownSetting("Build Waits", desc = "How long a frame waits for chunk meshes it asked for.")
    private val deadlineWaits by BooleanSetting("Refresh Deadline Waits", true, desc = "A chunk mesh Sodium wants on screen 'next frame' is waited for only when the next frame would start after one screen refresh (measured from your monitor). Off = always waited for on the next frame (old, stalls when building is slow).").withDependency { waitsDropdown }

    private val premeshDropdown by DropdownSetting("Dungeon Pre-Mesh", desc = "Building every dungeon room before it is seen.")
    private val premesh by BooleanSetting("Pre-Mesh Dungeon", true, desc = "After entering a dungeon (not boss), every chunk section of the 6x6 room grid is built at low priority with Sodium's spare budget, so opening a door never shows unbuilt chunks. Culling still hides them at draw time. Off = sections build only when seen (old).").withDependency { premeshDropdown }
    private val staleFallback by BooleanSetting("Stale Graph Fallback", true, desc = "When a door opens, frames until the background visibility pass catches up draw the new rooms straight from the frustum. Off = the new rooms appear one background pass later (old).").withDependency { premeshDropdown }

    private val graphDropdown by DropdownSetting("Graph Skip (Experiment)", desc = "Skipping Sodium's visibility graph inside dungeons.")
    private val graphSkip by BooleanSetting("Skip Graph In Dungeon", false, desc = "EXPERIMENT. While dungeon culling has a room mask, Sodium's visibility graph pass is skipped and only the frustum is walked over the kept rooms. Off = graph pass always runs (old).").withDependency { graphDropdown }
    private val graphShadow by BooleanSetting("Graph Skip Shadow Check", false, desc = "Each list rebuild also walks the frustum and counts sections the two ways disagree on (overlay). Costs a walk per list rebuild.").withDependency { graphDropdown }

    private val poolsDropdown by DropdownSetting("Buffer Pools", desc = "Sodium's per-world graphics buffers.")
    private val pools by BooleanSetting("Keep Renderer Buffers", true, desc = "Sodium's chunk geometry buffers (tens of MB each) and indirect draw buffer are kept when you change world and reused by the next one. Off = closed and created again on every world change (old).").withDependency { poolsDropdown }

    // -- overlay (2 Hz)
    private var hudBucket = Long.MIN_VALUE
    private var hudLines: List<String> = emptyList()
    private var hudWidth = 0
    @Volatile private var overlayOn = false

    private val overlay by HUD(
        "Chunk Build HUD",
        "Debug: chunk build waits vs the refresh deadline, dungeon pre-mesh, door reveals with unbuilt sections (target 0), graph skip, doorway link events, renderer buffer pools, HUD tile blits.",
        true,
        10,
        260,
        1f,
    ) { example ->
        val lines = if (example) listOf("Waits deadline 144Hz | carried 12/s on time 11/s waited 1/s") else hudLines()
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        if (!overlayOn) 0L else (EngineerHudCache.tickToken() / 10L) * 2L + 1L
    }

    // -- counters: name -> session-total reader. Overlay shows per-second rates, prof the session deltas, windows.jsonl the
    // per-window deltas.
    private val counters: List<Pair<String, () -> Long>> = listOf(
        "carriedSets" to { ChunkBuildState.carriedSets },
        "carriedJobs" to { ChunkBuildState.carriedJobs },
        "onTime" to { ChunkBuildState.onTime },
        "deadlineWaits" to { ChunkBuildState.deadlineWaits },
        "lateWaits" to { ChunkBuildState.lateWaits },
        "fallbackNoRefresh" to { ChunkBuildState.fallbackNoRefresh },
        "cancelledJobsSkipped" to { ChunkBuildState.cancelledJobsSkipped },
        "waitsDeferred" to { ChunkBuildState.waits[ChunkBuildState.KIND_DEFERRED] },
        "waitsLegacy" to { ChunkBuildState.waits[ChunkBuildState.KIND_LEGACY] },
        "waitsZero" to { ChunkBuildState.waits[ChunkBuildState.KIND_ZERO] },
        "waitsImmediate" to { ChunkBuildState.waits[ChunkBuildState.KIND_IMMEDIATE] },
        "blockedWaits" to { ChunkBuildState.totalBlockedWaits() },
        "waitNanos" to { ChunkBuildState.totalWaitNanos() },
        "waitNanosDeferred" to { ChunkBuildState.waitNanos[ChunkBuildState.KIND_DEFERRED] },
        "waitNanosLegacy" to { ChunkBuildState.waitNanos[ChunkBuildState.KIND_LEGACY] },
        "waitNanosZero" to { ChunkBuildState.waitNanos[ChunkBuildState.KIND_ZERO] },
        "waitNanosImmediate" to { ChunkBuildState.waitNanos[ChunkBuildState.KIND_IMMEDIATE] },
        "premeshFullScans" to { ChunkBuildState.premeshFullScans },
        "premeshEnqueued" to { ChunkBuildState.premeshEnqueued },
        "premeshSubmitted" to { ChunkBuildState.premeshSubmitted },
        "premeshAlreadyDone" to { ChunkBuildState.premeshAlreadyDone },
        "premeshBudgetStops" to { ChunkBuildState.premeshBudgetStops },
        "premeshResults" to { ChunkBuildState.premeshResults },
        "premeshLatencyNanos" to { ChunkBuildState.premeshLatencyNanos },
        "reveals" to { ChunkBuildState.reveals },
        "revealsClean" to { ChunkBuildState.revealsClean },
        "revealFramesUnmeshed" to { ChunkBuildState.revealFramesUnmeshed },
        "revealUnmeshedSections" to { ChunkBuildState.revealUnmeshedSections },
        "revealFramesStaleMesh" to { ChunkBuildState.revealFramesStaleMesh },
        "staleFallbackFrames" to { ChunkBuildState.staleFallbackFrames },
        "graphPassesRun" to { ChunkBuildState.graphPassesRun },
        "graphPassesSkipped" to { ChunkBuildState.graphPassesSkipped },
        "frustumWalks" to { ChunkBuildState.frustumWalks },
        "shadowCompares" to { ChunkBuildState.shadowCompares },
        "shadowGraphOnly" to { ChunkBuildState.shadowGraphOnly },
        "shadowFrustumOnly" to { ChunkBuildState.shadowFrustumOnly },
        "shadowBoth" to { ChunkBuildState.shadowBoth },
        "linkReads" to { LinkStats.reads },
        "linkReadsChanged" to { LinkStats.readsChanged },
        "linkInvalidBlock" to { LinkStats.invalidBlock },
        "linkInvalidChunkLoad" to { LinkStats.invalidChunkLoad },
        "linkInvalidChunkUnload" to { LinkStats.invalidChunkUnload },
        "linkShadowChecks" to { LinkStats.shadowChecks },
        "linkShadowMismatches" to { LinkStats.shadowMismatches },
        "cullSolves" to { DungeonCullEngine.solves },
        "cullSolveNanos" to { DungeonCullEngine.solveNanos },
        "cullTopologySolves" to { DungeonCullEngine.topologySolves() },
        "cullTopologyReuses" to { DungeonCullEngine.topologyReuses() },
        "ringsCreated" to { SodiumRendererPool.ringsCreated },
        "ringsReused" to { SodiumRendererPool.ringsReused },
        "ringBytesCreated" to { SodiumRendererPool.ringBytesCreated },
        "ringBytesReused" to { SodiumRendererPool.ringBytesReused },
        "arenasCreated" to { SodiumRendererPool.arenasCreated },
        "arenasReused" to { SodiumRendererPool.arenasReused },
        "arenaBytesCreated" to { SodiumRendererPool.arenaBytesCreated },
        "arenaBytesReused" to { SodiumRendererPool.arenaBytesReused },
        "arenasPooled" to { SodiumRendererPool.arenasPooled },
        "arenasClosedUnclaimed" to { SodiumRendererPool.arenasClosedUnclaimed },
        "arenasClosedOverflow" to { SodiumRendererPool.arenasClosedOverflow },
        "hudTileArea" to { GuiTileMask.tilePixelsDrawn },
        "hudBboxArea" to { GuiTileMask.bboxPixelsDrawn },
        "hudTileRects" to { GuiTileMask.rectsDrawn },
        "hudLayerBlitsTiled" to { GuiTileMask.layerBlitsTiled },
        "hudLayerBlitsBbox" to { GuiTileMask.layerBlitsBbox },
    )
    private val index = HashMap<String, Int>().also { m -> counters.forEachIndexed { i, c -> m[c.first] = i } }
    private var start = LongArray(counters.size)
    private val prev = LongArray(counters.size)
    private val rate = LongArray(counters.size)
    private val winPrev = LongArray(counters.size)
    private var winTick = 0L
    private var lastPoolsOn = true
    private var lastLoggedHz = -1f

    init {
        on<TickEvent.End> {
            sync()
            if (++winTick % 20L == 0L) {
                refreshRate()
                window()
            }
        }
        AeternaProfiler.chunkBuildJson = java.util.function.Supplier { json() }
        AeternaProfiler.chunkBuildStart = Runnable { snapshotStart() }
        AeternaProfiler.chunkBuildWindowJson = java.util.function.Supplier { windowJson() }
    }

    private fun sync() {
        val on = enabled
        ChunkBuildState.deadlineEnabled = on && deadlineWaits
        ChunkBuildState.premeshEnabled = on && premesh
        ChunkBuildState.premeshActive = ChunkBuildState.premeshEnabled && DungeonUtils.inDungeons && !DungeonUtils.inBoss
        ChunkBuildState.staleFallbackEnabled = on && staleFallback
        ChunkBuildState.graphSkipEnabled = on && graphSkip
        ChunkBuildState.graphSkipShadow = on && graphShadow
        val poolsOn = on && pools
        SodiumRendererPool.enabled = poolsOn
        if (lastPoolsOn && !poolsOn) {
            // switched off: give every kept buffer back now (client tick = render thread)
            SodiumRendererPool.closeAll()
            Aeterna.LOG.info("[CHUNKBUILD][POOLS_OFF] closed pooled buffers")
        }
        lastPoolsOn = poolsOn
        overlayOn = on && overlay.enabled
    }

    // Measured refresh period of the display the window is on (SDL current/fullscreen mode). Once a second: the query
    // allocates a VideoMode. 0 Hz (unknown) = the one-frame fallback, counted as fallbackNoRefresh.
    private fun refreshRate() {
        val hz = runCatching { mc.window.activeVideoMode?.refreshRate ?: 0f }.getOrDefault(0f)
        ChunkBuildState.refreshHz = hz
        ChunkBuildState.refreshPeriodNs = ChunkBuildState.periodFor(hz)
        if (hz != lastLoggedHz) {
            lastLoggedHz = hz
            Aeterna.LOG.info("[CHUNKBUILD][REFRESH] hz={} periodNs={}", hz, ChunkBuildState.refreshPeriodNs)
        }
    }

    private fun read(i: Int): Long = runCatching { counters[i].second() }.getOrDefault(0L)

    private fun window() {
        for (i in counters.indices) { val v = read(i); rate[i] = v - prev[i]; prev[i] = v }
    }

    private fun r(name: String): Long = rate[index.getValue(name)]

    private fun ms(nanos: Long): Double = nanos / 1e6

    private fun mb(bytes: Long): Double = bytes / (1024.0 * 1024.0)

    private fun hudLines(): List<String> {
        val bucket = EngineerHudCache.tickToken() / 10L
        if (bucket == hudBucket) return hudLines
        hudBucket = bucket
        val f = Locale.ROOT
        val lines = ArrayList<String>(12)
        val hz = ChunkBuildState.refreshHz
        lines += String.format(f, "Waits %s %s | carried sets %d/s (%d jobs) on time %d/s waited %d/s late %d/s no-refresh %d/s | pending %d (peak %d) | cancelled skipped %d",
            if (ChunkBuildState.deadlineEnabled) "deadline" else "ONE FRAME",
            if (hz > 0f) String.format(f, "%.1fHz (%.2fms)", hz, ChunkBuildState.refreshPeriodNs / 1e6) else "no refresh rate",
            r("carriedSets"), r("carriedJobs"), r("onTime"), r("deadlineWaits"), r("lateWaits"), r("fallbackNoRefresh"),
            ChunkBuildState.pendingSets, ChunkBuildState.pendingPeak, ChunkBuildState.cancelledJobsSkipped)
        lines += String.format(f, "Wait time/s: deferred %.2fms (%d) legacy %.2fms (%d) zero %.2fms (%d) immediate %.2fms (%d) | blocked %d/s | max %.2f/%.2f/%.2f/%.2fms",
            ms(r("waitNanosDeferred")), r("waitsDeferred"), ms(r("waitNanosLegacy")), r("waitsLegacy"),
            ms(r("waitNanosZero")), r("waitsZero"), ms(r("waitNanosImmediate")), r("waitsImmediate"), r("blockedWaits"),
            ms(ChunkBuildState.waitMaxNanos[0]), ms(ChunkBuildState.waitMaxNanos[1]), ms(ChunkBuildState.waitMaxNanos[2]), ms(ChunkBuildState.waitMaxNanos[3]))
        val res = ChunkBuildState.premeshResults
        lines += String.format(f, "Pre-mesh %s | queued %d (at scan %d) | submitted %d/s, total %d, already built %d | built %d/s total %d | latency avg %.1fms max %.1fms | scans %d budget stops %d/s",
            if (!ChunkBuildState.premeshEnabled) "OFF" else if (ChunkBuildState.premeshActive) "ACTIVE" else "idle",
            ChunkBuildState.premeshQueued, ChunkBuildState.premeshPendingAtScan, r("premeshSubmitted"), ChunkBuildState.premeshSubmitted,
            ChunkBuildState.premeshAlreadyDone, r("premeshResults"), res,
            if (res > 0) ms(ChunkBuildState.premeshLatencyNanos) / res else 0.0, ms(ChunkBuildState.premeshLatencyMaxNanos),
            ChunkBuildState.premeshFullScans, r("premeshBudgetStops"))
        lines += String.format(f, "Door reveals %d (clean %d) | frames with unbuilt sections %d (target 0, %d sections, last %d) | frames with stale mesh %d | stale-graph fallback %s %d/s (%d)",
            ChunkBuildState.reveals, ChunkBuildState.revealsClean, ChunkBuildState.revealFramesUnmeshed, ChunkBuildState.revealUnmeshedSections,
            ChunkBuildState.revealLastUnmeshed, ChunkBuildState.revealFramesStaleMesh,
            if (ChunkBuildState.staleFallbackEnabled) "on" else "OFF", r("staleFallbackFrames"), ChunkBuildState.staleFallbackFrames)
        lines += String.format(f, "Graph skip %s%s | passes run %d/s skipped %d/s | frustum walks %d/s | sections graph %d frustum %d | shadow graph-only %d frustum-only %d (last %d/%d)",
            if (ChunkBuildState.graphSkipEnabled) (if (ChunkBuildState.graphSkipActive()) "ACTIVE" else "armed") else "off",
            if (ChunkBuildState.graphSkipShadow) " +shadow" else "",
            r("graphPassesRun"), r("graphPassesSkipped"), r("frustumWalks"), ChunkBuildState.lastListSectionsGraph,
            ChunkBuildState.lastListSectionsFrustum, ChunkBuildState.shadowGraphOnly, ChunkBuildState.shadowFrustumOnly,
            ChunkBuildState.lastShadowGraphOnly, ChunkBuildState.lastShadowFrustumOnly)
        val solves = r("cullSolves")
        lines += String.format(f, "Doorways %s%s | reads %d/s (%d changed) | invalidated by blocks %d/s chunk loads %d/s unloads %d/s | shadow %d checks %d mismatches | v%d",
            if (DungeonCullEngine.eventLinks) "events" else "POLL", if (DungeonCullEngine.shadowLinks) " +shadow" else "",
            r("linkReads"), r("linkReadsChanged"), r("linkInvalidBlock"), r("linkInvalidChunkLoad"), r("linkInvalidChunkUnload"),
            LinkStats.shadowChecks, LinkStats.shadowMismatches, DungeonCullEngine.linkVersion())
        lines += String.format(f, "Cull solve %d/s avg %.1fus max %.1fus | topology solved %d/s reused %d/s | edges %d | %s",
            solves, if (solves > 0) r("cullSolveNanos") / 1e3 / solves else 0.0, DungeonCullEngine.solveMaxNanos / 1e3,
            r("cullTopologySolves"), r("cullTopologyReuses"), DungeonCullEngine.lastEdges(), CullTunables.describe())
        if (LinkStats.lastShadowMismatch.isNotEmpty()) lines += "Last doorway mismatch: " + LinkStats.lastShadowMismatch
        lines += String.format(f, "Pools %s | ring created %d (%.1fMB) reused %d (%.1fMB) | arenas created %d (%.0fMB) reused %d (%.0fMB) pooled %d | holding %d (%.0fMB) | closed unclaimed %d overflow %d",
            if (SodiumRendererPool.enabled) "on" else "OFF", SodiumRendererPool.ringsCreated, mb(SodiumRendererPool.ringBytesCreated),
            SodiumRendererPool.ringsReused, mb(SodiumRendererPool.ringBytesReused), SodiumRendererPool.arenasCreated,
            mb(SodiumRendererPool.arenaBytesCreated), SodiumRendererPool.arenasReused, mb(SodiumRendererPool.arenaBytesReused),
            SodiumRendererPool.arenasPooled, SodiumRendererPool.pooledArenas(), mb(SodiumRendererPool.pooledBytes()),
            SodiumRendererPool.arenasClosedUnclaimed, SodiumRendererPool.arenasClosedOverflow)
        val bbox = r("hudBboxArea")
        lines += String.format(f, "HUD blit (tile %dpx) | %s | this second: %.1f%% of bbox area, %d rects",
            Tunables.hudBlitTilePx, GuiTileMask.describe(), if (bbox > 0) 100.0 * r("hudTileArea") / bbox else 100.0, r("hudTileRects"))
        hudLines = lines
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    private fun snapshotStart() {
        sync()
        start = LongArray(counters.size) { read(it) }
        for (i in counters.indices) winPrev[i] = start[i]
    }

    // windows.jsonl fragment: per-window deltas of every counter + the live gauges (called once per prof window, render thread)
    private fun windowJson(): String {
        val sb = StringBuilder(1024).append('{')
        for (i in counters.indices) {
            val v = read(i)
            if (i > 0) sb.append(',')
            sb.append('"').append(counters[i].first).append("\":").append(v - winPrev[i])
            winPrev[i] = v
        }
        sb.append(",\"pendingSets\":").append(ChunkBuildState.pendingSets)
        sb.append(",\"premeshQueued\":").append(ChunkBuildState.premeshQueued)
        sb.append(",\"premeshActive\":").append(ChunkBuildState.premeshActive)
        sb.append(",\"refreshHz\":").append(ChunkBuildState.refreshHz)
        sb.append('}')
        return sb.toString()
    }

    private fun json(): String {
        val sb = StringBuilder(4096).append("{")
        sb.append("\"enabled\": ").append(enabled)
        sb.append(", \"config\": {")
        sb.append("\"deadlineWaits\": ").append(ChunkBuildState.deadlineEnabled)
        sb.append(", \"premesh\": ").append(ChunkBuildState.premeshEnabled)
        sb.append(", \"staleGraphFallback\": ").append(ChunkBuildState.staleFallbackEnabled)
        sb.append(", \"graphSkip\": ").append(ChunkBuildState.graphSkipEnabled)
        sb.append(", \"graphSkipShadow\": ").append(ChunkBuildState.graphSkipShadow)
        sb.append(", \"eventDoorways\": ").append(DungeonCullEngine.eventLinks)
        sb.append(", \"doorwayShadow\": ").append(DungeonCullEngine.shadowLinks)
        sb.append(", \"rendererPools\": ").append(SodiumRendererPool.enabled)
        sb.append(", \"hudTileBlit\": ").append(GuiTileMask.enabled)
        sb.append(", \"hudBlitTilePx\": ").append(Tunables.hudBlitTilePx)
        sb.append(", \"povMaxSteps\": ").append(CullTunables.povMaxSteps)
        sb.append(", \"shadowLogBudget\": ").append(CullTunables.shadowLogBudget)
        sb.append("}")
        sb.append(", \"refresh\": {\"hz\": ").append(ChunkBuildState.refreshHz).append(", \"periodNs\": ").append(ChunkBuildState.refreshPeriodNs)
        sb.append(", \"lastFrameIntervalNs\": ").append(ChunkBuildState.lastFrameIntervalNs).append("}")
        sb.append(", \"waitMaxNanos\": {")
        for (k in ChunkBuildState.KIND_NAMES.indices) {
            if (k > 0) sb.append(", ")
            sb.append('"').append(ChunkBuildState.KIND_NAMES[k]).append("\": ").append(ChunkBuildState.waitMaxNanos[k])
        }
        sb.append("}")
        sb.append(", \"gauges\": {\"pendingSets\": ").append(ChunkBuildState.pendingSets).append(", \"pendingPeak\": ").append(ChunkBuildState.pendingPeak)
        sb.append(", \"premeshActive\": ").append(ChunkBuildState.premeshActive).append(", \"premeshQueued\": ").append(ChunkBuildState.premeshQueued)
        sb.append(", \"premeshPendingAtScan\": ").append(ChunkBuildState.premeshPendingAtScan)
        sb.append(", \"premeshLatencyMaxNanos\": ").append(ChunkBuildState.premeshLatencyMaxNanos)
        sb.append(", \"revealLastUnmeshed\": ").append(ChunkBuildState.revealLastUnmeshed)
        sb.append(", \"lastListSectionsGraph\": ").append(ChunkBuildState.lastListSectionsGraph)
        sb.append(", \"lastListSectionsFrustum\": ").append(ChunkBuildState.lastListSectionsFrustum)
        sb.append(", \"cullSolveMaxNanos\": ").append(DungeonCullEngine.solveMaxNanos)
        sb.append(", \"linkVersion\": ").append(DungeonCullEngine.linkVersion())
        sb.append(", \"pooledArenas\": ").append(SodiumRendererPool.pooledArenas())
        sb.append(", \"pooledBytes\": ").append(SodiumRendererPool.pooledBytes())
        sb.append("}")
        sb.append(", \"lastDoorwayMismatch\": \"").append(LinkStats.lastShadowMismatch.replace("\\", "\\\\").replace("\"", "\\\"")).append('"')
        sb.append(", \"hudTiles\": ").append(GuiTileMask.json())
        sb.append(", \"deltas\": {")
        for (i in counters.indices) {
            if (i > 0) sb.append(", ")
            sb.append('"').append(counters[i].first).append("\": ").append(read(i) - start.getOrElse(i) { 0L })
        }
        sb.append("}}")
        return sb.toString()
    }
}
