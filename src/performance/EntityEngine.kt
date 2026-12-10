package com.engineerclient.performance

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
import io.github.aeterna.LiveStateStats
import io.github.aeterna.RenderStateCache
import io.github.aeterna.Tunables
import io.github.aeterna.gpu.RetainedPipelines
import io.github.aeterna.gpu.TwinShaders
import io.github.aeterna.gpu.RetainedModelEngine
import io.github.aeterna.gpu.TranslucentReorderGate
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale

/**
 * Entity engine (project J): A/B + shadow switches for entity models drawn as GPU-instanced rigid parts (RetainedModelEngine) and
 * for the pose-only live refresh (RenderStateCache: appearance steps keyed on tick / synced data / packets / light engine, pose
 * fields every frame); every guessed constant of both as a setting; the "Entity Engine HUD" debug overlay; the "entityInstancing"
 * section of /aeterna prof summaries plus a per-second object in each windows.jsonl line.
 * Structured logs: [EntityModel][Type|Deny|MeshFail|UploadFail|Evict|OrderMispredict|ShadowMismatch], [EntityState][PoseShadow],
 * [EntityEngine][Switch].
 */
@AlwaysActive
object EntityEngine : Module(
    name = "Entity Engine",
    category = Category.custom("Performance", 10, 250),
    description = "Players and mobs: each body part is stored once on the graphics card and only moved per frame, so the game no longer rebuilds every cube of every model every frame. Name tags, light and armor of moving entities are only re-read when they can have changed. Looks exactly like vanilla. Off = old behaviour (for A/B testing).",
    key = null,
    toggled = true,
) {
    private val instancing by BooleanSetting("Instanced Entity Models", true, desc = "Model parts stored once per part on the graphics card and drawn with their pose, light and tint per frame; the same part of many entities is one draw. Anything that can't be drawn identically (mod models, sorted transparency, outlines of wrapped models...) stays on vanilla's path. Off = vanilla model building.")
    private val orderedBlended by BooleanSetting("Instanced Blended Parts", true, desc = "See-through parts drawn without improved transparency (eyes layers, translucent armor) are also instanced, in vanilla's exact draw order. Off = those stay on vanilla's path.").withDependency { instancing }
    private val exactOrder by BooleanSetting("Exact Submission Order", true, desc = "Instanced parts drawn interleaved with vanilla's vertices in the exact submission order. Off = old order (coplanar faces may pick a different winner).").withDependency { instancing }
    private val mdi by BooleanSetting("Multi-Draw Indirect", true, desc = "A slot's instanced parts sent as one indirect draw where the GPU supports it. Same output. Off = one draw per run.").withDependency { instancing }
    private val bakeAtLoad by BooleanSetting("Bake Meshes At Load", true, desc = "Part meshes built when models load instead of the first time an entity is drawn. Off = old behaviour.").withDependency { instancing }
    private val reorderTranslucent by BooleanSetting("Reorder Translucent Draws", false, desc = "Not vanilla: merges translucent draws of one render type out of order (fewer draws, blending may differ). Off = vanilla.")
    private val poseOnly by BooleanSetting("Pose-Only Refresh", true, desc = "Moving entities: name tag text, light and the moving-or-not check are re-read only when they can have changed (new tick, entity data, team/score packets, light changes); the name tag's position follows the entity every frame. Also fixes name tags lagging a frame behind turning entities. Off = old refresh.")

    private val shadowDropdown by DropdownSetting("Shadow Verify", desc = "Debug: the fast paths are also run the vanilla way and compared (costly, logs mismatches).")
    private val shadowModels by BooleanSetting("Shadow Instanced Models", false, desc = "Every instanced model is also built the vanilla way and compared vertex by vertex; a mismatch sends that model type back to vanilla for good (logged).").withDependency { shadowDropdown }
    private val shadowPose by BooleanSetting("Shadow Pose-Only Refresh", false, desc = "Every few frames each moving entity is also extracted fully the vanilla way and compared field by field; a differing field makes that step full every frame for that entity type (logged).").withDependency { shadowDropdown }

    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed constants (not derived from data): shown on the Entity Engine HUD.")
    private val tMeshCap by NumberSetting("Part Mesh Cap", Tunables.DEF_ENTITY_PART_MESH_CAP, 256..65536, 256, desc = "Part meshes built on first draw kept on the graphics card (least recently drawn dropped first). Guessed.").withDependency { tuningDropdown }
    private val tShadowEvery by NumberSetting("Pose Shadow Interval", Tunables.DEF_POSE_SHADOW_EVERY_FRAMES, 1..1200, 1, desc = "Pose-only shadow: each entity is compared once per this many frames. Guessed.", unit = " frames").withDependency { tuningDropdown }
    private val tAllocEvery by NumberSetting("Alloc Probe Interval", Tunables.DEF_LIVE_ALLOC_SAMPLE_EVERY, 1..4096, 1, desc = "Entity States stats: memory-allocation probe taken on 1 of this many refreshes (1 = every refresh, the old cost). Guessed.").withDependency { tuningDropdown }

    init {
        on<TickEvent.End> {
            sync()
            if (++winTick % 20L == 0L) window()
        }
        AeternaProfiler.entityInstancingJson = java.util.function.Supplier { json() }
        AeternaProfiler.entityInstancingStart = Runnable { snapshotStart() }
        AeternaProfiler.entityInstancingWindow = java.util.function.Supplier { windowJson() }
    }

    fun install() {
        sync()
    }

    private var lastInstancing = true

    private fun sync() {
        val on = enabled
        val inst = on && instancing
        if (inst != lastInstancing) {
            EngineerClient.logger.info("[EntityEngine][Switch] instancing={}", inst)
            RetainedModelEngine.clearAll()
            lastInstancing = inst
        }
        RetainedModelEngine.enabled = inst
        RetainedModelEngine.orderedBlended = inst && orderedBlended
        RetainedModelEngine.shadowVerify = inst && shadowModels
        RetainedModelEngine.exactOrder = exactOrder
        RetainedModelEngine.multiDrawIndirect = mdi
        RetainedModelEngine.bakeAtConstruction = bakeAtLoad
        TranslucentReorderGate.reorderTranslucent = on && reorderTranslucent
        val pose = on && poseOnly
        if (pose != RenderStateCache.poseOnlyRefresh) {
            EngineerClient.logger.info("[EntityEngine][Switch] poseOnlyRefresh={}", pose)
            RenderStateCache.clearPromotions()
        }
        RenderStateCache.poseOnlyRefresh = pose
        RenderStateCache.poseShadow = pose && shadowPose
        Tunables.entityPartMeshCap = tMeshCap
        Tunables.poseShadowEveryFrames = tShadowEvery
        // module off = the old cost (probe every refresh)
        Tunables.liveAllocSampleEvery = if (on) tAllocEvery else 1
        hudOn = on && overlay.enabled
    }

    // -- 1 s windows

    private var winTick = 0L
    private val WIN_NAMES = arrayOf(
        "submitsInstanced", "submitsVanilla", "records", "verticesAvoided", "drawCalls", "runInstances", "mergedDraws", "orderedRuns",
        "meshBuilds", "meshEvictions", "flushedRecords", "shadowChecks", "shadowMismatches", "staleAtDraw", "lostSlots", "orderMispredicts",
        "liveRefreshes", "nameHits", "nameMisses", "lightHits", "lightMisses", "canCacheMemoHits", "canCacheMemoMisses", "poseShadowChecks",
        "poseShadowMismatches", "instanceBytes", "frames",
    )
    private val W = WIN_NAMES.size
    private val prev = LongArray(W)
    private val rate = LongArray(W)

    private fun vanillaSubmits(): Long {
        var n = 0L
        for (i in 1 until RetainedModelEngine.REASON_COUNT) n += RetainedModelEngine.REASONS[i]
        return n
    }

    private fun counters(): LongArray = longArrayOf(
        RetainedModelEngine.REASONS[RetainedModelEngine.R_INSTANCED], vanillaSubmits(), RetainedModelEngine.records, RetainedModelEngine.verticesAvoided,
        RetainedModelEngine.drawCalls, RetainedModelEngine.runInstances, RetainedModelEngine.instancedDraws, RetainedModelEngine.orderedRuns,
        RetainedModelEngine.meshBuilds, RetainedModelEngine.meshEvictions, RetainedModelEngine.flushedRecords, RetainedModelEngine.shadowChecks,
        RetainedModelEngine.shadowMismatches, RetainedModelEngine.staleAtDraw, RetainedModelEngine.lostSlots, RetainedModelEngine.orderMispredicts,
        LiveStateStats.refreshes, LiveStateStats.nameHits, LiveStateStats.nameMisses, LiveStateStats.lightHits, LiveStateStats.lightMisses,
        LiveStateStats.canCacheMemoHits, LiveStateStats.canCacheMemoMisses, LiveStateStats.poseShadowChecks, LiveStateStats.poseShadowMismatches,
        RetainedModelEngine.INSTANCES.uploadBytes, RetainedModelEngine.frames,
    )

    private fun window() {
        val now = counters()
        for (i in 0 until W) { rate[i] = now[i] - prev[i]; prev[i] = now[i] }
    }

    private fun windowJson(): String {
        val sb = StringBuilder(768).append('{')
        for (i in 0 until W) { if (i > 0) sb.append(','); sb.append('"').append(WIN_NAMES[i]).append("\":").append(rate[i]) }
        sb.append(",\"partMeshes\":").append(RetainedModelEngine.meshCount())
        sb.append(",\"partMeshKB\":").append(RetainedModelEngine.meshBytesLive / 1024)
        sb.append(",\"lastFrameRecords\":").append(RetainedModelEngine.lastFrameRecords)
        sb.append(",\"lastFrameSlots\":").append(RetainedModelEngine.lastFrameSlots)
        return sb.append('}').toString()
    }

    // -- Entity Engine HUD (1 Hz)

    @Volatile private var hudOn = false
    private var hudBucket = Long.MIN_VALUE
    private var hudLines: List<String> = emptyList()

    private val overlay by HUD(
        "Entity Engine HUD",
        "Debug: instanced entity models per second (models, parts, draws, why models stayed on vanilla's path, shadow mismatches) and the pose-only refresh (name/light reuse, shadow promotions), tuning.",
        true,
        10,
        420,
        1f,
    ) { example ->
        val lines = if (example) listOf("Models inst on | 120/s instanced 3/s vanilla | 1400 parts/s 160 draws/s", "Pose-only on | name 98% light 95% canCache memo 97%") else hudLines()
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; w = maxOf(w, mc.font.width(l)) }
        w to y
    }.withStateHash {
        if (!hudOn) 0L else (EngineerHudCache.tickToken() / 20L) * 2L + 1L
    }

    private fun reasons(names: Array<String>, values: LongArray, skip: Int = -1): String {
        val sb = StringBuilder()
        for (i in names.indices) if (i != skip && values[i] > 0) sb.append(' ').append(names[i]).append('=').append(values[i])
        return if (sb.isEmpty()) " -" else sb.toString()
    }

    private fun pct(hit: Long, miss: Long): String = if (hit + miss == 0L) "-" else "${100L * hit / (hit + miss)}%"

    private fun hudLines(): List<String> {
        val bucket = EngineerHudCache.tickToken() / 20L
        if (bucket == hudBucket) return hudLines
        hudBucket = bucket
        val f = Locale.ROOT
        val lines = ArrayList<String>(10)
        val frames = maxOf(1L, rate[26])
        lines += String.format(f, "Models inst %s blended %s | instanced %d/s vanilla %d/s | parts %d/s (%d/frame) verts avoided %d/s",
            if (RetainedModelEngine.enabled) "on" else "OFF", if (RetainedModelEngine.orderedBlended) "on" else "OFF", rate[0], rate[1], rate[2], rate[2] / frames, rate[3])
        lines += String.format(f, "Draws %d/s (%d/frame) inst %d/s merged %d/s ordered %d/s | %d meshes %d KB built %d/s evict %d/s | inst up %d KB/s",
            rate[4], rate[4] / frames, rate[5], rate[6], rate[7], RetainedModelEngine.meshCount(), RetainedModelEngine.meshBytesLive / 1024, rate[8], rate[9], rate[25] / 1024)
        lines += "Vanilla model reasons (total):" + reasons(RetainedModelEngine.REASON_NAMES, RetainedModelEngine.REASONS, RetainedModelEngine.R_INSTANCED)
        lines += "Top models inst/total: " + RetainedModelEngine.topModels(6)
        lines += String.format(f, "Tripwires stale %d lost %d mispredict %d uploadFail %d flushed %d/s | shadow miss %d/s (%d/%d)",
            RetainedModelEngine.staleAtDraw, RetainedModelEngine.lostSlots, RetainedModelEngine.orderMispredicts, RetainedModelEngine.uploadFailures,
            rate[10], rate[12], RetainedModelEngine.shadowMismatches, RetainedModelEngine.shadowChecks)
        lines += String.format(f, "Pose-only %s shadow %s | refresh %d/s name %s light %s canCache memo %s | shadow %d/s miss %d/s",
            if (RenderStateCache.poseOnlyRefresh) "on" else "OFF", if (RenderStateCache.poseShadow) "on" else "off", rate[16],
            pct(rate[17], rate[18]), pct(rate[19], rate[20]), pct(rate[21], rate[22]), rate[23], rate[24])
        lines += "Promoted to per-frame: " + RenderStateCache.promotedSummary()
        lines += String.format(f, "CPU prepare %.1f us/frame exec %.1f us/frame | mesh build max %.1f us | bake parts %d drains %d (%d no new)", RetainedModelEngine.prepareNs / 1000.0 / maxOf(1L, RetainedModelEngine.frames),
            RetainedModelEngine.executeNs / 1000.0 / maxOf(1L, RetainedModelEngine.frames), RetainedModelEngine.buildNsMax / 1000.0,
            RetainedModelEngine.partsQueued, RetainedModelEngine.bakeDrains, RetainedModelEngine.bakeDrainsNoNew)
        lines += String.format(f, "Twin %s | fallback frames %d | cap pressure %s (%d) | arenas %s", RetainedPipelines.describe(TwinShaders.Kind.ENTITY) + " | " + RetainedPipelines.describe(TwinShaders.Kind.OUTLINE),
            RetainedModelEngine.fallbackFrames, if (RetainedModelEngine.capPressureNow()) "NOW" else "no", RetainedModelEngine.capPressureEvents,
            RetainedModelEngine.arenaSummary())
        lines += "Device " + RetainedModelEngine.deviceCapabilities + " | position " + RetainedModelEngine.positionProbe
        lines += "Cfg " + Tunables.describeEntityEngine()
        hudLines = lines
        return lines
    }

    // -- /aeterna prof

    private var start = LongArray(0)

    private fun snapshotStart() {
        sync()
        start = counters()
    }

    fun json(): String {
        val sb = StringBuilder(4096).append('{')
        sb.append("\"enabled\": ").append(enabled)
        sb.append(", \"switches\": {\"instancing\": ").append(RetainedModelEngine.enabled).append(", \"orderedBlended\": ").append(RetainedModelEngine.orderedBlended)
        sb.append(", \"shadowModels\": ").append(RetainedModelEngine.shadowVerify).append(", \"poseOnlyRefresh\": ").append(RenderStateCache.poseOnlyRefresh)
        sb.append(", \"shadowPose\": ").append(RenderStateCache.poseShadow).append('}')
        sb.append(", \"tunables\": ").append(Tunables.entityEngineJson())
        sb.append(", \"twinShaders\": ").append(RetainedPipelines.json())
        sb.append(", \"arenas\": ").append(RetainedModelEngine.arenaJson())
        sb.append(", \"reorder\": ").append(TranslucentReorderGate.json())
        sb.append(String.format(Locale.ROOT, ", \"fallback\": {\"frames\": %d, \"records\": %d, \"equalDepthVanilla\": %d, \"capPressureEvents\": %d, \"lateMeshes\": %d, \"pinnedMeshes\": %d}",
            RetainedModelEngine.fallbackFrames, RetainedModelEngine.fallbackRecords, RetainedModelEngine.equalDepthVanilla, RetainedModelEngine.capPressureEvents,
            RetainedModelEngine.lateMeshes, RetainedModelEngine.pinnedMeshes))
        sb.append(String.format(Locale.ROOT, ", \"bake\": {\"partsQueued\": %d, \"drains\": %d, \"drainsNoNew\": %d, \"msTotal\": %.2f}",
            RetainedModelEngine.partsQueued, RetainedModelEngine.bakeDrains, RetainedModelEngine.bakeDrainsNoNew, RetainedModelEngine.bakeNsTotal / 1e6))
        val now = counters()
        sb.append(", \"deltas\": {")
        for (i in 0 until W) { if (i > 0) sb.append(", "); sb.append('"').append(WIN_NAMES[i]).append("\": ").append(now[i] - start.getOrElse(i) { 0L }) }
        sb.append('}')
        sb.append(", \"modelReasons\": {")
        for (i in RetainedModelEngine.REASON_NAMES.indices) { if (i > 0) sb.append(", "); sb.append('"').append(RetainedModelEngine.REASON_NAMES[i]).append("\": ").append(RetainedModelEngine.REASONS[i]) }
        sb.append('}')
        sb.append(", \"byModel\": {")
        var first = true
        for ((name, v) in RetainedModelEngine.BY_MODEL) {
            if (!first) sb.append(", ")
            first = false
            sb.append('"').append(name.replace("\"", "'")).append("\": [").append(v[0]).append(", ").append(v[1]).append(']')
        }
        sb.append('}')
        sb.append(String.format(Locale.ROOT, ", \"tripwires\": {\"staleAtDraw\": %d, \"missingPipelineAtDraw\": %d, \"lostSlots\": %d, \"orderMispredicts\": %d, \"uploadFailures\": %d}",
            RetainedModelEngine.staleAtDraw, RetainedModelEngine.missingPipelineAtDraw, RetainedModelEngine.lostSlots, RetainedModelEngine.orderMispredicts, RetainedModelEngine.uploadFailures))
        sb.append(String.format(Locale.ROOT, ", \"cpu\": {\"prepareUsPerFrame\": %.3f, \"executeUsPerFrame\": %.3f, \"meshBuildUsTotal\": %.1f, \"meshBuildUsMax\": %.1f}",
            RetainedModelEngine.prepareNs / 1000.0 / maxOf(1L, RetainedModelEngine.frames), RetainedModelEngine.executeNs / 1000.0 / maxOf(1L, RetainedModelEngine.frames),
            RetainedModelEngine.buildNs / 1000.0, RetainedModelEngine.buildNsMax / 1000.0))
        sb.append(", \"meshes\": {\"live\": ").append(RetainedModelEngine.meshCount()).append(", \"bytes\": ").append(RetainedModelEngine.meshBytesLive)
        sb.append(", \"peakRecordsPerFrame\": ").append(RetainedModelEngine.peakRecordsPerFrame).append(", \"childSnapshots\": ").append(RetainedModelEngine.childSnapshots).append('}')
        sb.append(", \"poseOnly\": {\"promoted\": \"").append(RenderStateCache.promotedSummary()).append("\", \"shadowFields\": ").append(LiveStateStats.poseShadowFieldsJson())
        sb.append(", \"canCacheMemoMismatches\": ").append(LiveStateStats.canCacheMemoMismatches).append('}')
        return sb.append('}').toString()
    }
}
