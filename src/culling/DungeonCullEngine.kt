package com.engineerclient.culling

import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.performance.ChunkBuildState
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.levelgen.Heightmap
import kotlin.math.abs

// shared visibility for Chunk/Entity/Particle Culling: 36-bit graph + view tile masks <=1/frame from live blocks (Links), portal-frustum
// BFS (PortalRule / PortalBfs) through the frame's rendered view (CullView), narrowed by the room PVS (DungeonPvs). Doorway
// links are read once and re-read only when an event says their blocks changed: a block update in a slot's read cells
// (ClientLevel.sendBlockUpdated) or its chunk loading/unloading (Fabric ClientChunkEvents).
// The old wall-clock re-read timers (CullTunables.link*Ms) remain as the A/B "off" path and as the shadow check's schedule.
object DungeonCullEngine {
    private val solver = PortalRule.Solver()
    private var cache: LevelLinks? = null
    private var brokenIn: ClientLevel? = null
    private var graphVersion = 1L

    // A/B: event-driven doorway links (false = old wall-clock poll); shadow: also poll on the old timers and count mismatches.
    @JvmField var eventLinks = true
    @JvmField var shadowLinks = false
    // A/B: solve the view mask through the rendered view, re-solving on any camera change (off: option FOV + Extra FOV, margins, angle key,
    // hop limit); narrow by the room PVS.
    @JvmField var exactView = true
    @JvmField var usePvs = true

    // last solve (HUD, tripwire logs, CullHealth); render thread
    @JvmField var lastActive = false
    @JvmField var lastBfsMask = 0L
    @JvmField var lastPvsMask = -1L
    @JvmField var lastStartMask = 0L

    // -- solve counters (render thread; session totals, never reset): Chunk Build HUD + /aeterna prof chunkBuild.cull.
    // Link read / invalidation / shadow counters: LinkStats.
    @JvmField var solves = 0L
    @JvmField var solveNanos = 0L
    @JvmField var solveMaxNanos = 0L
    @JvmField var exactSolves = 0L
    @JvmField var legacySolves = 0L
    @JvmField var viewFallbacks = 0L
    @JvmField var keyHits = 0L
    @JvmField var graphSolves = 0L

    // Sodium, vanilla, Aeterna extract hooks may each ask same frame
    private var lastLevel: ClientLevel? = null
    private var lastBx = Int.MIN_VALUE
    private var lastBy = Int.MIN_VALUE
    private var lastBz = Int.MIN_VALUE
    private var lastYaw = Float.NaN
    private var lastPitch = Float.NaN
    private var lastFov = Float.NaN
    private var lastAspect = Float.NaN
    private val lastView = ViewMatrix()
    private var lastExactOn = true
    private var lastSpanX = Int.MIN_VALUE
    private var lastSpanZ = Int.MIN_VALUE
    private var lastAboveRoof = false
    private var lastCell = Int.MIN_VALUE
    private var lastGraphTiles = 0L
    private var lastPvsOn = true
    private var lastPvsReady = false
    private var lastGraphVersion = -1L
    private var lastTunablesVersion = -1
    private var lastChunkEnabled = false
    private var lastPortalFrustum = true
    private var lastClosedDoors = true
    private var lastBrokenWalls = true
    private var lastEventLinks = true
    private var idle = false

    @JvmStatic
    fun reset() {
        cache = null
        brokenIn = null
        solver.release()
        lastLevel = null
        lastGraphVersion = -1L
        lastView.valid = false
        DungeonPvs.resetCache()
        CullTripwire.resetWorld()
        CullHealth.resetWorld()
        CullState.clear()
    }

    // false = every culling module is off: skip the per-frame work. The first call after the last one turned off still runs
    // (update() clears the masks and reports the change) after resetting the modules' frame flags.
    @JvmStatic
    fun wanted(): Boolean {
        if (ChunkCulling.enabled || EntityCulling.enabled || ParticleCulling.enabled) {
            idle = false
            return true
        }
        if (idle) return false
        idle = true
        EntityCulling.beginFrame(null, null)
        ParticleCulling.beginFrame(null)
        return true
    }

    // doorway open/close + wall broken across tile boundary (Stonk/Dungeonbreaker) + any change in a slot's read cells (LinkTable)
    @JvmStatic
    fun onBlockChanged(x: Int, y: Int, z: Int, oldSolid: Boolean, newSolid: Boolean) {
        val table = cache?.table ?: return
        if (table.onBlockChanged(x, y, z, oldSolid, newSolid)) graphVersion++
    }

