package com.engineerclient.culling

import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.DungeonFrame
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.chunk.status.ChunkStatus
import kotlin.math.abs

// shared visibility for Chunk/Entity/Particle Culling: 36-bit visible tile mask <=1/frame from live blocks (Links), portal-frustum
// BFS (PortalRule / PortalBfs). Doorway links are read once and re-read only when an event says their blocks changed: a block
// update in a slot's read cells (ClientLevel.sendBlockUpdated) or its chunk loading/unloading (Fabric ClientChunkEvents).
// The old wall-clock re-read timers (CullTunables.link*Ms) remain as the A/B "off" path and as the shadow check's schedule.
object DungeonCullEngine {
    private val solver = PortalRule.Solver()
    private var cache: LevelLinks? = null
    private var brokenIn: ClientLevel? = null
    private var graphVersion = 1L

    // A/B: event-driven doorway links (false = old wall-clock poll); shadow: also poll on the old timers and count mismatches.
    @JvmField var eventLinks = true
    @JvmField var shadowLinks = false

    // -- solve counters (render thread; session totals, never reset): Chunk Build HUD + /aeterna prof chunkBuild.cull.
    // Link read / invalidation / shadow counters: LinkStats.
    @JvmField var solves = 0L
    @JvmField var solveNanos = 0L
    @JvmField var solveMaxNanos = 0L

    // Sodium, vanilla, Aeterna extract hooks may each ask same frame
    private var lastLevel: ClientLevel? = null
    private var lastBx = Int.MIN_VALUE
    private var lastBy = Int.MIN_VALUE
    private var lastBz = Int.MIN_VALUE
    private var lastYaw = Float.NaN
    private var lastPitch = Float.NaN
    private var lastFov = Float.NaN
    private var lastGraphVersion = -1L
    private var lastTunablesVersion = -1
    private var lastChunkEnabled = false
    private var lastPortalFrustum = true
    private var lastClosedDoors = true
    private var lastBrokenWalls = true
    private var lastEventLinks = true

    @JvmStatic
    fun reset() {
        cache = null
        lastLevel = null
        lastGraphVersion = -1L
        CullState.clear()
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
        update(level, pos.x, pos.y, pos.z, camera.yRot(), camera.xRot(), fov, aspect)
    }

    // true if chunk CullMask changed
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
    ): Boolean {
        val chunkOn = ChunkCulling.enabled
        val anyOn = chunkOn || EntityCulling.isDungeonActive() || ParticleCulling.isDungeonActive()
        if (!anyOn || level == null || level === brokenIn || !DungeonUtils.inDungeons || DungeonUtils.inBoss) {
            val changed = CullState.mask != null
            CullState.clear()
            lastLevel = level
            return changed
        }

        val bx = Math.floor(cx).toInt()
        val by = Math.floor(cy).toInt()
        val bz = Math.floor(cz).toInt()
        val portalFrustum = ChunkCulling.portalFrustum
        val closedDoors = ChunkCulling.cullClosedDoors
        val brokenWalls = ChunkCulling.trackBrokenWalls
        val events = eventLinks

        if (level === lastLevel
            && bx == lastBx && by == lastBy && bz == lastBz
            && abs(yaw - lastYaw) < CullTunables.resolveAngleDeg && abs(pitch - lastPitch) < CullTunables.resolveAngleDeg
            && abs(fovDeg - lastFov) < CullTunables.resolveFovDeg
            && graphVersion == lastGraphVersion
            && CullTunables.version == lastTunablesVersion
            && chunkOn == lastChunkEnabled
            && portalFrustum == lastPortalFrustum
            && closedDoors == lastClosedDoors
            && brokenWalls == lastBrokenWalls
            && events == lastEventLinks
        ) {
            return false
        }

        lastLevel = level
        lastBx = bx; lastBy = by; lastBz = bz
        lastYaw = yaw; lastPitch = pitch; lastFov = fovDeg
        lastGraphVersion = graphVersion
        lastTunablesVersion = CullTunables.version
        lastChunkEnabled = chunkOn
        lastPortalFrustum = portalFrustum
        lastClosedDoors = closedDoors
        lastBrokenWalls = brokenWalls
        if (events != lastEventLinks) cache?.table?.invalidateAll()
        lastEventLinks = events

        return try {
            val linkCache = cache?.takeIf { it.level === level } ?: LevelLinks(level).also { cache = it }
            val table = linkCache.table
            table.now = System.nanoTime() / 1_000_000L
            table.eventMode = events
            table.shadow = shadowLinks
            val t0 = System.nanoTime()
            val tiles = solver.relevantAt(
                cx, cy, cz, yaw, pitch, fovDeg, aspect,
                useFrustum = portalFrustum,
                cullClosedDoors = closedDoors,
                trackBrokenWalls = brokenWalls,
                broken = table.broken,
                // the poll path re-reads expired slots only when asked: never reuse its topology (old per-solve behaviour)
                topologyKey = if (events) table.version else Long.MIN_VALUE,
                links = table,
            )
            val dt = System.nanoTime() - t0
            solves++
            solveNanos += dt
            if (dt > solveMaxNanos) solveMaxNanos = dt

            CullState.visibleTiles = tiles
            if (!chunkOn || tiles == 0L) {
                val changed = CullState.mask != null
                CullState.setMask(null)
                if (changed) CullState.vanillaDirty = true
                changed
            } else {
                val cur = CullState.mask
                if (cur != null && cur.tiles == tiles) {
                    false
                } else {
                    CullState.setMask(CullMask(tiles))
                    CullState.vanillaDirty = true
                    true
                }
            }
        } catch (t: Throwable) {
            brokenIn = level
            EngineerClient.logger.warn("[ec] dungeon culling: off for this world", t)
            val changed = CullState.mask != null
            CullState.clear()
            changed
        }
    }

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
