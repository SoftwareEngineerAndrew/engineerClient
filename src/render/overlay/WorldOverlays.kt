package com.engineerclient.render.overlay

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
import com.adm.utils.render.BoxBatch
import com.adm.utils.render.CustomRenderType
import com.adm.utils.render.PrimitiveRenderer
import com.adm.utils.render.text
import com.adm.utils.skyblock.LocationUtils
import com.engineerclient.EngineerClient
import com.engineerclient.hud.EngineerHudCache
import io.github.aeterna.gpu.OverlayGpuBatchManager
import io.github.aeterna.prof.AeternaProfiler
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.world.phys.Vec3
import java.util.Locale

/**
 * Retained world overlays (project D): A/B switches (master + one per feature, old path when off), every guessed constant, the
 * "Overlay Engine HUD" debug overlay, per-owner counters and the "worldOverlays" section of /aeterna prof summaries.
 * Structured logs: [Overlay][Rebuild|Upload|Fallback|ColdStart|Shadow|Tripwire|Warmup|WorldSwap] key=val.
 */
@AlwaysActive
object WorldOverlays : Module(
    name = "World Overlays",
    category = Category.custom("Performance", 10, 230),
    description = "Boxes, lines and tracers in the world (door/secret/waypoint/puzzle boxes, block overlay, etherwarp, mob boxes) are kept on the graphics card and only rebuilt when they change, instead of being rebuilt every frame. Off = old behaviour (for A/B testing).",
    key = null,
    toggled = true,
) {
    // -- reason codes. Fallback (old path) reasons: manager refusals 0..REASON_COUNT-1, then these
    const val C_MASTER_OFF = OverlayGpuBatchManager.REASON_COUNT
    const val C_OWNER_OFF = C_MASTER_OFF + 1
    const val C_TRACERS_OFF = C_MASTER_OFF + 2
    const val C_INSTANCING_OFF = C_MASTER_OFF + 3
    const val C_IRIS = C_MASTER_OFF + 4
    const val C_POSE = C_MASTER_OFF + 5
    const val C_KIND = C_MASTER_OFF + 6
    const val FALLBACK_COUNT = C_MASTER_OFF + 7
    val FALLBACK_NAMES: Array<String> = Array(FALLBACK_COUNT) { i ->
        if (i < OverlayGpuBatchManager.REASON_COUNT) OverlayGpuBatchManager.REFUSAL_NAMES[i]
        else arrayOf("masterOff", "ownerOff", "tracersOff", "instancingOff", "iris", "pose", "notABox")[i - C_MASTER_OFF]
    }

    // rebuild (CPU batch build / GPU upload) reasons
    const val RB_FIRST = RetainedBatch.RB_FIRST
    const val RB_KEY = RetainedBatch.RB_KEY
    const val RB_SHADOW = RetainedBatch.RB_SHADOW
    const val RB_WORLD_SWAP = RetainedBatch.RB_WORLD_SWAP
    const val RB_EVICTED = RetainedBatch.RB_EVICTED
    const val RB_COUNT = RetainedBatch.RB_COUNT
    val RB_NAMES = RetainedBatch.RB_NAMES

    private val OWNERS = OverlayOwner.entries.size

    // -- settings
    private val master by BooleanSetting("GPU Overlays", true, desc = "Keeps world boxes/lines on the graphics card, rebuilt only when they change. Off = every overlay rebuilt on the CPU every frame (old path).")
    private val instancing by BooleanSetting("Instanced Mob Boxes", true, desc = "Boxes that follow mobs (Mob Highlight, Blood Camp, keys) as one small record per box per frame instead of rebuilding each box. Off = old path.")
    private val tracers by BooleanSetting("GPU Tracers", true, desc = "Tracer lines kept on the graphics card, the camera end worked out on the GPU. Off = tracers rebuilt every frame (old path).")
    private val seeThroughLabels by BooleanSetting("See-Through Labels Pass", true, desc = "World labels and name tags drawn through walls, when kept on the graphics card (Render Engine), are drawn in the see-through pass like vanilla. Off = old routing (with improved transparency they could go missing).")
    private val ownersDropdown by DropdownSetting("Features", desc = "Per feature A/B: on = GPU path, off = old per-frame path.")
    private val ownerOn: List<BooleanSetting> = OverlayOwner.entries.map { o ->
        registerSetting(BooleanSetting("GPU ${o.label}", true, desc = "${o.label} overlays on the GPU path. Off = old per-frame path.").withDependency { ownersDropdown })
    }
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed constants (not derived from data): shown on the Overlay Engine HUD.")
    private val shadowInterval by NumberSetting("Shadow Verify Frames", 30, 0..600, 1, desc = "Every this many draws a retained overlay is rebuilt on the side and compared; a difference means its change key misses an input (logged, counted, fixed). 0 = off. Guessed.").withDependency { tuningDropdown }
    private val coldN by NumberSetting("Cold Start Log Draws", 20, 0..500, 1, desc = "First this many draws of each feature are timed and logged with context (finds first-use hitches). Guessed.").withDependency { tuningDropdown }
    private val autoOffFrames by NumberSetting("Undrawn Auto-Off Frames", 3, 0..600, 1, desc = "Frames in a row where queued overlays were never drawn before the GPU path turns itself off (tripwire). 0 = never. Guessed.").withDependency { tuningDropdown }
    private val logPerSecond by NumberSetting("Log Lines/s", 20, 0..10000, 1, desc = "Rebuild/upload/fallback log lines per feature per second, and tripwire lines per kind per second (the rest are counted as suppressed, shown on the HUD). Guessed.").withDependency { tuningDropdown }

    // -- per-owner counters (monotonic; windows diff them)
    private val gpuFrames = LongArray(OWNERS)
    private val cpuFrames = LongArray(OWNERS)
    private val cpuByReason = Array(OWNERS) { LongArray(FALLBACK_COUNT) }
    private val builds = Array(OWNERS) { LongArray(RB_COUNT) }
    private val buildNs = LongArray(OWNERS)
    private val uploads = Array(OWNERS) { LongArray(RB_COUNT) }
    private val uploadBytes = LongArray(OWNERS)
    private val uploadNs = LongArray(OWNERS)
    private val uploadMaxNs = LongArray(OWNERS)
    private val shadowChecks = LongArray(OWNERS)
    private val shadowMismatches = LongArray(OWNERS)
    private val instanceCount = LongArray(OWNERS)
    private val instanceCpu = LongArray(OWNERS)
    private val coldCount = IntArray(OWNERS)
    private val coldFirstNs = LongArray(OWNERS)
    private val coldMaxNs = LongArray(OWNERS)
    private val coldTotalNs = LongArray(OWNERS)
    private val logBudget = IntArray(OWNERS)
    private val logSuppressed = LongArray(OWNERS)
    private val fallbackTotals = LongArray(FALLBACK_COUNT)
    @JvmField var poseTrips = 0L
    @JvmField var irisFrames = 0L

    @JvmField val shadowScratch = BoxBatch()

    // frame state (render thread)
    private var poseOk = true
    private var irisActive = false
    private var masterOn = true
    private var tracersOn = true
    private var instancingOn = true
    private val ownerEnabled = BooleanArray(OWNERS) { true }
    private var shadowEvery = 30
    private var coldLimit = 20
    private var logLimit = 20
    private var lastMaster = true

    init {
        on<TickEvent.End> {
            sync()
            if (++winTick % 20L == 0L) window()
        }
        AeternaProfiler.worldOverlaysJson = java.util.function.Supplier { json() }
        AeternaProfiler.worldOverlaysStart = Runnable { snapshotStart() }
    }

    // client init, before the first resource reload: pipelines registered (precompiled at reload), render types / renderers class-loaded
    fun install() {
        val t0 = System.nanoTime()
        CustomRenderType.LINES_ESP; CustomRenderType.LINES_TRANSLUCENT_DEPTH; CustomRenderType.LINES_TRANSLUCENT_ESP
        CustomRenderType.QUADS_OPAQUE; CustomRenderType.QUADS_TRANSLUCENT; CustomRenderType.QUADS_ESP; CustomRenderType.QUADS_TRANSLUCENT_ESP
        RenderTypes.LINES
        val renderer: Any = PrimitiveRenderer
        val warm = BoxBatch()
        warm.outline(0.0, 0.0, 0.0, 1.0, 1.0, 1.0, -1)
        warm.contentHash()
        val tTypes = System.nanoTime()
        OverlayPipelines.install()
        OverlayTessellator.tessellate(warm)
        val t1 = System.nanoTime()
        EngineerClient.logger.info(
            "[Overlay][Warmup] kind=classes typesUs={} pipelinesUs={} variants={} renderer={} (render types + per-frame/retained pipelines built at init; compiled at the first resource reload)",
            (tTypes - t0) / 1000, (t1 - tTypes) / 1000, OverlayPipelines.variants.size, renderer.javaClass.simpleName,
        )
        sync()
    }

    private fun sync() {
        val on = enabled
        val m = on && master
        if (m != lastMaster) {
            lastMaster = m
            OverlayGpuBatchManager.autoOff = false
            if (!m) OverlayGpuBatchManager.clearAll()
            EngineerClient.logger.info("[Overlay][Switch] master={} (autoOff reset, layers {})", m, if (m) "rebuild on next draw" else "freed")
        }
        masterOn = m
        OverlayGpuBatchManager.enabled = m
        instancingOn = m && instancing
        OverlayGpuBatchManager.instancingEnabled = instancingOn
        tracersOn = m && tracers
        io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughPhase = seeThroughLabels
        for (o in 0 until OWNERS) ownerEnabled[o] = ownerOn[o].value
        shadowEvery = shadowInterval
        coldLimit = coldN
        OverlayGpuBatchManager.autoOffAfterUndrawnFrames = autoOffFrames
        logLimit = logPerSecond
        OverlayGpuBatchManager.logsPerSecond = logPerSecond
        overlayOn = on && overlay.enabled
    }

    // COLLECT_SUBMITS, before any RenderExtractEvent handler (EventDispatcher)
    @JvmStatic
    fun beginFrame(context: LevelRenderContext) {
        val cam = mc.gameRenderer.mainCamera().position()
        val crs = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState
        // = drawTracer's start (camera render state + look direction), relative to the camera the old path posed against
        val dir = Vec3.directionFromRotation(crs.xRot, crs.yRot)
        OverlayGpuBatchManager.beginFrame(
            mc.level, cam.x, cam.y, cam.z,
            (crs.pos.x + dir.x - cam.x).toFloat(), (crs.pos.y + dir.y - cam.y).toFloat(), (crs.pos.z + dir.z - cam.z).toFloat(),
            mc.gameRenderer.useImprovedTransparency(),
        )
        val stack: com.mojang.blaze3d.vertex.PoseStack? = context.poseStack()
        val pose = stack?.last()
        val ok = pose != null && isIdentity(pose.pose())
        if (!ok) {
            poseTrips++
            if (poseLogAllowed()) EngineerClient.logger.warn(
                "[Overlay][Tripwire] kind=pose detail=levelPoseNotIdentity pose={} total={} -> this frame's overlays on the old path (retained geometry assumes the level pose is identity)",
                pose?.pose(), poseTrips,
            )
        }
        poseOk = ok
        irisActive = com.adm.utils.IrisCompatability.shaderPackInUse()
        if (irisActive) irisFrames++
    }

    private fun isIdentity(m: org.joml.Matrix4f): Boolean =
        m.m00() == 1f && m.m11() == 1f && m.m22() == 1f && m.m33() == 1f &&
            m.m01() == 0f && m.m02() == 0f && m.m03() == 0f && m.m10() == 0f && m.m12() == 0f && m.m13() == 0f &&
            m.m20() == 0f && m.m21() == 0f && m.m23() == 0f && m.m30() == 0f && m.m31() == 0f && m.m32() == 0f

    fun route(owner: OverlayOwner, tracer: Boolean): Int = when {
        !masterOn -> C_MASTER_OFF
        !ownerEnabled[owner.ordinal] -> C_OWNER_OFF
        tracer && !tracersOn -> C_TRACERS_OFF
        irisActive -> C_IRIS
        !poseOk -> C_POSE
        else -> OverlayGpuBatchManager.R_NONE
    }

    fun routeInstanced(owner: OverlayOwner): Int = when {
        !masterOn -> C_MASTER_OFF
        !ownerEnabled[owner.ordinal] -> C_OWNER_OFF
        !instancingOn -> C_INSTANCING_OFF
        irisActive -> C_IRIS
        !poseOk -> C_POSE
        else -> OverlayGpuBatchManager.R_NONE
    }

    // -- counters

    fun shadowDue(layer: OverlayLayer): Boolean {
        val every = shadowEvery
        if (every <= 0) return false
        if (++layer.shadowFrames < every) return false
        layer.shadowFrames = 0
        return true
    }

    private var poseLogUsed = 0
    private var poseLogWindow = 0L
    @JvmField var poseLogSuppressed = 0L

    private fun poseLogAllowed(): Boolean {
        val now = System.nanoTime()
        if (now - poseLogWindow >= 1_000_000_000L) { poseLogWindow = now; poseLogUsed = 0 }
        if (poseLogUsed < logLimit) { poseLogUsed++; return true }
        poseLogSuppressed++
        return false
    }

    private fun logAllowed(o: Int): Boolean {
        if (logBudget[o] < logLimit) { logBudget[o]++; return true }
        logSuppressed[o]++
        return false
    }

    fun noteBuild(layer: OverlayLayer, reason: Int, ns: Long) {
        val o = layer.owner.ordinal
        builds[o][reason]++
        buildNs[o] += ns
        if (logAllowed(o)) EngineerClient.logger.info(
            "[Overlay][Rebuild] owner={} layer={} reason={} items={} us={} key={} hash={} suppressed={}",
            layer.owner.name, layer.name, RB_NAMES[reason], layer.cache.batch.count, ns / 1000, java.lang.Long.toHexString(layer.cache.key),
            java.lang.Long.toHexString(layer.cache.hash), logSuppressed[o],
        )
    }

    fun noteShadow(layer: OverlayLayer, mismatch: Boolean, freshItems: Int) {
        val o = layer.owner.ordinal
        shadowChecks[o]++
        if (!mismatch) return
        shadowMismatches[o]++
        EngineerClient.logger.warn(
            "[Overlay][Shadow] kind=keyMiss owner={} layer={} key={} cachedItems={} freshItems={} mismatches={} -> the change key misses an input; rebuilt",
            layer.owner.name, layer.name, java.lang.Long.toHexString(layer.cache.key), layer.cache.batch.count, freshItems, shadowMismatches[o],
        )
    }

    fun noteGpu(owner: OverlayOwner) { gpuFrames[owner.ordinal]++ }

    fun noteCpu(layer: OverlayLayer, reason: Int) {
        val o = layer.owner.ordinal
        cpuFrames[o]++
        cpuByReason[o][reason]++
        fallbackTotals[reason]++
        // switches are a choice, not a failure: log only real fallbacks
        if (reason != C_MASTER_OFF && reason != C_OWNER_OFF && reason != C_TRACERS_OFF && reason != C_INSTANCING_OFF && logAllowed(o))
            EngineerClient.logger.warn(
                "[Overlay][Fallback] owner={} layer={} reason={} count={} variants={} improvedTransparency={}",
                layer.owner.name, layer.name, FALLBACK_NAMES[reason], cpuByReason[o][reason], OverlayGpuBatchManager.describeVariants(),
                OverlayGpuBatchManager.improvedTransparency(),
            )
    }

    fun noteUpload(layer: OverlayLayer, reason: Int, res: OverlayTessellator.Result, tessNs: Long, ns: Long, refusal: Int) {
        val o = layer.owner.ordinal
        if (refusal != OverlayGpuBatchManager.R_NONE) {
            EngineerClient.logger.error("[Overlay][Upload] owner={} layer={} failed={} bytes={}", layer.owner.name, layer.name, FALLBACK_NAMES[refusal], res.totalBytes)
            return
        }
        uploads[o][reason]++
        uploadBytes[o] += res.totalBytes.toLong()
        uploadNs[o] += ns
        if (ns > uploadMaxNs[o]) uploadMaxNs[o] = ns
        if (logAllowed(o)) EngineerClient.logger.info(
            "[Overlay][Upload] owner={} layer={} reason={} items={} bytes={} variants={} origin={},{},{} tracer={} tessUs={} us={} epoch={} retainedKB={}",
            layer.owner.name, layer.name, RB_NAMES[reason], res.items, res.totalBytes, Integer.toBinaryString(layer.gpu.variantMask()),
            res.originX, res.originY, res.originZ, res.hasTracer, tessNs / 1000, ns / 1000, OverlayGpuBatchManager.epoch(),
            OverlayGpuBatchManager.retainedBytes / 1024,
        )
    }

    fun noteInstances(owner: OverlayOwner, n: Int) { instanceCount[owner.ordinal] += n.toLong(); gpuFrames[owner.ordinal]++ }

    fun noteInstanceCpu(owner: OverlayOwner, reason: Int, n: Int) {
        val o = owner.ordinal
        instanceCpu[o] += n.toLong()
        cpuFrames[o]++
        cpuByReason[o][reason]++
        fallbackTotals[reason]++
    }

    // -- cold start: first N draws of each owner timed + logged with context (BlockOverlay's 7.5 ms max-frame finding)

    fun coldBegin(owner: OverlayOwner): Long = if (coldCount[owner.ordinal] < coldLimit) System.nanoTime() else 0L

    private fun coldRecord(o: Int, ns: Long): Int {
        val n = ++coldCount[o]
        if (n == 1) coldFirstNs[o] = ns
        if (ns > coldMaxNs[o]) coldMaxNs[o] = ns
        coldTotalNs[o] += ns
        return n
    }

    fun coldEnd(layer: OverlayLayer, t0: Long, path: Int, reason: Int) {
        val ns = System.nanoTime() - t0
        val o = layer.owner.ordinal
        val n = coldRecord(o, ns)
        EngineerClient.logger.info(
            "[Overlay][ColdStart] owner={} layer={} n={} us={} path={} rebuild={} items={} area={} frame={} level={}",
            layer.owner.name, layer.name, n, ns / 1000, if (path == OverlayGpuBatchManager.R_NONE) "gpu" else "cpu:" + FALLBACK_NAMES[path],
            if (reason < 0) (if (reason == RetainedBatch.SHADOW_OK) "shadowOk" else "none") else RB_NAMES[reason], layer.cache.batch.count, LocationUtils.currentArea.name, OverlayGpuBatchManager.frameId(),
            mc.level?.dimension()?.toString() ?: "null",
        )
    }

    fun coldEndDynamic(owner: OverlayOwner, name: String, t0: Long, path: Int, items: Int) {
        val ns = System.nanoTime() - t0
        val o = owner.ordinal
        val n = coldRecord(o, ns)
        EngineerClient.logger.info(
            "[Overlay][ColdStart] owner={} layer={} n={} us={} path={} items={} area={} frame={}",
            owner.name, name, n, ns / 1000, if (path == OverlayGpuBatchManager.R_NONE) "instanced" else "cpu:" + FALLBACK_NAMES[path],
            items, LocationUtils.currentArea.name, OverlayGpuBatchManager.frameId(),
        )
    }

    // Whole-handler timing for owners whose first-use cost may sit outside the layer (BlockOverlay shape lookup): own counter
    private val handlerCold = IntArray(OWNERS)
    private val handlerColdMaxNs = LongArray(OWNERS)

    fun coldHandlerBegin(owner: OverlayOwner): Long = if (handlerCold[owner.ordinal] < coldLimit) System.nanoTime() else 0L

    fun coldHandler(owner: OverlayOwner, part: String, t0: Long, detail: String) {
        if (t0 == 0L) return
        val ns = System.nanoTime() - t0
        val o = owner.ordinal
        val n = ++handlerCold[o]
        if (ns > handlerColdMaxNs[o]) handlerColdMaxNs[o] = ns
        EngineerClient.logger.info(
            "[Overlay][ColdStart] owner={} part={} n={} us={} detail={} area={} frame={}",
            owner.name, part, n, ns / 1000, detail, LocationUtils.currentArea.name, OverlayGpuBatchManager.frameId(),
        )
    }

    // -- 1 s windows (20 ticks) for the overlay

    private var winTick = 0L
    private const val W = 12
    private val prevTotals = LongArray(W)
    private val rate = LongArray(W)
    private val prevOwnerBuilds = LongArray(OWNERS)
    private val prevOwnerUploads = LongArray(OWNERS)
    private val prevOwnerCpu = LongArray(OWNERS)
    private val ownerBuildRate = LongArray(OWNERS)
    private val ownerUploadRate = LongArray(OWNERS)
    private val ownerCpuRate = LongArray(OWNERS)
    private val prevFallback = LongArray(FALLBACK_COUNT)
    private val fallbackRate = LongArray(FALLBACK_COUNT)

    private fun window() {
        val now = longArrayOf(
            OverlayGpuBatchManager.frames, OverlayGpuBatchManager.uploads, OverlayGpuBatchManager.uploadBytes,
            OverlayGpuBatchManager.drawCalls, OverlayGpuBatchManager.instances, OverlayGpuBatchManager.instanceDraws,
            OverlayGpuBatchManager.transformsWritten, OverlayGpuBatchManager.layersQueued, OverlayGpuBatchManager.tripUndrawnFrames,
            OverlayGpuBatchManager.instanceBytes, gpuFrames.sum(), cpuFrames.sum(),
        )
        for (i in 0 until W) { rate[i] = now[i] - prevTotals[i]; prevTotals[i] = now[i] }
        for (o in 0 until OWNERS) {
            val b = builds[o].sum(); ownerBuildRate[o] = b - prevOwnerBuilds[o]; prevOwnerBuilds[o] = b
            val u = uploads[o].sum(); ownerUploadRate[o] = u - prevOwnerUploads[o]; prevOwnerUploads[o] = u
            val c = cpuFrames[o]; ownerCpuRate[o] = c - prevOwnerCpu[o]; prevOwnerCpu[o] = c
            logBudget[o] = 0
        }
        for (r in 0 until FALLBACK_COUNT) { fallbackRate[r] = fallbackTotals[r] - prevFallback[r]; prevFallback[r] = fallbackTotals[r] }
    }

    // -- Overlay Engine HUD (1 Hz)

    @Volatile private var overlayOn = false
    private var hudBucket = Long.MIN_VALUE
    private var hudLines: List<String> = emptyList()
    private var hudWidth = 0

    private val overlay by HUD(
        "Overlay Engine HUD",
        "Debug: retained world overlays per second: layers, uploads, retained memory, draws, rebuilds by feature and reason, instanced boxes, old-path fallbacks, tripwires, cold starts.",
        true,
        10,
        230,
        1f,
    ) { example ->
        val lines = if (example) listOf("Overlays GPU on | live 12 q 9/f | 34 KB | up 1/s 2 KB/s | draws 14/f inst 22/f", "Rebuild/s DOOR 0 ETHER 3 | cpu/s 0") else hudLines()
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        if (!overlayOn) 0L else (EngineerHudCache.tickToken() / 20L) * 2L + 1L
    }

    private fun perFrame(v: Long): Double = if (rate[0] <= 0L) 0.0 else v.toDouble() / rate[0]

    private fun hudLines(): List<String> {
        val bucket = EngineerHudCache.tickToken() / 20L
        if (bucket == hudBucket) return hudLines
        hudBucket = bucket
        val f = Locale.ROOT
        val lines = ArrayList<String>(10)
        lines += String.format(f, "Overlays GPU %s%s | live %d q %.1f/f | %d KB | up %d/s %d KB/s | draws %.1f/f inst %.1f/f (%.1f calls) | xf %.1f/f | %d fps",
            if (masterOn) "on" else "OFF", if (OverlayGpuBatchManager.autoOff) " AUTO-OFF" else "", OverlayGpuBatchManager.liveLayerCount(), perFrame(rate[7]),
            OverlayGpuBatchManager.retainedBytes / 1024, rate[1], rate[2] / 1024, perFrame(rate[3]), perFrame(rate[4]), perFrame(rate[5]), perFrame(rate[6]), rate[0])
        val sb = StringBuilder("Rebuild/s")
        var any = false
        for (o in OverlayOwner.entries) {
            val i = o.ordinal
            if (ownerBuildRate[i] == 0L && ownerUploadRate[i] == 0L) continue
            any = true
            sb.append(' ').append(o.name).append(' ').append(ownerBuildRate[i]).append('/').append(ownerUploadRate[i])
            val top = topReason(builds[i])
            if (top >= 0) sb.append('(').append(RB_NAMES[top]).append(')')
        }
        if (!any) sb.append(" none")
        lines += sb.toString()
        val cpu = StringBuilder("Old path/s")
        any = false
        for (o in OverlayOwner.entries) if (ownerCpuRate[o.ordinal] > 0) { any = true; cpu.append(' ').append(o.name).append(' ').append(ownerCpuRate[o.ordinal]) }
        if (!any) cpu.append(" none")
        cpu.append(" | why")
        any = false
        for (r in 0 until FALLBACK_COUNT) if (fallbackRate[r] > 0) { any = true; cpu.append(' ').append(FALLBACK_NAMES[r]).append(' ').append(fallbackRate[r]) }
        if (!any) cpu.append(" -")
        lines += cpu.toString()
        lines += String.format(f, "Tripwires undrawn %d (last %s) staleFrame %d staleQ %d staleDraw %d uploadFail %d offThread %d pose %d pipeAtDraw %d xfFail %d | shadow %d/%d | iris %d | swaps %d",
            OverlayGpuBatchManager.tripUndrawnFrames, OverlayGpuBatchManager.phaseNames(OverlayGpuBatchManager.lastUndrawnMask), OverlayGpuBatchManager.tripStaleFrame, OverlayGpuBatchManager.tripStaleQueued,
            OverlayGpuBatchManager.tripStaleAtDraw, OverlayGpuBatchManager.tripUploadFailures, OverlayGpuBatchManager.tripOffThread, poseTrips,
            OverlayGpuBatchManager.tripMissingPipelineAtDraw, OverlayGpuBatchManager.tripTransformFailures, shadowMismatches.sum(), shadowChecks.sum(), irisFrames,
            OverlayGpuBatchManager.worldSwaps)
        val cold = StringBuilder("Cold first/max ms")
        val order = OverlayOwner.entries.filter { coldCount[it.ordinal] > 0 }.sortedByDescending { coldMaxNs[it.ordinal] }
        for (o in order.take(4)) cold.append(String.format(f, " %s %.2f/%.2f(n%d)", o.name, coldFirstNs[o.ordinal] / 1e6, coldMaxNs[o.ordinal] / 1e6, coldCount[o.ordinal]))
        if (order.isEmpty()) cold.append(" -")
        cold.append(String.format(f, " | pipes %d warm %.2fms max %.2fms", OverlayGpuBatchManager.warmupPipelines, OverlayGpuBatchManager.warmupNsTotal / 1e6, OverlayGpuBatchManager.warmupNsMax / 1e6))
        lines += cold.toString()
        lines += "Variants " + OverlayGpuBatchManager.describeVariants() + (if (OverlayGpuBatchManager.improvedTransparency()) " | OIT" else " | classic") +
            " | labels see-through " + (if (io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughPhase) "pass" else "OLD") + " " + io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughSlices
        lines += String.format(f, "Cfg shadow %df cold %d autoOff %df log %d/s (suppressed %d) inst %s tracers %s | grows %d",
            shadowEvery, coldLimit, OverlayGpuBatchManager.autoOffAfterUndrawnFrames, logLimit,
            logSuppressed.sum() + poseLogSuppressed + OverlayGpuBatchManager.tripLogsSuppressed, if (instancingOn) "on" else "off", if (tracersOn) "on" else "off",
            OverlayGpuBatchManager.bufferGrows + OverlayTessellator.grows)
        hudLines = lines
        hudWidth = lines.maxOf { mc.font.width(it) }
        return lines
    }

    private fun topReason(a: LongArray): Int {
        var best = -1
        var bv = 0L
        for (i in a.indices) if (a[i] > bv) { bv = a[i]; best = i }
        return best
    }

    // -- /aeterna prof "worldOverlays": deltas since session start + config + per-owner

    private var startManager = LongArray(0)
    private var startOwner = LongArray(0)

    private fun managerCounters(): LongArray = longArrayOf(
        OverlayGpuBatchManager.frames, OverlayGpuBatchManager.framesWithDraws, OverlayGpuBatchManager.uploads, OverlayGpuBatchManager.uploadBytes,
        OverlayGpuBatchManager.drawCalls, OverlayGpuBatchManager.instanceDraws, OverlayGpuBatchManager.instances, OverlayGpuBatchManager.instanceBytes,
        OverlayGpuBatchManager.transformsWritten, OverlayGpuBatchManager.layersQueued, OverlayGpuBatchManager.worldSwaps, OverlayGpuBatchManager.clears,
        OverlayGpuBatchManager.freedBytes, OverlayGpuBatchManager.releases, OverlayGpuBatchManager.tripStaleQueued, OverlayGpuBatchManager.tripStaleAtDraw,
        OverlayGpuBatchManager.tripUndrawnFrames, OverlayGpuBatchManager.tripUploadFailures, OverlayGpuBatchManager.tripOffThread,
        OverlayGpuBatchManager.tripDuplicateQueue, OverlayGpuBatchManager.tripMissingPipelineAtDraw, OverlayGpuBatchManager.tripTransformFailures, poseTrips, irisFrames,
        OverlayGpuBatchManager.tripStaleFrame, OverlayGpuBatchManager.tripLogsSuppressed, OverlayGpuBatchManager.bufferGrows, OverlayTessellator.grows,
        logSuppressed.sum(), poseLogSuppressed,
        io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughSlices,
    )

    private val MANAGER_NAMES = arrayOf(
        "frames", "framesWithDraws", "uploads", "uploadBytes", "drawCalls", "instanceDraws", "instances", "instanceBytes", "transformsWritten",
        "layersQueued", "worldSwaps", "clears", "freedBytes", "releases", "tripStaleQueued", "tripStaleAtDraw", "tripUndrawnFrames", "tripUploadFailures",
        "tripOffThread", "tripDuplicateQueue", "tripMissingPipelineAtDraw", "tripTransformFailures", "tripPose", "irisFrames",
        "tripStaleFrame", "tripLogsSuppressed", "bufferGrows", "tessellatorGrows", "logSuppressed", "poseLogSuppressed",
        "hologramSeeThroughSlices",
    )

    private fun ownerCounters(): LongArray {
        val per = 8 + RB_COUNT * 2 + FALLBACK_COUNT
        val out = LongArray(OWNERS * per)
        for (o in 0 until OWNERS) {
            var i = o * per
            out[i++] = gpuFrames[o]; out[i++] = cpuFrames[o]; out[i++] = buildNs[o]; out[i++] = uploadBytes[o]; out[i++] = uploadNs[o]
            out[i++] = shadowChecks[o]; out[i++] = shadowMismatches[o]; out[i++] = instanceCount[o]
            for (r in 0 until RB_COUNT) out[i++] = builds[o][r]
            for (r in 0 until RB_COUNT) out[i++] = uploads[o][r]
            for (r in 0 until FALLBACK_COUNT) out[i++] = cpuByReason[o][r]
        }
        return out
    }

    private fun snapshotStart() {
        sync()
        startManager = managerCounters()
        startOwner = ownerCounters()
    }

    fun json(): String {
        val sb = StringBuilder(8192).append('{')
        sb.append("\"enabled\": ").append(enabled).append(", \"gpu\": ").append(masterOn).append(", \"autoOff\": ").append(OverlayGpuBatchManager.autoOff)
        sb.append(", \"improvedTransparency\": ").append(OverlayGpuBatchManager.improvedTransparency())
        sb.append(", \"config\": {\"instancing\": ").append(instancingOn).append(", \"tracers\": ").append(tracersOn)
        sb.append(", \"shadowVerifyFrames\": ").append(shadowEvery).append(", \"coldStartDraws\": ").append(coldLimit)
        sb.append(", \"undrawnAutoOffFrames\": ").append(OverlayGpuBatchManager.autoOffAfterUndrawnFrames).append(", \"logLinesPerSecond\": ").append(logLimit)
        sb.append(", \"seeThroughLabelsPass\": ").append(io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughPhase)
        sb.append(", \"owners\": {")
        OverlayOwner.entries.forEachIndexed { i, o -> if (i > 0) sb.append(", "); sb.append('"').append(o.name).append("\": ").append(ownerEnabled[o.ordinal]) }
        sb.append("}}")
        sb.append(", \"liveLayers\": ").append(OverlayGpuBatchManager.liveLayerCount()).append(", \"retainedBytes\": ").append(OverlayGpuBatchManager.retainedBytes)
        sb.append(", \"variants\": \"").append(OverlayGpuBatchManager.describeVariants()).append('"')
        sb.append(", \"warmup\": {\"pipelines\": ").append(OverlayGpuBatchManager.warmupPipelines).append(", \"totalUs\": ").append(OverlayGpuBatchManager.warmupNsTotal / 1000)
        sb.append(", \"maxUs\": ").append(OverlayGpuBatchManager.warmupNsMax / 1000).append(", \"slowest\": \"").append(OverlayGpuBatchManager.warmupSlowest ?: "").append("\"}")
        val m = managerCounters()
        sb.append(", \"deltas\": {")
        for (i in m.indices) { if (i > 0) sb.append(", "); sb.append('"').append(MANAGER_NAMES[i]).append("\": ").append(m[i] - startManager.getOrElse(i) { 0L }) }
        sb.append('}')
        val oc = ownerCounters()
        val per = 8 + RB_COUNT * 2 + FALLBACK_COUNT
        sb.append(", \"byOwner\": {")
        var first = true
        for (o in OverlayOwner.entries) {
            val base = o.ordinal * per
            fun d(k: Int) = oc[base + k] - startOwner.getOrElse(base + k) { 0L }
            if (!first) sb.append(", ")
            first = false
            sb.append('"').append(o.name).append("\": {\"gpuFrames\": ").append(d(0)).append(", \"cpuFrames\": ").append(d(1))
            sb.append(", \"buildUs\": ").append(d(2) / 1000).append(", \"uploadBytes\": ").append(d(3)).append(", \"uploadUs\": ").append(d(4) / 1000)
            sb.append(", \"uploadMaxUs\": ").append(uploadMaxNs[o.ordinal] / 1000)
            sb.append(", \"shadowChecks\": ").append(d(5)).append(", \"shadowMismatches\": ").append(d(6)).append(", \"instances\": ").append(d(7))
            sb.append(", \"builds\": {")
            for (r in 0 until RB_COUNT) { if (r > 0) sb.append(", "); sb.append('"').append(RB_NAMES[r]).append("\": ").append(d(8 + r)) }
            sb.append("}, \"uploads\": {")
            for (r in 0 until RB_COUNT) { if (r > 0) sb.append(", "); sb.append('"').append(RB_NAMES[r]).append("\": ").append(d(8 + RB_COUNT + r)) }
            sb.append("}, \"oldPathByReason\": {")
            var f2 = true
            for (r in 0 until FALLBACK_COUNT) {
                val v = d(8 + RB_COUNT * 2 + r)
                if (v == 0L) continue
                if (!f2) sb.append(", ")
                f2 = false
                sb.append('"').append(FALLBACK_NAMES[r]).append("\": ").append(v)
            }
            sb.append("}, \"coldStart\": {\"n\": ").append(coldCount[o.ordinal]).append(", \"firstUs\": ").append(coldFirstNs[o.ordinal] / 1000)
            sb.append(", \"maxUs\": ").append(coldMaxNs[o.ordinal] / 1000).append(", \"totalUs\": ").append(coldTotalNs[o.ordinal] / 1000)
            sb.append(", \"handlerN\": ").append(handlerCold[o.ordinal]).append(", \"handlerMaxUs\": ").append(handlerColdMaxNs[o.ordinal] / 1000).append("}}")
        }
        sb.append("}}")
        return sb.toString()
    }
}