    // Fabric ClientChunkEvents (client thread)
    @JvmStatic
    fun onChunkChanged(cx: Int, cz: Int, loaded: Boolean) {
        val table = cache?.table ?: return
        if (table.onChunkChanged(cx, cz, loaded)) graphVersion++
    }

    @JvmStatic
    fun updateFromCamera(level: ClientLevel?, camera: Camera?) {
        // Iris shadow pass: its camera is not the player's view, and the player's masks stay as they are
        if (ChunkBuildState.shadowPass() || !wanted()) return
        val mc = Minecraft.getInstance()
        val tick = level?.gameTime ?: -1L
        val guiOpen = mc.gui.screen() != null
        val pos = camera?.position()
        val zpew = com.engineerclient.misc.Zpew.cameraPos()
        val nearX = zpew?.x ?: pos?.x ?: Double.NaN
        val nearY = zpew?.y ?: pos?.y ?: Double.NaN
        val nearZ = zpew?.z ?: pos?.z ?: Double.NaN
        EntityCulling.beginFrame(mc.player, mc.cameraEntity, tick, guiOpen)
        ParticleCulling.beginFrame(mc.player, nearX, nearY, nearZ, tick, guiOpen)
        if (level == null || camera == null || pos == null) return
        val fov = mc.options.fov().get().toFloat()
        val aspect = mc.window.let { w -> if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 16f / 9f }
        CullView.capture(mc)
        update(level, pos.x, pos.y, pos.z, camera.yRot(), camera.xRot(), fov, aspect)
        ParticleCulling.prepareRender()
    }

