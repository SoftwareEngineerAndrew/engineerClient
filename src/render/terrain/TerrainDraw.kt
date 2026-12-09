package com.engineerclient.render.terrain

import com.adm.clickgui.settings.AlwaysActive
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.Tunables
import io.github.aeterna.prof.AeternaProfiler
import io.github.aeterna.terrain.TerrainDrawStats
import io.github.aeterna.terrain.TerrainDrawStats.PASSES
import io.github.aeterna.terrain.TerrainDrawStats.REASONS
import io.github.aeterna.terrain.TerrainDrawStats.SPLITS
import io.github.aeterna.terrain.TerrainMdiPipelines
import net.fabricmc.loader.api.FabricLoader
import java.util.Locale

/**
 * Terrain Draw (project K): A/B switch for Sodium terrain drawn as one multi-draw-indirect per pass, its guessed constants, the
 * "Terrain Draw HUD" debug overlay and the "terrainDraw" section of /aeterna prof summaries (+ a per-second field in windows.jsonl).
 * The renderer is io.github.aeterna.terrain.TerrainMdiRenderer; logs: [TerrainDraw][Capability|Compile|Shader|Reload|Ring|Fallback|
 * Shadow|Tripwire|Exception|Switch] key=val.
 */
@AlwaysActive
object TerrainDraw : Module(
    name = "Terrain Draw",
    category = Category.custom("Performance", 10, 230),
    description = "Draws the world's blocks with one graphics-card call per layer (solid, cutout, translucent) instead of one call per 8x4x8-chunk region. Same picture, less CPU work per frame. Off = Sodium's original drawing (for A/B testing).",
    key = null,
    toggled = true,
) {
    private val mdi by BooleanSetting("One Call Per Layer", true, desc = "Terrain drawn with one indirect multi-draw per layer. Off = Sodium's per-region draws (old path). Anything this path can't handle on a frame (shader packs, compiling, unusual setups) is drawn the old way automatically and counted on the HUD.")
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed constants (not derived from data): shown on the Terrain Draw HUD.")
    private val shadowEvery by NumberSetting("Shadow Verify Frames", Tunables.DEF_TERRAIN_SHADOW_EVERY_FRAMES, 0..600, 1, desc = "Every this many frames each layer's draw list is rebuilt from Sodium's own data and compared with what the graphics card will read (a difference is logged and counted). 0 = off. Guessed.").withDependency { tuningDropdown }
    private val ringKb by NumberSetting("Ring Start KB", Tunables.DEF_TERRAIN_MDI_RING_INITIAL_KB, 16..65536, 16, desc = "First size of the per-frame draw buffer (it grows by itself when a frame needs more). Guessed.").withDependency { tuningDropdown }
    private val ringGrow by NumberSetting("Ring Grow Factor", Tunables.DEF_TERRAIN_MDI_RING_GROW_FACTOR, 1.25..4.0, 0.25, desc = "How much the draw buffer grows when a frame doesn't fit. Guessed.").withDependency { tuningDropdown }
    private val logRate by NumberSetting("Log Lines/s", Tunables.DEF_TERRAIN_LOG_LINES_PER_SECOND, 0..10000, 1, desc = "Fallback/compile/shadow log lines per second (the rest are counted as suppressed). Guessed.").withDependency { tuningDropdown }

    private val hasSodium = FabricLoader.getInstance().isModLoaded("sodium")
    private var lastOn: Boolean? = null

    init {
        on<TickEvent.End> {
            sync()
            if (++winTick % 20L == 0L) window()
        }
        AeternaProfiler.terrainDrawJson = java.util.function.Supplier { json() }
        AeternaProfiler.terrainDrawStart = Runnable { snapshotStart() }
        AeternaProfiler.terrainDrawWindow = java.util.function.Supplier { profWindow() }
    }

    private fun sync() {
        val on = enabled && mdi
        if (on != lastOn) {
            if (lastOn != null) EngineerClient.logger.info("[TerrainDraw][Switch] mdi={} (tripwire cleared, capabilities re-probed)", on)
            lastOn = on
            if (hasSodium) resetRenderer()
        }
        TerrainDrawStats.mdiEnabled = on
        TerrainDrawStats.shadowEveryFrames = shadowEvery
        TerrainDrawStats.logLinesPerSecond = logRate
        Tunables.terrainMdiRingInitialKb = ringKb
        Tunables.terrainMdiRingGrowFactor = ringGrow
        TerrainDrawStats.irisActive = com.adm.utils.IrisCompatability.shaderPackInUse()
        overlayOn = enabled && overlay.enabled
    }

    // TerrainMdiRenderer touches Sodium classes: only loaded when Sodium is
    private fun resetRenderer() = io.github.aeterna.terrain.TerrainMdiRenderer.reset()

    // -- 1 s windows (20 ticks) for the overlay

    private var winTick = 0L
    private val prevMdi = Array(7) { LongArray(PASSES) }
    private val prevOld = Array(5) { LongArray(PASSES) }
    private val rateMdi = Array(7) { LongArray(PASSES) }
    private val rateOld = Array(5) { LongArray(PASSES) }
    private val prevFallback = LongArray(REASONS)
    private val rateFallback = LongArray(REASONS)
    private val prevSplits = LongArray(SPLITS)
    private val rateSplits = LongArray(SPLITS)
    private var prevShadow = 0L
    private var prevShadowMismatch = 0L
    private var rateShadow = 0L
    private var rateShadowMismatch = 0L

    private fun mdiArrays() = arrayOf(TerrainDrawStats.mdiPasses, TerrainDrawStats.mdiDraws, TerrainDrawStats.mdiCommands, TerrainDrawStats.mdiRegions, TerrainDrawStats.mdiBinds, TerrainDrawStats.mdiNs, TerrainDrawStats.emptyPasses)
    private fun oldArrays() = arrayOf(TerrainDrawStats.oldPasses, TerrainDrawStats.oldDraws, TerrainDrawStats.oldCommands, TerrainDrawStats.oldBinds, TerrainDrawStats.oldNs)

    private fun window() {
        diff(mdiArrays(), prevMdi, rateMdi)
        diff(oldArrays(), prevOld, rateOld)
        for (r in 0 until REASONS) { rateFallback[r] = TerrainDrawStats.fallbacks[r] - prevFallback[r]; prevFallback[r] = TerrainDrawStats.fallbacks[r] }
        for (s in 0 until SPLITS) { rateSplits[s] = TerrainDrawStats.splits[s] - prevSplits[s]; prevSplits[s] = TerrainDrawStats.splits[s] }
        rateShadow = TerrainDrawStats.shadowChecks - prevShadow; prevShadow = TerrainDrawStats.shadowChecks
        rateShadowMismatch = TerrainDrawStats.shadowMismatches - prevShadowMismatch; prevShadowMismatch = TerrainDrawStats.shadowMismatches
    }

    private fun diff(now: Array<LongArray>, prev: Array<LongArray>, rate: Array<LongArray>) {
        for (k in now.indices) for (p in 0 until PASSES) { rate[k][p] = now[k][p] - prev[k][p]; prev[k][p] = now[k][p] }
    }

    // -- Terrain Draw HUD (1 Hz)

    @Volatile private var overlayOn = false
    private var hudBucket = Long.MIN_VALUE
    private var hudLines: List<String> = emptyList()
    private var hudWidth = 0

    private val overlay by HUD(
        "Terrain Draw HUD",
        "Debug: terrain draw path per layer per second: draw calls, indirect commands, state binds and CPU time (new one-call path vs Sodium's per-region path), old-path reasons, shadow checks, pipelines, device support.",
        true,
        10,
        230,
        1f,
    ) { example ->
        val lines = if (example) listOf("Terrain MDI on | solid 1 call 180 cmds 8 binds 4.1us | old 36 calls 77 binds 14.0us", "Old path/s none | shadow 2/s 0 bad") else hudLines()
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        if (!overlayOn) 0L else (EngineerHudCache.tickToken() / 20L) * 2L + 1L
    }

    private fun per(v: Long, passes: Long): Double = if (passes <= 0L) 0.0 else v.toDouble() / passes

    private fun hudLines(): List<String> {
        val bucket = EngineerHudCache.tickToken() / 20L
        if (bucket == hudBucket) return hudLines
        hudBucket = bucket
        val f = Locale.ROOT
        val lines = ArrayList<String>(10)
        lines += String.format(f, "Terrain MDI %s%s | sodium %s | pipelines %d/%d compiled",
            if (TerrainDrawStats.mdiEnabled) "on" else "OFF", if (TerrainDrawStats.tripwireDisabled) " TRIPWIRE-OFF" else "",
            if (hasSodium) "yes" else "absent", TerrainMdiPipelines.compiledCount(), TerrainMdiPipelines.entryCount())
        for (p in 0 until PASSES) {
            val mp = rateMdi[0][p]
            val op = rateOld[0][p]
            lines += String.format(f, "%s new %d/s: %.1f calls %.0f cmds %.1f regions %.1f binds %.1fus | old %d/s: %.1f calls %.0f cmds %.1f binds %.1fus | empty %d/s",
                TerrainDrawStats.PASS_NAMES[p], mp, per(rateMdi[1][p], mp), per(rateMdi[2][p], mp), per(rateMdi[3][p], mp), per(rateMdi[4][p], mp), per(rateMdi[5][p], mp) / 1000.0,
                op, per(rateOld[1][p], op), per(rateOld[2][p], op), per(rateOld[3][p], op), per(rateOld[4][p], op) / 1000.0, rateMdi[6][p])
        }
        val fb = StringBuilder("Old path/s")
        var any = false
        for (r in 0 until REASONS) if (rateFallback[r] > 0) { any = true; fb.append(' ').append(TerrainDrawStats.REASON_NAMES[r]).append(' ').append(rateFallback[r]) }
        if (!any) fb.append(" none")
        lines += fb.toString()
        val sp = StringBuilder("Extra calls/s")
        any = false
        for (s in 0 until SPLITS) if (rateSplits[s] > 0) { any = true; sp.append(' ').append(TerrainDrawStats.SPLIT_NAMES[s]).append(' ').append(rateSplits[s]) }
        if (!any) sp.append(" none (one call per layer)")
        lines += sp.toString()
        lines += String.format(f, "Shadow %d/s, %d bad (total %d/%d, %.1fus avg) last: %s",
            rateShadow, rateShadowMismatch, TerrainDrawStats.shadowMismatches, TerrainDrawStats.shadowChecks,
            if (TerrainDrawStats.shadowChecks == 0L) 0.0 else TerrainDrawStats.shadowNs / 1000.0 / TerrainDrawStats.shadowChecks, TerrainDrawStats.lastShadowMismatch)
        lines += String.format(f, "Ring %d KB max/frame, grows %d, rotations %d, framesNoRotate %d | compiles %d ok %d failed (max %.1fms) | reloads %d | exceptions %d (%s)",
            TerrainDrawStats.ringMaxFrameBytes / 1024, TerrainDrawStats.ringGrows, TerrainDrawStats.ringRotations, TerrainDrawStats.framesWithoutRotate,
            TerrainDrawStats.compilesDone, TerrainDrawStats.compilesFailed, TerrainDrawStats.compileNsMax / 1e6, TerrainDrawStats.pipelineCacheSwaps,
            TerrainDrawStats.exceptions, TerrainDrawStats.lastException)
        // no path ran at all while Sodium is loaded and a world draws: the render hook is missing
        val anyPass = rateMdi[0].sum() + rateOld[0].sum() + rateMdi[6].sum() + rateFallback.sum()
        if (hasSodium && mc.level != null && anyPass == 0L) lines += "WARNING: no terrain pass seen this second (render hook missing or nothing drawn)"
        lines += "Device " + TerrainDrawStats.capabilities
        lines += "Cfg " + TerrainDrawStats.describeConfig() + " (log suppressed " + TerrainDrawStats.logSuppressed + ")"
        hudLines = lines
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    // -- /aeterna prof "terrainDraw": session deltas per pass + reasons + config + device

    private var startMdi = Array(7) { LongArray(PASSES) }
    private var startOld = Array(5) { LongArray(PASSES) }
    private var startFallback = LongArray(REASONS)
    private var startSplits = LongArray(SPLITS)
    private var startCounters = LongArray(0)

    private fun copy(a: Array<LongArray>) = Array(a.size) { a[it].copyOf() }

    private fun snapshotStart() {
        startMdi = copy(mdiArrays())
        startOld = copy(oldArrays())
        startFallback = TerrainDrawStats.fallbacks.copyOf()
        startSplits = TerrainDrawStats.splits.copyOf()
        startCounters = TerrainDrawStats.counterValues()
        profPrevMdi = copy(mdiArrays())
        profPrevOld = copy(oldArrays())
        profPrevFallback = TerrainDrawStats.fallbacks.copyOf()
    }

    private val MDI_NAMES = arrayOf("passes", "draws", "commands", "regions", "binds", "ns", "emptyPasses")
    private val OLD_NAMES = arrayOf("passes", "draws", "commands", "binds", "ns")

    private fun json(): String {
        val sb = StringBuilder(2048).append('{')
        sb.append("\"mdiEnabled\": ").append(TerrainDrawStats.mdiEnabled)
        sb.append(", \"tripwireDisabled\": ").append(TerrainDrawStats.tripwireDisabled)
        sb.append(", \"sodium\": ").append(hasSodium)
        sb.append(", \"capabilities\": \"").append(esc(TerrainDrawStats.capabilities)).append('"')
        sb.append(", \"config\": \"").append(esc(TerrainDrawStats.describeConfig())).append('"')
        sb.append(", \"tunables\": {\"terrainMdiRingInitialKb\": ").append(Tunables.terrainMdiRingInitialKb)
            .append(", \"terrainMdiRingGrowFactor\": ").append(Tunables.terrainMdiRingGrowFactor)
            .append(", \"terrainShadowEveryFrames\": ").append(TerrainDrawStats.shadowEveryFrames)
            .append(", \"terrainLogLinesPerSecond\": ").append(TerrainDrawStats.logLinesPerSecond).append('}')
        sb.append(", \"pipelines\": \"").append(esc(TerrainMdiPipelines.describe())).append('"')
        sb.append(", \"passes\": {")
        val mdi = mdiArrays()
        val old = oldArrays()
        for (p in 0 until PASSES) {
            if (p > 0) sb.append(", ")
            sb.append('"').append(TerrainDrawStats.PASS_NAMES[p]).append("\": {\"new\": {")
            for (k in mdi.indices) { if (k > 0) sb.append(", "); sb.append('"').append(MDI_NAMES[k]).append("\": ").append(mdi[k][p] - (startMdi.getOrNull(k)?.get(p) ?: 0L)) }
            val mp = mdi[0][p] - startMdi[0][p]
            sb.append(String.format(Locale.ROOT, ", \"cpuUsPerPass\": %.2f, \"drawsPerPass\": %.2f, \"bindsPerPass\": %.2f", per(mdi[5][p] - startMdi[5][p], mp) / 1000.0, per(mdi[1][p] - startMdi[1][p], mp), per(mdi[4][p] - startMdi[4][p], mp)))
            sb.append("}, \"old\": {")
            for (k in old.indices) { if (k > 0) sb.append(", "); sb.append('"').append(OLD_NAMES[k]).append("\": ").append(old[k][p] - (startOld.getOrNull(k)?.get(p) ?: 0L)) }
            val op = old[0][p] - startOld[0][p]
            sb.append(String.format(Locale.ROOT, ", \"cpuUsPerPass\": %.2f, \"drawsPerPass\": %.2f, \"bindsPerPass\": %.2f", per(old[4][p] - startOld[4][p], op) / 1000.0, per(old[1][p] - startOld[1][p], op), per(old[3][p] - startOld[3][p], op)))
            sb.append("}, \"fallbacks\": {")
            var first = true
            for (r in 0 until REASONS) {
                val v = TerrainDrawStats.fallbacksByPass[p][r]
                if (v == 0L) continue
                if (!first) sb.append(", ")
                first = false
                sb.append('"').append(TerrainDrawStats.REASON_NAMES[r]).append("\": ").append(v)
            }
            sb.append("}}")
        }
        sb.append("}, \"fallbacks\": {")
        for (r in 0 until REASONS) { if (r > 0) sb.append(", "); sb.append('"').append(TerrainDrawStats.REASON_NAMES[r]).append("\": ").append(TerrainDrawStats.fallbacks[r] - startFallback[r]) }
        sb.append("}, \"splits\": {")
        for (s in 0 until SPLITS) { if (s > 0) sb.append(", "); sb.append('"').append(TerrainDrawStats.SPLIT_NAMES[s]).append("\": ").append(TerrainDrawStats.splits[s] - startSplits[s]) }
        sb.append("}, \"counters\": {")
        val names = TerrainDrawStats.counterNames()
        val values = TerrainDrawStats.counterValues()
        for (i in names.indices) { if (i > 0) sb.append(", "); sb.append('"').append(names[i]).append("\": ").append(values[i] - (startCounters.getOrNull(i) ?: 0L)) }
        sb.append("}, \"compileNsMax\": ").append(TerrainDrawStats.compileNsMax)
        sb.append(", \"lastShadowMismatch\": \"").append(esc(TerrainDrawStats.lastShadowMismatch)).append('"')
        sb.append(", \"lastException\": \"").append(esc(TerrainDrawStats.lastException)).append('"')
        return sb.append('}').toString()
    }

    // -- windows.jsonl: per-second new/old passes, draws, binds, CPU us per pass, fallbacks

    private var profPrevMdi = Array(7) { LongArray(PASSES) }
    private var profPrevOld = Array(5) { LongArray(PASSES) }
    private var profPrevFallback = LongArray(REASONS)

    private fun profWindow(): String {
        val mdi = mdiArrays()
        val old = oldArrays()
        val sb = StringBuilder(256).append('{')
        for (p in 0 until PASSES) {
            if (p > 0) sb.append(',')
            val mp = mdi[0][p] - profPrevMdi[0][p]
            val op = old[0][p] - profPrevOld[0][p]
            sb.append(String.format(Locale.ROOT, "\"%s\":{\"new\":%d,\"newDraws\":%d,\"newBinds\":%d,\"newUs\":%.1f,\"old\":%d,\"oldDraws\":%d,\"oldBinds\":%d,\"oldUs\":%.1f}",
                TerrainDrawStats.PASS_NAMES[p], mp, mdi[1][p] - profPrevMdi[1][p], mdi[4][p] - profPrevMdi[4][p], (mdi[5][p] - profPrevMdi[5][p]) / 1000.0,
                op, old[1][p] - profPrevOld[1][p], old[3][p] - profPrevOld[3][p], (old[4][p] - profPrevOld[4][p]) / 1000.0))
        }
        sb.append(",\"fallbacks\":{")
        var first = true
        for (r in 0 until REASONS) {
            val d = TerrainDrawStats.fallbacks[r] - profPrevFallback[r]
            if (d == 0L) continue
            if (!first) sb.append(',')
            first = false
            sb.append('"').append(TerrainDrawStats.REASON_NAMES[r]).append("\":").append(d)
        }
        sb.append("}}")
        profPrevMdi = copy(mdi)
        profPrevOld = copy(old)
        profPrevFallback = TerrainDrawStats.fallbacks.copyOf()
        return sb.toString()
    }

    private fun esc(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")
}
