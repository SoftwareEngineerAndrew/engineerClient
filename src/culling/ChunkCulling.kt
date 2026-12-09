package com.engineerclient.culling

import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.DropdownSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.events.LevelEvent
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
    private val tuningDropdown by DropdownSetting("Tuning", desc = "Guessed numbers of the room sightline solver (not measured). Defaults are the old built-in values; the Culling HUD shows them.")
    private val tSteps by NumberSetting("Doorway Hops", CullTunables.DEF_MAX_STEPS, 0..36, 1, desc = "Doorways a sightline may pass through past your room. Guessed.").withDependency { tuningDropdown }
    private val tMargin by NumberSetting("Doorway Margin", CullTunables.DEF_MARGIN, 0.0..8.0, 0.25, desc = "Padding around each doorway when testing if it is on screen. Guessed.", unit = " blocks").withDependency { tuningDropdown }
    private val tAngle by NumberSetting("Extra FOV", CullTunables.DEF_ANGLE_MARGIN_DEG, 0.0..60.0, 1.0, desc = "Added to your FOV so quick turns don't pop rooms in. Guessed.", unit = " deg").withDependency { tuningDropdown }
    private val tRoof by NumberSetting("Roof Height", CullTunables.DEF_ROOF_Y, 70.0..256.0, 1.0, desc = "Above this height nothing is culled (you can see over walls). Guessed.").withDependency { tuningDropdown }
    private val tFovMin by NumberSetting("FOV Floor", CullTunables.DEF_FOV_MIN, 1.0..170.0, 1.0, desc = "Smallest FOV the solver assumes. Guessed.", unit = " deg").withDependency { tuningDropdown }
    private val tFovMax by NumberSetting("FOV Ceiling", CullTunables.DEF_FOV_MAX, 10.0..179.0, 1.0, desc = "Largest FOV the solver assumes. Guessed.", unit = " deg").withDependency { tuningDropdown }
    private val tAspect by NumberSetting("Aspect Floor", CullTunables.DEF_ASPECT_FLOOR, 0.1..4.0, 0.05, desc = "Narrowest window shape the solver assumes. Guessed.").withDependency { tuningDropdown }
    private val tDepth by NumberSetting("Near Plane", CullTunables.DEF_DEPTH_EPSILON, 0.01..2.0, 0.01, desc = "Doorway corners closer than this count as behind you. Guessed.", unit = " blocks").withDependency { tuningDropdown }
    private val tJoinTop by NumberSetting("Open Wall Top", CullTunables.DEF_JOIN_TOP_Y, 70.0..320.0, 1.0, desc = "Height of the box used for open walls between joined tiles. Guessed.").withDependency { tuningDropdown }
    private val tMaxRoom by NumberSetting("Max Room Tiles", CullTunables.DEF_MAX_ROOM, 1..36, 1, desc = "A joined room bigger than this is not a Hypixel room: nothing is culled. Guessed.").withDependency { tuningDropdown }
    private val tResolveAngle by NumberSetting("Re-solve Turn", CullTunables.DEF_RESOLVE_ANGLE_DEG.toDouble(), 0.0..5.0, 0.05, desc = "Camera turn that re-runs the sightline solver. Guessed.", unit = " deg").withDependency { tuningDropdown }
    private val tResolveFov by NumberSetting("Re-solve FOV", CullTunables.DEF_RESOLVE_FOV_DEG.toDouble(), 0.0..10.0, 0.1, desc = "FOV change that re-runs the sightline solver. Guessed.", unit = " deg").withDependency { tuningDropdown }
    private val tLinkGap by NumberSetting("Wall Recheck", CullTunables.DEF_LINK_GAP_MS.toInt(), 50..60000, 50, desc = "How long a read wall is trusted before re-reading. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tLinkOpen by NumberSetting("Door Recheck", CullTunables.DEF_LINK_OPEN_MS.toInt(), 100..120000, 100, desc = "How long a read doorway is trusted (block changes re-read it at once). Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tLinkUnknown by NumberSetting("Unloaded Recheck", CullTunables.DEF_LINK_UNKNOWN_MS.toInt(), 10..5000, 10, desc = "How often an unloaded wall is re-read. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tLinkStagger by NumberSetting("Recheck Stagger", CullTunables.DEF_LINK_STAGGER_MS.toInt(), 0..200, 1, desc = "Per-wall offset so re-reads don't all land on one frame. Guessed.", unit = " ms").withDependency { tuningDropdown }
    private val tPovSteps by NumberSetting("POV Doorway Hops", CullTunables.DEF_POV_MAX_STEPS, 0..36, 1, desc = "Doorways a POV Preview's sightline may pass through (same solver as above). Guessed.").withDependency { tuningDropdown }
    private val tShadowLog by NumberSetting("Shadow Log Lines", CullTunables.DEF_SHADOW_LOG_BUDGET, 0..10000, 10, desc = "Doorway shadow-check mismatches written to the log per world (all are counted). Guessed.").withDependency { tuningDropdown }

    private val engineDropdown by DropdownSetting("Engine", desc = "How doorways are re-read (A/B switches for testing).")
    private val eventDoorways by BooleanSetting("Event-Driven Doorways", true, desc = "Doorways are re-read only when a block in them changes or their chunk loads. Off = re-read on timers (old: Wall/Door/Unloaded Recheck).").withDependency { engineDropdown }
    private val shadowDoorways by BooleanSetting("Doorway Shadow Check", false, desc = "Debug: also re-reads doorways on the old timers and counts (and logs) every time that read disagrees with the event-driven one. Costs the old re-reads.").withDependency { engineDropdown }

    private fun syncTunables() {
        val t = CullTunables
        val before = t.describe()
        t.maxSteps = tSteps; t.margin = tMargin; t.angleMarginDeg = tAngle; t.roofY = tRoof
        t.fovMin = tFovMin; t.fovMax = tFovMax; t.aspectFloor = tAspect; t.depthEpsilon = tDepth; t.joinTopY = tJoinTop
        t.maxRoom = tMaxRoom; t.resolveAngleDeg = tResolveAngle.toFloat(); t.resolveFovDeg = tResolveFov.toFloat()
        t.linkGapMs = tLinkGap.toLong(); t.linkOpenMs = tLinkOpen.toLong(); t.linkUnknownMs = tLinkUnknown.toLong(); t.linkStaggerMs = tLinkStagger.toLong()
        t.povMaxSteps = tPovSteps; t.shadowLogBudget = tShadowLog
        DungeonCullEngine.eventLinks = eventDoorways
        DungeonCullEngine.shadowLinks = eventDoorways && shadowDoorways
        if (before != t.describe()) {
            t.version++
            com.engineerclient.EngineerClient.logger.info("[CULL][TUNABLES] changed {}", t.describe())
        }
    }

    private var lastStatsKey = Long.MIN_VALUE
    private var cachedStatsLine: String? = null
    private var cachedStatsWidth = 0
    private var tunableTick = 0
    private var cachedTunLine = ""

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
            cachedTunLine = CullTunables.describe()
            w = maxOf(mc.font.width(line), mc.font.width(cachedTunLine))
        } else {
            line = snapshotStatsLine() ?: return@HUD 0 to 0
            w = cachedStatsWidth
        }
        text(line, 0, 0, Colors.WHITE, shadow = true)
        text(cachedTunLine, 0, mc.font.lineHeight, Colors.WHITE, shadow = true)
        w to mc.font.lineHeight * 2
    }.withStateHash {
        if (CullState.mask == null && CullState.visibleTiles == 0L) 0L
        else ((EngineerHudCache.tickToken() / 10L) shl 1) + (if (CullState.mask != null) 2L else 1L)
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
        on<LevelEvent.Load> { resetHudSnapshot(); DungeonCullEngine.reset() }
        on<com.adm.events.TickEvent.End> { if (++tunableTick % 20 == 0) syncTunables() }
        on<LevelEvent.Unload> { resetHudSnapshot(); DungeonCullEngine.reset() }
    }

    override fun onDisable() {
        super.onDisable()
        resetHudSnapshot()
        CullState.setMask(null)
        CullState.vanillaDirty = true
    }

    private fun resetHudSnapshot() {
        lastStatsKey = Long.MIN_VALUE
        cachedStatsLine = null
        cachedStatsWidth = 0
    }

    // Called by Sodium RenderSectionManager.prepareFrame (render thread); also vanilla SectionOcclusionGraph path.
    @JvmStatic
    fun frame(x: Double, y: Double, z: Double): Boolean {
        CullState.newFrame()
        val mc = Minecraft.getInstance()
        val cam = mc.gameRenderer.mainCamera()
        val fov = mc.options.fov().get().toFloat()
        val aspect = mc.window.let { w -> if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 16f / 9f }
        return DungeonCullEngine.update(mc.level, x, y, z, cam.yRot(), cam.xRot(), fov, aspect)
    }

    // Snapshots once per 10-tick window (2 Hz) so neighbor HUD rebuilds cannot leak per-frame cull numbers or re-scan chunks.
    private fun snapshotStatsLine(): String? {
        val m = CullState.mask
        val tiles = CullState.visibleTiles
        if (m == null && tiles == 0L) {
            resetHudSnapshot()
            return null
        }
        val key = ((EngineerHudCache.tickToken() / 10L) shl 1) or (if (m != null) 1L else 0L)
        if (key == lastStatsKey && cachedStatsLine != null) {
            return cachedStatsLine
        }
        val line = buildStatsLine(m, tiles)
        lastStatsKey = key
        cachedStatsLine = line
        cachedTunLine = CullTunables.describe()
        cachedStatsWidth = maxOf(mc.font.width(line), mc.font.width(cachedTunLine))
        return line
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