    // Publishes CullState's graph and view masks (epochs say what changed). fovDeg / aspect: option FOV and window shape,
    // Exact View off only.
    @JvmStatic
    fun update(
        level: ClientLevel?,
        cx: Double,
        cy: Double,
        cz: Double,
        yaw: Float,
        pitch: Float,
        fovDeg: Float,
        aspect: Float,
    ) {
        // a dead Sodium frame hook (CullHealth) = no chunk mask; tile culling keeps its own per-frame solve
        val chunkOn = ChunkCulling.enabled && !CullHealth.chunkHookDead
        val anyOn = ChunkCulling.enabled || EntityCulling.isDungeonActive() || ParticleCulling.isDungeonActive()
        if (!anyOn || level == null || level === brokenIn || !DungeonUtils.inDungeons || DungeonUtils.inBoss) {
            if (CullState.viewMask != null) CullState.vanillaDirty = true
            CullState.clear()
            lastLevel = level
            lastGraphVersion = -1L
            lastActive = false
            CullHealth.validated()
            return
        }
        lastActive = true

        val bx = Math.floor(cx).toInt()
        val by = Math.floor(cy).toInt()
        val bz = Math.floor(cz).toInt()
        val portalFrustum = ChunkCulling.portalFrustum
        val closedDoors = ChunkCulling.cullClosedDoors
        val brokenWalls = ChunkCulling.trackBrokenWalls
        val events = eventLinks
        val view = CullView.current
        val exact = exactView && view.valid
        if (exactView && !view.valid) viewFallbacks++
        val pvsOn = usePvs
        val pvsTable = if (pvsOn) DungeonPvs.ready() else null
        val pvsReady = pvsTable != null
        val px = if (exact) view.camX else cx
        val py = if (exact) view.camY else cy
        val pz = if (exact) view.camZ else cz
        val spanX = TileRule.span(Math.floor(px).toInt())
        val spanZ = TileRule.span(Math.floor(pz).toInt())
        val aboveRoof = py > CullTunables.roofY
        val cell = pvsTable?.cellIndex(px, pz) ?: -2

        val sameSettings = level === lastLevel
            && graphVersion == lastGraphVersion
            && CullTunables.version == lastTunablesVersion
            && chunkOn == lastChunkEnabled
            && closedDoors == lastClosedDoors
            && brokenWalls == lastBrokenWalls
            && events == lastEventLinks
            && pvsOn == lastPvsOn
            && pvsReady == lastPvsReady
            && exact == lastExactOn
        val sameGraph = sameSettings && spanX == lastSpanX && spanZ == lastSpanZ && aboveRoof == lastAboveRoof && cell == lastCell
        val sameView = if (exact) view.sameAs(lastView)
        else bx == lastBx && by == lastBy && bz == lastBz
            && abs(yaw - lastYaw) < CullTunables.resolveAngleDeg && abs(pitch - lastPitch) < CullTunables.resolveAngleDeg
            && abs(fovDeg - lastFov) < CullTunables.resolveFovDeg && aspect == lastAspect
        if (sameGraph && sameView && portalFrustum == lastPortalFrustum) {
            keyHits++
            CullHealth.validated()
            CullTripwire.maybeSample(level, CullState.viewMask, CullState.visibleTiles, lastStartMask)
            return
        }

        lastLevel = level
        lastBx = bx; lastBy = by; lastBz = bz
        lastYaw = yaw; lastPitch = pitch; lastFov = fovDeg; lastAspect = aspect
        lastExactOn = exact
        if (exact) lastView.copyFrom(view)
        lastGraphVersion = graphVersion
        lastTunablesVersion = CullTunables.version
        lastChunkEnabled = chunkOn
        lastPortalFrustum = portalFrustum
        lastClosedDoors = closedDoors
        lastBrokenWalls = brokenWalls
        lastPvsOn = pvsOn
        lastPvsReady = pvsReady
        lastSpanX = spanX; lastSpanZ = spanZ; lastAboveRoof = aboveRoof; lastCell = cell
        if (events != lastEventLinks) cache?.table?.invalidateAll()
        lastEventLinks = events

        try {
            val linkCache = cache?.takeIf { it.level === level } ?: LevelLinks(level).also { cache = it }
            val table = linkCache.table
            table.now = System.nanoTime() / 1_000_000L
            table.eventMode = events
            table.shadow = shadowLinks
            val t0 = System.nanoTime()
            // the poll path re-reads expired slots only when asked: never reuse its topology (old per-solve behaviour)
            val topoKey = if (events) table.version else Long.MIN_VALUE
            val steps = if (exact) Int.MAX_VALUE else CullTunables.maxSteps
            if (!sameGraph || !events) {
                graphSolves++
                val reach = solver.connectedAt(px, py, pz, closedDoors, brokenWalls, table.broken, topoKey, steps, table)
                val start = if (reach != 0L) solver.lastStartMask else 0L
                var pvs = -1L
                if (pvsReady && reach != 0L) {
                    val key = if (events) table.version * 1_000_003L + graphVersion else Long.MIN_VALUE
                    pvs = DungeonPvs.mask(px, pz, table, key, table.broken, closedDoors, brokenWalls)
                }
                lastPvsMask = pvs
                lastStartMask = start
                lastGraphTiles = if (pvs != -1L) (reach and pvs) or start else reach
            }
            val graphTiles = lastGraphTiles
            val start = lastStartMask
            val pvs = lastPvsMask
            val bfs = if (graphTiles == 0L) 0L
            else if (!portalFrustum) graphTiles
            else if (exact) {
                exactSolves++
                solver.relevantAtView(view, true, closedDoors, brokenWalls, table.broken, topoKey, table)
            } else {
                legacySolves++
                solver.relevantAt(
                    cx, cy, cz, yaw, pitch, fovDeg, aspect,
                    useFrustum = true,
                    cullClosedDoors = closedDoors,
                    trackBrokenWalls = brokenWalls,
                    broken = table.broken,
                    topologyKey = topoKey,
                    links = table,
                )
            }
            var tiles = bfs
            if (pvs != -1L && bfs != 0L) {
                tiles = (bfs and pvs) or start
                val removed = java.lang.Long.bitCount(bfs) - java.lang.Long.bitCount(tiles)
                if (removed > 0) {
                    DungeonPvs.tilesRemoved += removed
                    DungeonPvs.solvesNarrowed++
                }
            }
            // view ⊆ graph: Sodium's graph never reaches what the graph mask prunes
            tiles = tiles and graphTiles
            lastBfsMask = bfs
            val dt = System.nanoTime() - t0
            solves++
            solveNanos += dt
            if (dt > solveMaxNanos) solveMaxNanos = dt

            CullState.visibleTiles = tiles
            CullHealth.validated()
            if (!chunkOn || graphTiles == 0L || tiles == 0L) {
                if (CullState.viewMask != null) CullState.vanillaDirty = true
                CullState.setMasks(null, null)
            } else {
                val g = CullState.graphMask
                val graph = if (g != null && g.tiles == graphTiles) g else CullMask(graphTiles)
                val v = CullState.viewMask
                val viewMask = if (v != null && v.tiles == tiles) v else if (tiles == graphTiles) graph else CullMask(tiles)
                if (viewMask !== v) CullState.vanillaDirty = true
                CullState.setMasks(graph, viewMask)
            }
            CullTripwire.maybeSample(level, CullState.viewMask, tiles, start)
        } catch (t: Throwable) {
            brokenIn = level
            EngineerClient.logger.warn("[ec] dungeon culling: off for this world", t)
            if (CullState.viewMask != null) CullState.vanillaDirty = true
            CullState.clear()
            CullHealth.validated()
        }
    }

