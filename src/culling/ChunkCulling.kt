package com.engineerclient.culling

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.LevelEvent
import com.adm.events.core.listen
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.text
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.Minecraft

object ChunkCulling : Module(
    name = "Chunk Culling",
    key = null,
    category = Category.custom("Performance", 10, 230),
    description = "In a dungeon, culls out-of-sight rooms behind walls, closed doors, and outside your view. Works on Sodium and Vanilla.",
    toggled = true,
) {
    private val algorithmDropdown by DropdownSetting("Dungeon Rooms", desc = "Controls which dungeon rooms are drawn while clearing.")
    val portalFrustum by BooleanSetting("Sightline Culling", true, desc = "Only draws dungeon rooms you can actually see through doorways instead of rooms behind you.").withDependency { algorithmDropdown }
    val cullClosedDoors by BooleanSetting("Hide Closed Doors", true, desc = "Skips drawing rooms behind locked Wither, Blood, and Entrance doors until they open.").withDependency { algorithmDropdown }
    val trackBrokenWalls by BooleanSetting("Broken Walls", true, desc = "Instantly reveals rooms when you break through a wall with a Stonk or Dungeonbreaker.").withDependency { algorithmDropdown }

    // Guessed numbers of the dungeon portal solver (CullTunables); defaults = old built-in values, shown on the Culling HUD.
    private val diagnosticsDropdown by DropdownSetting("Diagnostics", desc = "Verification and debug switches (default off): shadow checks that prove a fast path matches vanilla, tripwires and trace logs. Not performance choices; most cost FPS while on.")
    private val shadowDoorways by BooleanSetting("Doorway Shadow Check", false, desc = "Debug: also re-reads doorways on the old timers and counts (and logs) every time that read disagrees with the event-driven one. Costs the old re-reads.").withDependency { diagnosticsDropdown }
    private val rayTripwire by BooleanSetting("Ray Tripwire", false, desc = "Debug: casts sample rays through the screen and logs [CULL][FALSE_CULL] when a culled chunk was visible.").withDependency { diagnosticsDropdown }
    private val tRayFrames by NumberSetting("Ray Sample Frames", CullTunables.DEF_RAY_SAMPLE_FRAMES, 1..600, 1, desc = "Frames between two tripwire samples. Guessed.").withDependency { diagnosticsDropdown }
    private val tRayCount by NumberSetting("Ray Count", CullTunables.DEF_RAY_COUNT, 1..4096, 1, desc = "Rays per tripwire sample. Guessed.").withDependency { diagnosticsDropdown }
    private val tRayDist by NumberSetting("Ray Distance", CullTunables.DEF_RAY_MAX_DIST, 16.0..512.0, 8.0, desc = "How far each tripwire ray walks. Guessed.", unit = " blocks").withDependency { diagnosticsDropdown }
    private val tRayLog by NumberSetting("Ray Log Lines", CullTunables.DEF_RAY_LOG_BUDGET, 0..10000, 10, desc = "[CULL][FALSE_CULL] lines logged per world (all are counted). Guessed.").withDependency { diagnosticsDropdown }
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed numbers of the room sightline solver (not measured). Defaults are the old built-in values; the Culling HUD shows them.")
    private val tSteps by NumberSetting("Doorway Hops", CullTunables.DEF_MAX_STEPS, 0..36, 1, desc = "Doorways a sightline may pass through past your room. Guessed. Exact View off only.").withDependency { tuningDropdown }
    private val tMargin by NumberSetting("Doorway Margin", CullTunables.DEF_MARGIN, 0.0..8.0, 0.25, desc = "Padding around each doorway when testing if it is on screen. Guessed. Exact View off only.", unit = " blocks").withDependency { tuningDropdown }
    private val tAngle by NumberSetting("Extra FOV", CullTunables.DEF_ANGLE_MARGIN_DEG, 0.0..60.0, 1.0, desc = "Added to your FOV so quick turns don't pop rooms in. Guessed. Exact View off only.", unit = " deg").withDependency { tuningDropdown }
    private val tRoof by NumberSetting("Roof Height", CullTunables.DEF_ROOF_Y, 70.0..256.0, 1.0, desc = "Above this height nothing is culled (you can see over walls). Guessed.").withDependency { tuningDropdown }
    private val tFovMin by NumberSetting("FOV Floor", CullTunables.DEF_FOV_MIN, 1.0..170.0, 1.0, desc = "Smallest FOV the solver assumes. Guessed. Exact View off only.", unit = " deg").withDependency { tuningDropdown }
    private val tFovMax by NumberSetting("FOV Ceiling", CullTunables.DEF_FOV_MAX, 10.0..179.0, 1.0, desc = "Largest FOV the solver assumes. Guessed. Exact View off only.", unit = " deg").withDependency { tuningDropdown }
    private val tAspect by NumberSetting("Aspect Floor", CullTunables.DEF_ASPECT_FLOOR, 0.1..4.0, 0.05, desc = "Narrowest window shape the solver assumes. Guessed. Exact View off only.").withDependency { tuningDropdown }
    private val tDepth by NumberSetting("Near Plane", CullTunables.DEF_DEPTH_EPSILON, 0.01..2.0, 0.01, desc = "Doorway corners closer than this count as behind you. Guessed. Exact View off only.", unit = " blocks").withDependency { tuningDropdown }
    private val tJoinTop by NumberSetting("Open Wall Top", CullTunables.DEF_JOIN_TOP_Y, 70.0..320.0, 1.0, desc = "Height of the box used for open walls between joined tiles. Guessed.").withDependency { tuningDropdown }
    private val tMaxRoom by NumberSetting("Max Room Tiles", CullTunables.DEF_MAX_ROOM, 1..36, 1, desc = "A joined room bigger than this is not a Hypixel room: nothing is culled. Guessed.").withDependency { tuningDropdown }
    private val tResolveAngle by NumberSetting("Re-solve Turn", CullTunables.DEF_RESOLVE_ANGLE_DEG.toDouble(), 0.0..5.0, 0.05, desc = "Camera turn that re-runs the sightline solver. Guessed. Exact View off only.", unit = " deg").withDependency { tuningDropdown }
    private val tResolveFov by NumberSetting("Re-solve FOV", CullTunables.DEF_RESOLVE_FOV_DEG.toDouble(), 0.0..10.0, 0.1, desc = "FOV change that re-runs the sightline solver. Guessed. Exact View off only.", unit = " deg").withDependency { tuningDropdown }
    private val tLinkGap by NumberSetting("Wall Recheck", CullTunables.DEF_LINK_GAP_MS.toInt(), 50..60000, 50, desc = "How long a read wall is trusted before re-reading. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tLinkOpen by NumberSetting("Door Recheck", CullTunables.DEF_LINK_OPEN_MS.toInt(), 100..120000, 100, desc = "How long a read doorway is trusted (block changes re-read it at once). Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tLinkUnknown by NumberSetting("Unloaded Recheck", CullTunables.DEF_LINK_UNKNOWN_MS.toInt(), 10..5000, 10, desc = "How often an unloaded wall is re-read. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tLinkStagger by NumberSetting("Recheck Stagger", CullTunables.DEF_LINK_STAGGER_MS.toInt(), 0..200, 1, desc = "Per-wall offset so re-reads don't all land on one frame. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tPovSteps by NumberSetting("POV Doorway Hops", CullTunables.DEF_POV_MAX_STEPS, 0..36, 1, desc = "Doorways a POV Preview's sightline may pass through (same solver as above). Guessed.").withDependency { tuningDropdown }
    private val tShadowLog by NumberSetting("Shadow Log Lines", CullTunables.DEF_SHADOW_LOG_BUDGET, 0..10000, 10, desc = "Doorway shadow-check mismatches written to the log per world (all are counted). Guessed.").withDependency { tuningDropdown }
    private val tHookDead by NumberSetting("Hook Dead Frames", CullTunables.DEF_HOOK_DEAD_FRAMES, 1..120, 1, desc = "Frames a culling hook may miss before culling turns itself off ([CULL][HOOK_DEAD]).").withDependency { tuningDropdown }

    private val engineDropdown by DropdownSetting("Engine", desc = "How doorways are re-read (A/B switches for testing).")
    private val eventDoorways by BooleanSetting("Event-Driven Doorways", true, desc = "Doorways are re-read only when a block in them changes or their chunk loads. Off = re-read on timers (old: Wall/Door/Unloaded Recheck).").withDependency { engineDropdown }

    private val viewDropdown by DropdownSetting("Sightlines", desc = "How visible rooms are worked out (A/B switches and self-checks).")
    private val exactView by BooleanSetting("Exact View", true, desc = "Uses the picture actually on screen (real FOV incl. sprint/speed, window shape, view bob). Off = option FOV + Extra FOV.").withDependency { viewDropdown }
    // Room PVS (hide rooms no straight line from your spot reaches through the doorways) is always on: A/B 1210-090154 -74 us/frame, t=-3.5 (D104)

    /** EngineerClient init (after the config load): the engine copies follow every SubscribeWhile.changed() (settings, module and
     *  HUD toggles), never polled per tick. Not module-bound: Entity/Particle Culling use the engine and its tunables with this off. */
    @JvmStatic
    fun installEngineSync() = com.adm.events.core.SubscribeWhile.watch { syncToEngine() }

    // the switches' last logged state (-1: none yet, so the first sync logs the loaded state)
    private var loggedFlags = -1

    private fun syncToEngine() {
        ParticleCulling.cullHudOn = enabled && hud.enabled
        val t = CullTunables
        val before = t.describe() + t.describeView()
        t.maxSteps = tSteps; t.margin = tMargin; t.angleMarginDeg = tAngle; t.roofY = tRoof
        // a floor above the ceiling would clamp the solver below the real FOV
        t.fovMin = tFovMin; t.fovMax = maxOf(tFovMax, tFovMin); t.aspectFloor = tAspect; t.depthEpsilon = tDepth; t.joinTopY = tJoinTop
        t.maxRoom = tMaxRoom; t.resolveAngleDeg = tResolveAngle.toFloat(); t.resolveFovDeg = tResolveFov.toFloat()
        t.linkGapMs = tLinkGap.toLong(); t.linkOpenMs = tLinkOpen.toLong(); t.linkUnknownMs = tLinkUnknown.toLong(); t.linkStaggerMs = tLinkStagger.toLong()
        t.povMaxSteps = tPovSteps; t.shadowLogBudget = tShadowLog
        t.raySampleFrames = tRayFrames; t.rayCount = tRayCount; t.rayMaxDist = tRayDist; t.rayLogBudget = tRayLog; t.hookDeadFrames = tHookDead
        DungeonCullEngine.exactView = exactView
        CullTripwire.enabled = rayTripwire
        DungeonCullEngine.eventLinks = eventDoorways
        DungeonCullEngine.shadowLinks = eventDoorways && shadowDoorways
        val after = t.describe() + t.describeView()
        // the solve key already holds exactView, pvs and event links, and shadow/rays don't change a solve: only numbers re-solve
        if (before != after) t.version++
        val flags = (if (exactView) 1 else 0) or (if (rayTripwire) 4 else 0) or
            (if (eventDoorways) 8 else 0) or (if (shadowDoorways) 16 else 0)
        if (before != after || flags != loggedFlags) {
            loggedFlags = flags
            com.engineerclient.EngineerClient.logger.info("[CULL][TUNABLES] changed v={} {} {} exactView={} rays={} events={} shadow={}",
                t.version, t.describe(), t.describeView(), exactView, rayTripwire, eventDoorways, eventDoorways && shadowDoorways)
        }
    }

    private var cachedStatsLine: String? = null
    private var cachedStatsWidth = 0
    private var cachedTunLine = ""
    // view / PVS / tripwire + hooks / mask churn lines, rebuilt with the 2 Hz snapshot
    private val cachedExtra = arrayOf("", "", "", "")

    private val hud by HUD(
        "Culling HUD",
        "Shows sections, dungeon chunks, entities, and particles culled in the current frame.",
        true,
        10,
        120,
        1f,
    ) { example ->
        val line: String
        val w: Int
        if (example) {
            line = "Culling: 142/641 sections, 24/169 chunks | 38 ents, 64 ptcs | ptc spawn 40/90 render 24/300 lazy"
            buildExtra()
            w = maxOf(mc.font.width(line), extraWidth())
        } else {
            // shown only while the engine has a mask or tiles (the key's condition): a re-capture of this tier for another widget
            // must not draw the last snapshot once that is gone
            if (!statsShown()) return@HUD 0 to 0
            line = cachedStatsLine ?: return@HUD 0 to 0
            w = cachedStatsWidth
        }
        val lh = mc.font.lineHeight
        text(line, 0, 0, Colors.WHITE, shadow = true)
        text(cachedTunLine, 0, lh, Colors.WHITE, shadow = true)
        for (i in cachedExtra.indices) text(cachedExtra[i], 0, lh * (2 + i), Colors.WHITE, shadow = true)
        w to lh * (2 + cachedExtra.size)
    }.withStateHash {
        // version of the shown text (SnapshotLines, built on the HUD pass): shown while the engine has a mask or tiles
        statsSnap.key(statsShown())
    }

    init {
        // Doorway links are re-read when their chunk (un)loads: Fabric's events directly (no bus event object), always active
        // so Entity/Particle Culling's use of the engine sees them even with this module off.
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_LOAD.register { _, chunk ->
            DungeonCullEngine.onChunkChanged(chunk.pos.x(), chunk.pos.z(), true)
        }
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_UNLOAD.register { _, chunk ->
            DungeonCullEngine.onChunkChanged(chunk.pos.x(), chunk.pos.z(), false)
        }
        // Not module-bound: Entity/Particle Culling use the engine and its tunables with this module off.
        Always.listen {
            on<LevelEvent.Load> { resetHudSnapshot(); DungeonCullEngine.reset() }
            on<LevelEvent.Unload> { resetHudSnapshot(); DungeonCullEngine.reset() }
        }
    }

    private object Always

    override fun onDisable() {
        super.onDisable()
        resetHudSnapshot()
        CullState.setMasks(null, null)
        CullState.vanillaDirty = true
    }

    private fun resetHudSnapshot() {
        cachedStatsLine = null
        cachedStatsWidth = 0
    }

    // Called by Sodium RenderSectionManager.prepareFrame (render thread), never in an Iris shadow pass; CullState epochs
    // say which mask changed.
    @JvmStatic
    fun frame(x: Double, y: Double, z: Double) {
        CullHealth.onFrameHook()
        if (!DungeonCullEngine.wanted()) return
        val mc = Minecraft.getInstance()
        val cam = mc.gameRenderer.mainCamera()
        // option FOV / window aspect: Exact View off only; the exact path reads CullView
        val fov = mc.options.fov().get().toFloat()
        val aspect = mc.window.let { w -> if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 16f / 9f }
        CullView.capture(mc)
        DungeonCullEngine.update(mc.level, x, y, z, cam.yRot(), cam.xRot(), fov, aspect)
    }

    // Snapshots once per 10-tick window (2 Hz) so neighbor HUD rebuilds cannot leak per-frame cull numbers or re-scan chunks.
    private fun statsShown(): Boolean = CullState.viewMask != null || CullState.visibleTiles != 0L

    // the HUD's text, built by SnapshotLines on the HUD pass every Tunables.hudStatsSnapshotTicks (never inside stateHash)
    private val statsSnap = com.engineerclient.hud.SnapshotLines("Culling HUD", { io.github.aeterna.Tunables.hudStatsSnapshotTicks }) {
        val m = CullState.viewMask
        val tiles = CullState.visibleTiles
        if (m == null && tiles == 0L) {
            resetHudSnapshot()
            emptyList()
        } else {
            val line = buildStatsLine(m, tiles)
            rates()
            cachedStatsLine = line
            buildExtra()
            cachedStatsWidth = maxOf(mc.font.width(line), extraWidth())
            listOf(line, cachedTunLine, *cachedExtra)
        }
    }

    // per-second rates since the last snapshot: graph mask changes (graph passes), view mask changes (list re-reads),
    // stale-graph fallback frames (frustum walks)
    private var rateTick = Long.MIN_VALUE
    private var prevGraph = 0L
    private var prevView = 0L
    private var prevStale = 0L
    private var graphRate = 0.0
    private var viewRate = 0.0
    private var staleRate = 0.0

    private fun rates() {
        val now = EngineerHudCache.tickToken()
        val g = CullState.maskEpoch
        val v = CullState.viewEpoch
        val st = com.engineerclient.performance.ChunkBuildState.staleFallbackFrames
        if (rateTick != Long.MIN_VALUE && now > rateTick) {
            val k = 20.0 / (now - rateTick)
            graphRate = (g - prevGraph) * k; viewRate = (v - prevView) * k; staleRate = (st - prevStale) * k
        }
        rateTick = now; prevGraph = g; prevView = v; prevStale = st
    }

    private fun buildExtra() {
        cachedTunLine = CullTunables.describe()
        cachedExtra[0] = DungeonCullEngine.describeView()
        cachedExtra[1] = DungeonCullEngine.describePvs()
        val tw = CullTripwire
        val h = CullHealth
        cachedExtra[2] = String.format(java.util.Locale.ROOT,
            "Rays %s %d/%d samples, FALSE CULLS %d (tile %d), unseen kept %d/%d | hooks frame %d vanilla %d, stale refused %d/%d/%d, HOOK_DEAD %d%s | ptc keep %.1f%s",
            if (tw.enabled) "on" else "off", tw.samples, tw.rays, tw.falseCulls, tw.tileFalseCulls, tw.overKeepTiles, tw.keptTiles,
            h.frameHooks, h.vanillaHooks, h.staleRefusals, h.occlusionStale.get(), ParticleCulling.staleRenderRefusals, h.hookDeadEvents,
            if (h.chunkHookDead) " CHUNK HOOK DEAD" else "", CullTunables.particleKeepNear, if (ParticleCulling.spawnCullActive) " +legacy spawn skip" else "")
        val g = CullState.graphMask
        cachedExtra[3] = String.format(java.util.Locale.ROOT,
            "Masks graph %s %.1f/s (%d solves) view %.1f/s | stale-graph fallback frames %.1f/s",
            if (g == null) "-" else java.lang.Long.bitCount(g.tiles).toString() + " tiles", graphRate, DungeonCullEngine.graphSolves, viewRate, staleRate)
    }

    private fun extraWidth(): Int {
        var w = mc.font.width(cachedTunLine)
        for (l in cachedExtra) w = maxOf(w, mc.font.width(l))
        return w
    }

    private fun buildStatsLine(m: CullMask?, tiles: Long): String {
        val sb = StringBuilder("Culling: ")
        if (m != null) {
            val missing = DungeonCullEngine.loadedChunksMissing(m)
            sb.append(CullState.lastOffered - CullState.lastDropped)
                .append('/').append(CullState.lastOffered).append(" sections, ")
                .append(m.kept).append('/').append(CullMask.SPAN * CullMask.SPAN).append(" chunks")
            if (missing > 0) sb.append(" (").append(missing).append(" unloaded)")
        } else {
            sb.append(java.lang.Long.bitCount(tiles)).append("/36 tiles")
        }
        val ents = CullState.lastEntitiesCulled
        val ptcs = CullState.lastParticlesSpawnCulled + CullState.lastParticlesRenderCulled
        if (ents > 0 || ptcs > 0) {
            sb.append(" | ").append(ents).append(" ents, ").append(ptcs).append(" ptcs")
        }
        // spawn vs render cull (culled/checked this frame): render ~0 while spawn culls = the render hook is dead weight
        sb.append(" | ptc spawn ").append(CullState.lastParticlesSpawnCulled).append('/').append(CullState.lastParticlesSpawnChecked)
            .append(" render ").append(CullState.lastParticlesRenderCulled).append('/').append(CullState.lastParticlesRenderChecked)
            .append(if (ParticleCulling.lazyRenderCheck) " lazy" else " all")
        return sb.toString()
    }
}
