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
import io.github.aeterna.LiveStateStats
import io.github.aeterna.RenderStateCache
import io.github.aeterna.Tunables
import io.github.aeterna.gpu.RetainedPipelines
import io.github.aeterna.gpu.TwinShaders
import io.github.aeterna.gpu.RetainedModelEngine
import io.github.aeterna.gpu.TranslucentReorderGate
import io.github.aeterna.prof.AeternaProfiler
import java.util.Locale
import java.util.function.LongSupplier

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
        io.github.aeterna.prof.ProfSections.register("entityInstancing", { json() }, { snapshotStart() }, "entityInstancing", { windowJson() })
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
        // instrumentation, the same in both arms: a per-refresh probe with the master off measured the profiler (a JNI call per
        // entity refresh while profiling), not the old render path
        Tunables.liveAllocSampleEvery = tAllocEvery
        hudOn = on && overlay.enabled
    }

    // -- 1 s windows

    private var winTick = 0L

    private fun vanillaSubmits(): Long {
        var n = 0L
        for (i in 1 until RetainedModelEngine.REASON_COUNT) n += RetainedModelEngine.REASONS[i]
        return n
    }

    // names are the prof dump keys. drawCalls counts only the per-run path; with multi-draw indirect on, the runs' draws are
    // indirectCalls (commands = runs drawn)
    private val win = EngineCounters(
        "submitsInstanced" to LongSupplier { RetainedModelEngine.REASONS[RetainedModelEngine.R_INSTANCED] },
        "submitsVanilla" to LongSupplier { vanillaSubmits() },
        "records" to LongSupplier { RetainedModelEngine.records },
        "verticesAvoided" to LongSupplier { RetainedModelEngine.verticesAvoided },
        "drawCalls" to LongSupplier { RetainedModelEngine.drawCalls },
        "runInstances" to LongSupplier { RetainedModelEngine.runInstances },
        "mergedDraws" to LongSupplier { RetainedModelEngine.instancedDraws },
        "orderedRuns" to LongSupplier { RetainedModelEngine.orderedRuns },
        "meshBuilds" to LongSupplier { RetainedModelEngine.meshBuilds },
        "meshEvictions" to LongSupplier { RetainedModelEngine.meshEvictions },
        "flushedRecords" to LongSupplier { RetainedModelEngine.flushedRecords },
        "shadowChecks" to LongSupplier { RetainedModelEngine.shadowChecks },
        "shadowMismatches" to LongSupplier { RetainedModelEngine.shadowMismatches },
        "staleAtDraw" to LongSupplier { RetainedModelEngine.staleAtDraw },
        "lostSlots" to LongSupplier { RetainedModelEngine.lostSlots },
        "orderMispredicts" to LongSupplier { RetainedModelEngine.orderMispredicts },
        "liveRefreshes" to LongSupplier { LiveStateStats.refreshes },
        "nameHits" to LongSupplier { LiveStateStats.nameHits },
        "nameMisses" to LongSupplier { LiveStateStats.nameMisses },
        "lightHits" to LongSupplier { LiveStateStats.lightHits },
        "lightMisses" to LongSupplier { LiveStateStats.lightMisses },
        "canCacheMemoHits" to LongSupplier { LiveStateStats.canCacheMemoHits },
        "canCacheMemoMisses" to LongSupplier { LiveStateStats.canCacheMemoMisses },
        "poseShadowChecks" to LongSupplier { LiveStateStats.poseShadowChecks },
        "poseShadowMismatches" to LongSupplier { LiveStateStats.poseShadowMismatches },
        "instanceBytes" to LongSupplier { RetainedModelEngine.INSTANCES.uploadBytes },
        "frames" to LongSupplier { RetainedModelEngine.frames },
        "indirectCalls" to LongSupplier { RetainedModelEngine.indirectCalls },
        "indirectCommands" to LongSupplier { RetainedModelEngine.indirectCommands },
        "apiDrawCalls" to LongSupplier { RetainedModelEngine.apiDrawCalls() },
        "vanillaRangeDraws" to LongSupplier { RetainedModelEngine.vanillaRangeDraws },
    )
    private val C_INSTANCED = win.col("submitsInstanced")
    private val C_VANILLA = win.col("submitsVanilla")
    private val C_RECORDS = win.col("records")
    private val C_VERTS_AVOIDED = win.col("verticesAvoided")
    private val C_RUN_INSTANCES = win.col("runInstances")
    private val C_MERGED = win.col("mergedDraws")
    private val C_ORDERED = win.col("orderedRuns")
    private val C_MESH_BUILDS = win.col("meshBuilds")
    private val C_MESH_EVICTIONS = win.col("meshEvictions")
    private val C_FLUSHED = win.col("flushedRecords")
    private val C_SHADOW_MISMATCHES = win.col("shadowMismatches")
    private val C_REFRESHES = win.col("liveRefreshes")
    private val C_NAME_HITS = win.col("nameHits")
    private val C_NAME_MISSES = win.col("nameMisses")
    private val C_LIGHT_HITS = win.col("lightHits")
    private val C_LIGHT_MISSES = win.col("lightMisses")
    private val C_MEMO_HITS = win.col("canCacheMemoHits")
    private val C_MEMO_MISSES = win.col("canCacheMemoMisses")
    private val C_POSE_SHADOW_CHECKS = win.col("poseShadowChecks")
    private val C_POSE_SHADOW_MISMATCHES = win.col("poseShadowMismatches")
    private val C_INSTANCE_BYTES = win.col("instanceBytes")
    private val C_FRAMES = win.col("frames")
    private val C_INDIRECT_CALLS = win.col("indirectCalls")
    private val C_API_DRAWS = win.col("apiDrawCalls")

    private fun window() = win.window()

    private fun windowJson(): String {
        val sb = StringBuilder(768).append('{')
        for (i in 0 until win.size) { if (i > 0) sb.append(','); sb.append('"').append(win.names[i]).append("\":").append(win.rate(i)) }
        sb.append(",\"partMeshes\":").append(RetainedModelEngine.meshCount())
        sb.append(",\"partMeshKB\":").append(RetainedModelEngine.meshBytesLive / 1024)
        sb.append(",\"lastFrameRecords\":").append(RetainedModelEngine.lastFrameRecords)
        sb.append(",\"lastFrameSlots\":").append(RetainedModelEngine.lastFrameSlots)
        sb.append(",\"mdiActive\":").append(RetainedModelEngine.mdiActive())
        return sb.append('}').toString()
    }

    // -- Entity Engine HUD (1 Hz)

    @Volatile private var hudOn = false

    private val overlay by HUD(
        "Entity Engine HUD",
        "Debug: instanced entity models per second (models, parts, draws, why models stayed on vanilla's path, shadow mismatches) and the pose-only refresh (name/light reuse, shadow promotions), tuning.",
        true,
        10,
        420,
        1f,
    ) { example ->
        val lines = if (example) listOf("Models inst on | 120/s instanced 3/s vanilla | 1400 parts/s 160 draws/s", "Pose-only on | name 98% light 95% canCache memo 97%") else hudSnap.lines
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; w = maxOf(w, mc.font.width(l)) }
        w to y
    }.withStateHash {
        hudSnap.key(hudOn)
    }

    private fun reasons(names: Array<String>, values: LongArray, skip: Int = -1): String {
        val sb = StringBuilder()
        for (i in names.indices) if (i != skip && values[i] > 0) sb.append(' ').append(names[i]).append('=').append(values[i])
        return if (sb.isEmpty()) " -" else sb.toString()
    }

    private fun pct(hit: Long, miss: Long): String = if (hit + miss == 0L) "-" else "${100L * hit / (hit + miss)}%"

    // the overlay's text, built by hudSnap on the HUD pass (never inside stateHash)
    private val hudSnap = com.engineerclient.hud.SnapshotLines("Entity Engine HUD", { io.github.aeterna.Tunables.hudDebugSnapshotTicks }) { buildHudLines() }

    private fun buildHudLines(): List<String> {
        val f = Locale.ROOT
        val lines = ArrayList<String>(10)
        val r = win
        val frames = maxOf(1L, r.rate(C_FRAMES))
        lines += String.format(f, "Models inst %s blended %s | instanced %d/s vanilla %d/s | parts %d/s (%d/frame) verts avoided %d/s",
            if (RetainedModelEngine.enabled) "on" else "OFF", if (RetainedModelEngine.orderedBlended) "on" else "OFF", r.rate(C_INSTANCED), r.rate(C_VANILLA),
            r.rate(C_RECORDS), r.rate(C_RECORDS) / frames, r.rate(C_VERTS_AVOIDED))
        lines += String.format(f, "Draws %d/s (%d/frame, mdi %d/s %s) inst %d/s merged %d/s ordered %d/s | %d meshes %d KB built %d/s evict %d/s | inst up %d KB/s",
            r.rate(C_API_DRAWS), r.rate(C_API_DRAWS) / frames, r.rate(C_INDIRECT_CALLS), if (RetainedModelEngine.mdiActive()) "on" else "off", r.rate(C_RUN_INSTANCES),
            r.rate(C_MERGED), r.rate(C_ORDERED), RetainedModelEngine.meshCount(), RetainedModelEngine.meshBytesLive / 1024, r.rate(C_MESH_BUILDS),
            r.rate(C_MESH_EVICTIONS), r.rate(C_INSTANCE_BYTES) / 1024)
        lines += "Vanilla model reasons (total):" + reasons(RetainedModelEngine.REASON_NAMES, RetainedModelEngine.REASONS, RetainedModelEngine.R_INSTANCED)
        lines += "Top models inst/total: " + RetainedModelEngine.topModels(6)
        lines += String.format(f, "Tripwires stale %d lost %d mispredict %d uploadFail %d flushed %d/s | shadow miss %d/s (%d/%d)",
            RetainedModelEngine.staleAtDraw, RetainedModelEngine.lostSlots, RetainedModelEngine.orderMispredicts, RetainedModelEngine.uploadFailures,
            r.rate(C_FLUSHED), r.rate(C_SHADOW_MISMATCHES), RetainedModelEngine.shadowMismatches, RetainedModelEngine.shadowChecks)
        lines += String.format(f, "Pose-only %s shadow %s | refresh %d/s name %s light %s canCache memo %s | shadow %d/s miss %d/s",
            if (RenderStateCache.poseOnlyRefresh) "on" else "OFF", if (RenderStateCache.poseShadow) "on" else "off", r.rate(C_REFRESHES),
            pct(r.rate(C_NAME_HITS), r.rate(C_NAME_MISSES)), pct(r.rate(C_LIGHT_HITS), r.rate(C_LIGHT_MISSES)), pct(r.rate(C_MEMO_HITS), r.rate(C_MEMO_MISSES)),
            r.rate(C_POSE_SHADOW_CHECKS), r.rate(C_POSE_SHADOW_MISMATCHES))
        lines += "Promoted to per-frame: " + RenderStateCache.promotedSummary()
        lines += String.format(f, "CPU prepare %.1f us/frame exec %.1f us/frame | mesh build max %.1f us | bake parts %d drains %d (%d no new)", RetainedModelEngine.prepareNs / 1000.0 / maxOf(1L, RetainedModelEngine.frames),
            RetainedModelEngine.executeNs / 1000.0 / maxOf(1L, RetainedModelEngine.frames), RetainedModelEngine.buildNsMax / 1000.0,
            RetainedModelEngine.partsQueued, RetainedModelEngine.bakeDrains, RetainedModelEngine.bakeDrainsNoNew)
        lines += String.format(f, "Twin %s | fallback frames %d | cap pressure %s (%d) | arenas %s", RetainedPipelines.describe(TwinShaders.Kind.ENTITY) + " | " + RetainedPipelines.describe(TwinShaders.Kind.OUTLINE),
            RetainedModelEngine.fallbackFrames, if (RetainedModelEngine.capPressureNow()) "NOW" else "no", RetainedModelEngine.capPressureEvents,
            RetainedModelEngine.arenaSummary())
        lines += "Device " + RetainedModelEngine.deviceCapabilities + " | position " + RetainedModelEngine.positionProbe
        lines += "Cfg " + Tunables.describeEntityEngine()
        return lines
    }

    // -- /aeterna prof

    private fun snapshotStart() {
        sync()
        win.snapshotStart()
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
        sb.append(", \"deltas\": {")
        for (i in 0 until win.size) { if (i > 0) sb.append(", "); sb.append('"').append(win.names[i]).append("\": ").append(win.delta(i)) }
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