    fun describeView(): String = String.format(java.util.Locale.ROOT,
        "View %s fov %.1f (option %d) aspect %.3f%s%s%s | solves exact %d legacy %d, key hits %d, no view %d",
        if (!exactView) "LEGACY" else if (CullView.current.valid) "exact" else "exact (no state)", CullView.fovDeg, CullView.optionFov, CullView.aspect,
        if (CullView.bobbing) " bob" else "", if (CullView.hurtTilt) " tilt" else "", if (CullView.nausea) " nausea" else "",
        exactSolves, legacySolves, keyHits, viewFallbacks)

    fun describePvs(): String = String.format(java.util.Locale.ROOT,
        "PVS %s %s | last frustum %d tiles, pvs %s, start %d | removed %d tiles in %d solves | evals %d (%.1fus) hits %d outside %d",
        if (usePvs) "on" else "off", DungeonPvs.describe(), java.lang.Long.bitCount(lastBfsMask),
        if (lastPvsMask == -1L) "-" else java.lang.Long.bitCount(lastPvsMask).toString(), java.lang.Long.bitCount(lastStartMask),
        DungeonPvs.tilesRemoved, DungeonPvs.solvesNarrowed, DungeonPvs.evals,
        if (DungeonPvs.evals > 0) DungeonPvs.evalNanos / 1e3 / DungeonPvs.evals else 0.0, DungeonPvs.cacheHits, DungeonPvs.outsideGrid)

    fun loadedChunksMissing(mask: CullMask): Int {
        val level = Minecraft.getInstance().level ?: return 0
        return mask.count { cx, cz -> level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) == null }
    }

    fun topologySolves(): Long = solver.topologySolves
    fun topologyReuses(): Long = solver.topologyReuses
    fun lastEdges(): Int = solver.lastEdges
    fun linkVersion(): Long = cache?.table?.version ?: 0L

    // ClientLevel reads for the world's LinkTable (render thread; block/chunk events arrive on the same client thread)
    private class LevelLinks(val level: ClientLevel) : Columns, DoorBlocks {
        val table = LinkTable(this, this)

        override fun empty(x: Int, z: Int): Boolean? {
            val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: return null
            val lx = x and 15
            val lz = z and 15
            // server heightmap: only trusted once the block under it is read back as non-air, else the full scan
            val top = chunk.getHeight(Heightmap.Types.WORLD_SURFACE, lx, lz)
            val idx = level.getSectionIndex(top)
            if (top >= level.minY && idx in chunk.sections.indices) {
                val sec = chunk.sections[idx]
                if (!sec.hasOnlyAir() && !sec.getBlockState(lx, top and 15, lz).isAir) return false
            }
            for (section in chunk.sections) {
                if (section.hasOnlyAir()) continue
                for (y in 0..15) if (!section.getBlockState(lx, y, lz).isAir) return false
            }
            return true
        }

        override fun isSealed(axis: Char, tx: Int, tz: Int): Boolean {
            for (along in DungeonFrame.DOOR_ALONG_MIN..DungeonFrame.DOOR_ALONG_MAX) {
                val x = Links.cellX(axis, tx, along)
                val z = Links.cellZ(axis, tz, along)
                val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: return false
                val lx = x and 15
                val lz = z and 15
                for (y in DungeonFrame.DOOR_Y_MIN..DungeonFrame.DOOR_Y_MAX) {
                    val secIdx = level.getSectionIndex(y)
                    val sections = chunk.sections
                    if (secIdx < 0 || secIdx >= sections.size) return false
                    val sec = sections[secIdx]
                    if (sec.hasOnlyAir() || !sec.getBlockState(lx, y and 15, lz).isSolidRender) return false
                }
            }
            return true
        }

    }
}
