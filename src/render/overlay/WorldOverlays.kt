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
import io.github.aeterna.Tunables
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
    // content changed on Tunables.overlayVolatileStreak consecutive draws: per-frame content, drawn per frame instead of re-uploaded
    const val C_VOLATILE = C_MASTER_OFF + 7
    const val FALLBACK_COUNT = C_MASTER_OFF + 8
    val FALLBACK_NAMES: Array<String> = Array(FALLBACK_COUNT) { i ->
        if (i < OverlayGpuBatchManager.REASON_COUNT) OverlayGpuBatchManager.REFUSAL_NAMES[i]
        else arrayOf("masterOff", "ownerOff", "tracersOff", "instancingOff", "iris", "pose", "notABox", "volatile")[i - C_MASTER_OFF]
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
    // ownerCounters() row: 10 fixed counters, then builds / uploads by RB_*, then old-path frames by fallback reason
    private const val OWNER_FIXED = 10
    private const val OWNER_PER = OWNER_FIXED + RB_COUNT * 2 + FALLBACK_COUNT

    // -- settings
    private val master by BooleanSetting("GPU Overlays", true, desc = "Keeps world boxes/lines on the graphics card, rebuilt only when they change. Off = every overlay rebuilt on the CPU every frame (old path).")
    private val instancing by BooleanSetting("Instanced Mob Boxes", true, desc = "Boxes that follow mobs (Mob Highlight, Blood Camp, keys) as one small record per box per frame instead of rebuilding each box. Off = old path.")
    private val tracers by BooleanSetting("GPU Tracers", true, desc = "Tracer lines kept on the graphics card, the camera end worked out on the GPU. Off = tracers rebuilt every frame (old path).")
    private val pooledSeeThrough by BooleanSetting("Pooled See-Through Submits", true, desc = "Old-path boxes/lines drawn through walls reuse their draw records (and pose copies) from frame to frame instead of allocating new ones per draw. Off = a new record per draw (old behaviour).")
    private val rings by BooleanSetting("Persistent Frame Rings", true, desc = "Per-frame box records and transforms go into reused GPU buffers instead of a new buffer every frame. Off = old behaviour.")
    private val sortedTranslucent by BooleanSetting("Sorted Translucent Boxes", true, desc = "With classic transparency, see-through and translucent filled boxes stay on the graphics card and only their draw order is re-sorted each frame, like vanilla sorts them. Off = old path.")
    private val seeThroughLabels by BooleanSetting("See-Through Labels Pass", true, desc = "World labels and name tags drawn through walls, when kept on the graphics card (Render Engine), are drawn in the see-through pass like vanilla. Off = old routing (with improved transparency they could go missing).")
    private val ownersDropdown by DropdownSetting("Features", desc = "Per feature A/B: on = GPU path, off = old per-frame path.")
    private val ownerOn: List<BooleanSetting> = OverlayOwner.entries.map { o ->
        registerSetting(BooleanSetting("GPU ${o.label}", true, desc = "${o.label} overlays on the GPU path. Off = old per-frame path.").withDependency { ownersDropdown })
    }
    /** The per-feature GPU toggles in OverlayOwner order: /aeterna prof auto randomizes them as one group (AbFactors.OWNERS_KEY). */
    val ownerSettings: List<BooleanSetting> get() = ownerOn
    private val diagnosticsDropdown by DropdownSetting("Diagnostics", desc = "Verification and debug switches (default off): shadow checks that prove a fast path matches vanilla, tripwires and trace logs. Not performance choices; most cost FPS while on.")
    private val debugChecks by BooleanSetting("Debug Checks", Tunables.DEVGINEER, desc = "Shadow verify, cold-start timing and a log line per rebuild/upload. Default on only in the Devgineer jar.").withDependency { diagnosticsDropdown }
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed constants (not derived from data): shown on the Overlay Engine HUD.")
    private val shadowInterval by NumberSetting("Shadow Verify Frames", Tunables.DEF_OVERLAY_SHADOW_FRAMES, 0..600, 1, desc = "Every this many draws a retained overlay is rebuilt on the side and compared; a difference means its change key misses an input (logged, counted, fixed). 0 = off. Guessed.").withDependency { tuningDropdown }
    private val coldN by NumberSetting("Cold Start Log Draws", Tunables.DEF_OVERLAY_COLD_DRAWS, 0..500, 1, desc = "First this many draws of each feature are timed and logged with context (finds first-use hitches). Guessed.").withDependency { tuningDropdown }
    private val autoOffFrames by NumberSetting("Undrawn Auto-Off Frames", Tunables.DEF_OVERLAY_AUTO_OFF_FRAMES, 0..600, 1, desc = "Frames in a row where queued overlays were never drawn before the GPU path turns itself off (tripwire). 0 = never. Guessed.").withDependency { tuningDropdown }
    private val logPerSecond by NumberSetting("Log Lines/s", Tunables.DEF_OVERLAY_LOG_PER_SECOND, 0..10000, 1, desc = "Rebuild/upload/fallback log lines per feature per second, and tripwire lines per kind per second (the rest are counted as suppressed, shown on the HUD). Guessed.").withDependency { tuningDropdown }
    private val volatileStreak by NumberSetting("Volatile Streak Frames", Tunables.DEF_OVERLAY_VOLATILE_STREAK, 0..600, 1, desc = "An overlay whose shape changed on this many frames in a row (a line following a moving mob, a fading box) is drawn the old per-frame way until it holds still, instead of being re-sent to the graphics card every frame. 0 = always re-send. Guessed.").withDependency { tuningDropdown }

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
    private val uploadFails = LongArray(OWNERS)
    private val shadowChecks = LongArray(OWNERS)
    private val shadowMismatches = LongArray(OWNERS)
    private val instanceCount = LongArray(OWNERS)
    private val instanceCpu = LongArray(OWNERS)
    // drawContent (content-keyed) draws and how many of them changed content
    private val contentDraws = LongArray(OWNERS)
    private val contentChanges = LongArray(OWNERS)
    private val coldCount = IntArray(OWNERS)
    private val coldFirstNs = LongArray(OWNERS)
    private val coldMaxNs = LongArray(OWNERS)
    private val coldTotalNs = LongArray(OWNERS)
    private val logBudget = IntArray(OWNERS)
    private val logSuppressed = LongArray(OWNERS)
    private val fallbackTotals = LongArray(FALLBACK_COUNT)
    @JvmField var poseTrips = 0L
    @JvmField var irisFrames = 0L
    // [Overlay][Fallback] is one line per (owner, layer, reason) per overlay epoch (world swap): causes = lines logged, repeats =
    // old-path frames of an already-logged cause (were one WARN each, budgeted per second: 2,568 lines in one A/B run)
    @JvmField var fallbackCauses = 0L
    @JvmField var fallbackRepeats = 0L

    @JvmField val shadowScratch = BoxBatch()

    // frame state (render thread)
    private var poseOk = true
    private var irisActive = false
    private var masterOn = true
    private var tracersOn = true
    private var instancingOn = true
    private val ownerEnabled = BooleanArray(OWNERS) { true }
    private var shadowEvery = Tunables.DEF_OVERLAY_SHADOW_FRAMES
    private var coldLimit = Tunables.DEF_OVERLAY_COLD_DRAWS
    private var logLimit = Tunables.DEF_OVERLAY_LOG_PER_SECOND
    private var volatileLimit = Tunables.DEF_OVERLAY_VOLATILE_STREAK
    private var lastMaster = true

    init {
        on<TickEvent.End> {
            sync()
            if (++winTick % 20L == 0L) logBudget.fill(0)
            // HUD off: no windows; the first tick it is on primes the totals so its first window is a real second
            if (!overlayOn) windowPrimed = false
            else if (!windowPrimed || winTick % 20L == 0L) { window(); windowPrimed = true }
        }
        io.github.aeterna.prof.ProfSections.register("worldOverlays", { json() }, { snapshotStart() }, "wo", { windowJson() })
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
        OverlayGpuBatchManager.persistentRings = m && rings
        OverlayGpuBatchManager.sortedTranslucent = m && sortedTranslucent
        io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughPhase = on && seeThroughLabels
        com.adm.utils.render.NoDepthSubmits.pooled = on && pooledSeeThrough
        for (o in 0 until OWNERS) ownerEnabled[o] = ownerOn[o].value
        Tunables.overlayDebug = debugChecks
        Tunables.overlayShadowFrames = if (debugChecks) shadowInterval else 0
        Tunables.overlayColdDraws = if (debugChecks) coldN else 0
        Tunables.overlayAutoOffFrames = autoOffFrames
        Tunables.overlayLogPerSecond = logPerSecond
        Tunables.overlayVolatileStreak = volatileStreak
        shadowEvery = Tunables.overlayShadowFrames
        coldLimit = Tunables.overlayColdDraws
        OverlayGpuBatchManager.autoOffAfterUndrawnFrames = Tunables.overlayAutoOffFrames
        logLimit = Tunables.overlayLogPerSecond
        OverlayGpuBatchManager.logsPerSecond = Tunables.overlayLogPerSecond
        volatileLimit = Tunables.overlayVolatileStreak
        overlayOn = on && overlay.enabled
        timeBuilds = overlayOn || debugChecks || AeternaProfiler.active
    }

    // layer rebuild timing (buildNs, rebuild log) only while something reads it
    @JvmField @Volatile var timeBuilds = false

    // COLLECT_SUBMITS, before any RenderExtractEvent handler (EventDispatcher)
    @JvmStatic
    fun beginFrame(context: LevelRenderContext) {
        com.adm.utils.render.NoDepthSubmits.beginFrame()
        if (!masterOn) return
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

    // per-frame content (see C_VOLATILE): streak = consecutive content-changing draws of one layer
    fun isVolatile(streak: Int): Boolean = RetainedBatch.isVolatile(volatileLimit, streak)

    fun noteContentDraw(owner: OverlayOwner, changed: Boolean) {
        val o = owner.ordinal
        contentDraws[o]++
        if (changed) contentChanges[o]++
    }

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
        if (Tunables.overlayDebug && logAllowed(o)) EngineerClient.logger.info(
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
        if (logAllowed(o)) EngineerClient.logger.warn(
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
        val epoch = OverlayGpuBatchManager.epoch()
        if (layer.loggedEpoch != epoch) { layer.loggedEpoch = epoch; layer.loggedReasons = 0L }
        if (!firstOfCause(layer.loggedReasons, reason)) { fallbackRepeats++; return }
        layer.loggedReasons = layer.loggedReasons or (1L shl reason)
        logFallback(layer.owner, layer.name, "layer", reason, layer.cache.batch.count, cpuByReason[o][reason])
    }

    /** Pure, pinned by OverlayFallbackLogTest: a cause not yet logged in the owner's bitmask. */
    @JvmStatic fun firstOfCause(logged: Long, reason: Int): Boolean = logged and (1L shl reason) == 0L

    /** Switches are a choice and per-frame content a routing decision (info); anything else is a real inability (warn). */
    @JvmStatic fun isSwitchReason(reason: Int): Boolean = reason == C_MASTER_OFF || reason == C_OWNER_OFF || reason == C_TRACERS_OFF ||
        reason == C_INSTANCING_OFF || reason == C_VOLATILE || reason == OverlayGpuBatchManager.R_SORT_OFF

    private fun logFallback(owner: OverlayOwner, name: String, kind: String, reason: Int, items: Int, count: Long) {
        fallbackCauses++
        val msg = "[Overlay][Fallback] owner={} layer={} kind={} reason={} items={} count={} epoch={} variants={} improvedTransparency={} sortedTranslucent={} (once per cause per world; repeats counted)"
        val args = arrayOf<Any>(owner.name, name, kind, FALLBACK_NAMES[reason], items, count, OverlayGpuBatchManager.epoch(), OverlayGpuBatchManager.describeVariants(),
            OverlayGpuBatchManager.improvedTransparency(), OverlayGpuBatchManager.sortedTranslucent)
        if (isSwitchReason(reason)) EngineerClient.logger.info(msg, *args) else EngineerClient.logger.warn(msg, *args)
    }

    fun noteUpload(layer: OverlayLayer, reason: Int, res: OverlayTessellator.Result, tessNs: Long, ns: Long, refusal: Int) {
        val o = layer.owner.ordinal
        if (refusal != OverlayGpuBatchManager.R_NONE) {
            uploadFails[o]++
            if (logAllowed(o)) EngineerClient.logger.error("[Overlay][Upload] owner={} layer={} failed={} bytes={}", layer.owner.name, layer.name, FALLBACK_NAMES[refusal], res.totalBytes)
            return
        }
        uploads[o][reason]++
        uploadBytes[o] += res.totalBytes.toLong()
        uploadNs[o] += ns
        if (ns > uploadMaxNs[o]) uploadMaxNs[o] = ns
        if (Tunables.overlayDebug && logAllowed(o)) EngineerClient.logger.info(
            "[Overlay][Upload] owner={} layer={} reason={} items={} bytes={} variants={} origin={},{},{} tracer={} tessUs={} us={} epoch={} retainedKB={}",
            layer.owner.name, layer.name, RB_NAMES[reason], res.items, res.totalBytes, Integer.toBinaryString(layer.gpu.variantMask()),
            res.originX, res.originY, res.originZ, res.hasTracer, tessNs / 1000, ns / 1000, OverlayGpuBatchManager.epoch(),
            OverlayGpuBatchManager.retainedBytes / 1024,
        )
    }

    fun noteInstances(owner: OverlayOwner, n: Int) { instanceCount[owner.ordinal] += n.toLong(); gpuFrames[owner.ordinal]++ }

    fun noteInstanceCpu(dynamic: OverlayDynamic, reason: Int, n: Int) {
        val o = dynamic.owner.ordinal
        instanceCpu[o] += n.toLong()
        cpuFrames[o]++
        cpuByReason[o][reason]++
        fallbackTotals[reason]++
        val epoch = OverlayGpuBatchManager.epoch()
        if (dynamic.loggedEpoch != epoch) { dynamic.loggedEpoch = epoch; dynamic.loggedReasons = 0L }
        if (!firstOfCause(dynamic.loggedReasons, reason)) { fallbackRepeats++; return }
        dynamic.loggedReasons = dynamic.loggedReasons or (1L shl reason)
        logFallback(dynamic.owner, dynamic.name, "instanced", reason, n, cpuByReason[o][reason])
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
    private var windowPrimed = false
    private const val W = 14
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
            OverlayGpuBatchManager.sortedQuads, OverlayGpuBatchManager.sortedDraws,
        )
        for (i in 0 until W) { rate[i] = now[i] - prevTotals[i]; prevTotals[i] = now[i] }
        for (o in 0 until OWNERS) {
            val b = builds[o].sum(); ownerBuildRate[o] = b - prevOwnerBuilds[o]; prevOwnerBuilds[o] = b
            val u = uploads[o].sum(); ownerUploadRate[o] = u - prevOwnerUploads[o]; prevOwnerUploads[o] = u
            val c = cpuFrames[o]; ownerCpuRate[o] = c - prevOwnerCpu[o]; prevOwnerCpu[o] = c
        }
        for (r in 0 until FALLBACK_COUNT) { fallbackRate[r] = fallbackTotals[r] - prevFallback[r]; prevFallback[r] = fallbackTotals[r] }
    }

    // -- Overlay Engine HUD (1 Hz)

    @Volatile private var overlayOn = false
    private var hudWidth = 0

    private val overlay by HUD(
        "Overlay Engine HUD",
        "Debug: retained world overlays per second: layers, uploads, retained memory, draws, rebuilds by feature and reason, instanced boxes, old-path fallbacks, tripwires, cold starts.",
        true,
        10,
        230,
        1f,
    ) { example ->
        val lines = if (example) listOf("Overlays GPU on | live 12 q 9/f | 34 KB | up 1/s 2 KB/s | draws 14/f inst 22/f", "Rebuild/s DOOR 0 ETHER 3 | cpu/s 0") else hudSnap.lines
        var y = 0
        var w = 0
        for (l in lines) { text(l, 0, y, Colors.WHITE, shadow = true); y += mc.font.lineHeight; if (example) w = maxOf(w, mc.font.width(l)) }
        (if (example) w else hudWidth) to y
    }.withStateHash {
        hudSnap.key(overlayOn)
    }

    private fun perFrame(v: Long): Double = if (rate[0] <= 0L) 0.0 else v.toDouble() / rate[0]

    // the overlay's text, built by hudSnap on the HUD pass (never inside stateHash)
    private val hudSnap = com.engineerclient.hud.SnapshotLines("Overlay Engine HUD", { io.github.aeterna.Tunables.hudDebugSnapshotTicks }) { buildHudLines() }

    private fun buildHudLines(): List<String> {
        val f = Locale.ROOT
        val lines = ArrayList<String>(16)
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
        cpu.append(" | causes logged ").append(fallbackCauses).append(" repeats ").append(fallbackRepeats)
            .append(" | classicSort trips ").append(OverlayGpuBatchManager.tripClassicSortStructural)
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
        val nd = com.adm.utils.render.NoDepthSubmits
        lines += String.format(f, "See-through submits %s | pool %d (peak/frame %d, grows %d) | obtained %d created %d drawn %d | undrawn recycled %d | trip staleBuild %d poolOverPeak %d",
            if (nd.pooled) "pooled" else "OLD (alloc)", nd.poolSize, nd.peakFrameUse, nd.growths, nd.obtained, nd.created, nd.drawn, nd.unconsumedSkips,
            nd.tripStaleBuild, nd.tripPoolExceedsPeak)
        // audit 5 / V1: door layer content versions (bumped at the write) and what moved them
        val de = com.adm.features.impl.dungeon.map.DoorEdits
        lines += String.format(f, "Door sources v%d (add %d rm %d type %d clear %d) | predicted v%d | room v%d | door key changes %d",
            de.version, de.adds, de.removes, de.typeChanges, de.clears, com.engineerclient.mappred.MapPrediction.certainDoorsVersion,
            com.adm.features.impl.dungeon.map.tile.DungeonRoom.version, com.adm.features.impl.dungeon.DoorHighlight.sourceChanges)
        lines += String.format(f, "Rings %s | sorted translucent %s: %d quads %d draws/s | upload fails %d | debug checks %s",
            OverlayGpuBatchManager.describeRings(), if (OverlayGpuBatchManager.sortedTranslucent) "on" else "OFF", rate[W - 2], rate[W - 1],
            uploadFails.sum(), if (Tunables.overlayDebug) "on" else "off")
        lines += String.format(f, "Cfg shadow %df cold %d autoOff %df log %d/s volatile %df (suppressed %d) inst %s tracers %s | grows %d",
            shadowEvery, coldLimit, OverlayGpuBatchManager.autoOffAfterUndrawnFrames, logLimit, volatileLimit,
            logSuppressed.sum() + poseLogSuppressed + OverlayGpuBatchManager.tripLogsSuppressed, if (instancingOn) "on" else "off", if (tracersOn) "on" else "off",
            OverlayGpuBatchManager.bufferGrows + OverlayTessellator.grows)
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
        com.adm.utils.render.NoDepthSubmits.obtained, com.adm.utils.render.NoDepthSubmits.created, com.adm.utils.render.NoDepthSubmits.drawn,
        com.adm.utils.render.NoDepthSubmits.unconsumedSkips,
        // audit 5 (appended; older names keep their indices)
        com.adm.utils.render.NoDepthSubmits.growths, com.adm.utils.render.NoDepthSubmits.tripStaleBuild, com.adm.utils.render.NoDepthSubmits.tripPoolExceedsPeak,
        com.adm.features.impl.dungeon.map.DoorEdits.adds, com.adm.features.impl.dungeon.map.DoorEdits.removes,
        com.adm.features.impl.dungeon.map.DoorEdits.typeChanges, com.adm.features.impl.dungeon.map.DoorEdits.clears,
        com.adm.features.impl.dungeon.DoorHighlight.sourceChanges,
        // renderfix 2c (appended)
        fallbackCauses, fallbackRepeats, OverlayGpuBatchManager.tripClassicSortStructural,
    )

    private val MANAGER_NAMES = arrayOf(
        "frames", "framesWithDraws", "uploads", "uploadBytes", "drawCalls", "instanceDraws", "instances", "instanceBytes", "transformsWritten",
        "layersQueued", "worldSwaps", "clears", "freedBytes", "releases", "tripStaleQueued", "tripStaleAtDraw", "tripUndrawnFrames", "tripUploadFailures",
        "tripOffThread", "tripDuplicateQueue", "tripMissingPipelineAtDraw", "tripTransformFailures", "tripPose", "irisFrames",
        "tripStaleFrame", "tripLogsSuppressed", "bufferGrows", "tessellatorGrows", "logSuppressed", "poseLogSuppressed",
        "hologramSeeThroughSlices", "noDepthObtained", "noDepthCreated", "noDepthDrawn", "noDepthLateSkips",
        "noDepthGrowths", "noDepthTripStaleBuild", "noDepthTripPoolOverPeak",
        "doorAdds", "doorRemoves", "doorTypeChanges", "doorClears", "doorSourceChanges",
        "fallbackCauses", "fallbackRepeats", "tripClassicSortStructural",
    )

    private fun ownerCounters(): LongArray {
        val per = OWNER_PER
        val out = LongArray(OWNERS * per)
        for (o in 0 until OWNERS) {
            var i = o * per
            out[i++] = gpuFrames[o]; out[i++] = cpuFrames[o]; out[i++] = buildNs[o]; out[i++] = uploadBytes[o]; out[i++] = uploadNs[o]
            out[i++] = shadowChecks[o]; out[i++] = shadowMismatches[o]; out[i++] = instanceCount[o]
            out[i++] = contentDraws[o]; out[i++] = contentChanges[o]
            for (r in 0 until RB_COUNT) out[i++] = builds[o][r]
            for (r in 0 until RB_COUNT) out[i++] = uploads[o][r]
            for (r in 0 until FALLBACK_COUNT) out[i++] = cpuByReason[o][r]
        }
        return out
    }

    private fun snapshotStart() {
        sync()
        timeBuilds = true
        startManager = managerCounters()
        startOwner = ownerCounters()
        windowJson() // the session's first window line counts from here, not from game start
    }

    // -- /aeterna prof windows.jsonl "wo": what changed in the last window (since the previous call), compact; owners/reasons only when non-zero

    private val WIN_MANAGER = intArrayOf(0, 2, 3, 4, 5, 6, 9, 16) // indices into managerCounters()
    private val WIN_NAMES = arrayOf("frames", "uploads", "uploadBytes", "drawCalls", "instanceDraws", "instances", "layersQueued", "tripUndrawn")
    private var winPrevManager = LongArray(0)
    private val winPrevBuilds = LongArray(OWNERS)
    private val winPrevUploads = LongArray(OWNERS)
    private val winPrevCpu = LongArray(OWNERS)
    private val winPrevGpu = LongArray(OWNERS)
    private val winPrevContentChanges = LongArray(OWNERS)
    private val winPrevFallback = LongArray(FALLBACK_COUNT)
    private val winPrevShadowMiss = LongArray(1)

    fun windowJson(): String {
        val m = managerCounters()
        val first = winPrevManager.size != m.size
        val sb = StringBuilder(512).append('{')
        sb.append("\"gpu\":").append(masterOn).append(",\"live\":").append(OverlayGpuBatchManager.liveLayerCount())
            .append(",\"retainedKB\":").append(OverlayGpuBatchManager.retainedBytes / 1024)
        for (k in WIN_MANAGER.indices) {
            val i = WIN_MANAGER[k]
            sb.append(",\"").append(WIN_NAMES[k]).append("\":").append(if (first) 0L else m[i] - winPrevManager[i])
        }
        winPrevManager = m
        val miss = shadowMismatches.sum()
        sb.append(",\"shadowMiss\":").append(miss - winPrevShadowMiss[0]); winPrevShadowMiss[0] = miss
        // per owner: gpu frames / old-path frames / builds / uploads / content changes
        sb.append(",\"owners\":{")
        var any = false
        for (o in 0 until OWNERS) {
            val b = builds[o].sum(); val u = uploads[o].sum()
            val db = b - winPrevBuilds[o]; val du = u - winPrevUploads[o]
            val dc = cpuFrames[o] - winPrevCpu[o]; val dg = gpuFrames[o] - winPrevGpu[o]; val dk = contentChanges[o] - winPrevContentChanges[o]
            winPrevBuilds[o] = b; winPrevUploads[o] = u; winPrevCpu[o] = cpuFrames[o]; winPrevGpu[o] = gpuFrames[o]; winPrevContentChanges[o] = contentChanges[o]
            if (db == 0L && du == 0L && dc == 0L && dg == 0L) continue
            if (any) sb.append(',')
            any = true
            sb.append('"').append(OverlayOwner.entries[o].name).append("\":[").append(dg).append(',').append(dc).append(',').append(db).append(',').append(du).append(',').append(dk).append(']')
        }
        sb.append("},\"ownerCols\":\"gpuFrames,cpuFrames,builds,uploads,contentChanges\",\"oldPath\":{")
        any = false
        for (r in 0 until FALLBACK_COUNT) {
            val d = fallbackTotals[r] - winPrevFallback[r]
            winPrevFallback[r] = fallbackTotals[r]
            if (d == 0L) continue
            if (any) sb.append(',')
            any = true
            sb.append('"').append(FALLBACK_NAMES[r]).append("\":").append(d)
        }
        sb.append("}}")
        return sb.toString()
    }

    fun json(): String {
        val sb = StringBuilder(8192).append('{')
        sb.append("\"enabled\": ").append(enabled).append(", \"gpu\": ").append(masterOn).append(", \"autoOff\": ").append(OverlayGpuBatchManager.autoOff)
        sb.append(", \"improvedTransparency\": ").append(OverlayGpuBatchManager.improvedTransparency())
        sb.append(", \"config\": {\"instancing\": ").append(instancingOn).append(", \"tracers\": ").append(tracersOn)
        sb.append(", \"shadowVerifyFrames\": ").append(shadowEvery).append(", \"coldStartDraws\": ").append(coldLimit)
        sb.append(", \"undrawnAutoOffFrames\": ").append(OverlayGpuBatchManager.autoOffAfterUndrawnFrames).append(", \"logLinesPerSecond\": ").append(logLimit)
        sb.append(", \"volatileStreakFrames\": ").append(volatileLimit).append(", \"tunables\": ").append(Tunables.overlaysJson())
        sb.append(", \"seeThroughLabelsPass\": ").append(io.github.aeterna.gpu.HologramGpuBatchManager.seeThroughPhase)
        sb.append(", \"pooledSeeThroughSubmits\": ").append(com.adm.utils.render.NoDepthSubmits.pooled)
        sb.append(", \"persistentRings\": ").append(OverlayGpuBatchManager.persistentRings).append(", \"sortedTranslucent\": ").append(OverlayGpuBatchManager.sortedTranslucent)
        sb.append(", \"debugChecks\": ").append(Tunables.overlayDebug)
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
        val per = OWNER_PER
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
            sb.append(", \"contentDraws\": ").append(d(8)).append(", \"contentChanges\": ").append(d(9))
            sb.append(", \"builds\": {")
            for (r in 0 until RB_COUNT) { if (r > 0) sb.append(", "); sb.append('"').append(RB_NAMES[r]).append("\": ").append(d(OWNER_FIXED + r)) }
            sb.append("}, \"uploads\": {")
            for (r in 0 until RB_COUNT) { if (r > 0) sb.append(", "); sb.append('"').append(RB_NAMES[r]).append("\": ").append(d(OWNER_FIXED + RB_COUNT + r)) }
            sb.append("}, \"oldPathByReason\": {")
            var f2 = true
            for (r in 0 until FALLBACK_COUNT) {
                val v = d(OWNER_FIXED + RB_COUNT * 2 + r)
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
