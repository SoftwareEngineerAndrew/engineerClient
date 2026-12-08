package com.engineerclient.culling

import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.DungeonFrame
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.chunk.status.ChunkStatus
import kotlin.math.abs

object CullState {
    @Volatile @JvmField var mask: CullMask? = null
    @Volatile @JvmField var visibleTiles: Long = 0L
    @Volatile @JvmField var sodiumHook = false
    @Volatile @JvmField var vanillaDirty = false
    var frameHook = false; private set
    var listHook = false; private set
    private var offered = 0; private var dropped = 0
    var lastOffered = 0; private set; var lastDropped = 0; private set
    @JvmField var frameEntitiesCulled = 0; @JvmField var lastEntitiesCulled = 0
    @JvmField var frameParticlesSpawnCulled = 0; @JvmField var lastParticlesSpawnCulled = 0
    @JvmField var frameParticlesRenderCulled = 0; @JvmField var lastParticlesRenderCulled = 0

    @JvmStatic fun culls(cx: Int, cz: Int): Boolean { listHook = true; sodiumHook = true; return cullsVanilla(cx, cz) }
    @JvmStatic fun cullsVanilla(cx: Int, cz: Int): Boolean {
        val m = mask ?: return false; offered++
        if (m.keeps(cx, cz)) return false; dropped++; return true
    }

    @JvmStatic fun keepsBlock(bx: Int, bz: Int): Boolean {
        val m = visibleTiles; if (m == 0L) return true
        val sx = TileRule.span(bx); val sz = TileRule.span(bz)
        if (sx < 0 || sz < 0) return true
        val x0 = sx / 6; val x1 = sx % 6; val z0 = sz / 6; val z1 = sz % 6
        for (tz in z0..z1) {
            val row = tz * 6
            for (tx in x0..x1) if ((m and (1L shl (row + tx))) != 0L) return true
        }
        return false
    }

    @JvmStatic fun cullsChunkColumn(cx: Int, cz: Int): Boolean {
        if (visibleTiles == 0L) return false
        mask?.let { return !it.keeps(cx, cz) }
        val x0 = cx shl 4; val z0 = cz shl 4
        return !keepsBlock(x0, z0) && !keepsBlock(x0 + 15, z0) && !keepsBlock(x0, z0 + 15) && !keepsBlock(x0 + 15, z0 + 15)
    }

    @JvmStatic fun cullsBox(minX: Double, minZ: Double, maxX: Double, maxZ: Double): Boolean {
        if (visibleTiles == 0L || (!ChunkCulling.enabled && !EntityCulling.dungeonCullActive)) return false
        val x0 = Math.floor(minX).toInt(); val z0 = Math.floor(minZ).toInt()
        val x1 = Math.floor(maxX).toInt(); val z1 = Math.floor(maxZ).toInt()
        if (x1 - x0 <= 30 && z1 - z0 <= 30) return !keepsBlock(x0, z0) && !keepsBlock(x1, z0) && !keepsBlock(x0, z1) && !keepsBlock(x1, z1)
        var x = x0
        while (true) {
            var z = z0
            while (true) { if (keepsBlock(x, z)) return false; if (z >= z1) break; z = minOf(z + 31, z1) }
            if (x >= x1) break; x = minOf(x + 31, x1)
        }
        return true
    }

    @JvmStatic fun newFrame() {
        frameHook = true
        if (offered > 0) { lastOffered = offered; lastDropped = dropped; offered = 0; dropped = 0 }
        lastEntitiesCulled = frameEntitiesCulled; frameEntitiesCulled = 0
        lastParticlesSpawnCulled = frameParticlesSpawnCulled; frameParticlesSpawnCulled = 0
        lastParticlesRenderCulled = frameParticlesRenderCulled; frameParticlesRenderCulled = 0
    }

    fun clear() { mask = null; visibleTiles = 0L; vanillaDirty = false }
}

object DungeonCullEngine {
    private const val GAP_MS = 1000L; private const val OPEN_MS = 10_000L; private const val UNKNOWN_MS = 100L; private const val STAGGER_MS = 16L
    private val solver = PortalRule.Solver()
    private var cache: LinkCache? = null; private var brokenIn: ClientLevel? = null; private var graphVersion = 1L
    private var lastLevel: ClientLevel? = null; private var lastBx = Int.MIN_VALUE; private var lastBy = Int.MIN_VALUE; private var lastBz = Int.MIN_VALUE
    private var lastYaw = Float.NaN; private var lastPitch = Float.NaN; private var lastFov = Float.NaN
    private var lastGraphVersion = -1L; private var lastChunkEnabled = false; private var lastPortalFrustum = true
    private var lastClosedDoors = true; private var lastBrokenWalls = true

    @JvmStatic fun reset() { cache = null; lastLevel = null; lastGraphVersion = -1L; CullState.clear() }

    @JvmStatic fun onBlockChanged(x: Int, y: Int, z: Int, oldSolid: Boolean, newSolid: Boolean) {
        if (x !in -201..-9 || z !in -201..-9) return
        val lc = cache ?: return
        val ox = Math.floorMod(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH); val oz = Math.floorMod(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        checkAxis('E', ox, oz, x, z, y, oldSolid, newSolid, lc)
        checkAxis('S', oz, ox, z, x, y, oldSolid, newSolid, lc)
    }

    private fun checkAxis(axis: Char, oa: Int, ob: Int, a: Int, b: Int, y: Int, oldSolid: Boolean, newSolid: Boolean, lc: LinkCache) {
        if (oa != 30 && oa != 31 && oa != 0) return
        val ta = Math.floorDiv(a - DungeonFrame.ORIGIN - 15, DungeonFrame.PITCH); val tb = Math.floorDiv(b - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        val slot = if (axis == 'E') Links.index('E', ta, tb) else Links.index('S', tb, ta)
        if (slot < 0) return
        if (ob in 14..16 && y in 69..72) { lc.invalidateSlot(slot); graphVersion++ }
        else if (oldSolid && !newSolid) { lc.markBroken(slot); graphVersion++ }
    }

    @JvmStatic fun updateFromCamera(level: ClientLevel?, camera: Camera?) {
        val mc = Minecraft.getInstance(); val tick = level?.gameTime ?: -1L; val guiOpen = mc.gui.screen() != null
        val pos = camera?.position(); val zpew = com.engineerclient.misc.Zpew.cameraPos()
        EntityCulling.beginFrame(mc.player, mc.cameraEntity, tick, guiOpen)
        ParticleCulling.beginFrame(mc.player, zpew?.x ?: pos?.x ?: Double.NaN, zpew?.y ?: pos?.y ?: Double.NaN, zpew?.z ?: pos?.z ?: Double.NaN, tick, guiOpen)
        if (level == null || camera == null || pos == null) return
        val aspect = mc.window.let { if (it.height > 0) it.width.toFloat() / it.height.toFloat() else 16f / 9f }
        update(level, pos.x, pos.y, pos.z, camera.yRot(), camera.xRot(), mc.options.fov().get().toFloat(), aspect)
    }

    @JvmStatic fun update(level: ClientLevel?, cx: Double, cy: Double, cz: Double, yaw: Float, pitch: Float, fovDeg: Float, aspect: Float): Boolean {
        val chunkOn = ChunkCulling.enabled
        if (!(chunkOn || EntityCulling.isDungeonActive() || ParticleCulling.isDungeonActive()) || level == null || level === brokenIn || !DungeonUtils.inDungeons || DungeonUtils.inBoss) {
            return (CullState.mask != null).also { CullState.clear(); lastLevel = level }
        }
        val bx = Math.floor(cx).toInt(); val by = Math.floor(cy).toInt(); val bz = Math.floor(cz).toInt()
        val pf = ChunkCulling.portalFrustum; val cd = ChunkCulling.cullClosedDoors; val bw = ChunkCulling.trackBrokenWalls
        if (level === lastLevel && bx == lastBx && by == lastBy && bz == lastBz && abs(yaw - lastYaw) < 0.25f && abs(pitch - lastPitch) < 0.25f && abs(fovDeg - lastFov) < 0.5f && graphVersion == lastGraphVersion && chunkOn == lastChunkEnabled && pf == lastPortalFrustum && cd == lastClosedDoors && bw == lastBrokenWalls) return false
        lastLevel = level; lastBx = bx; lastBy = by; lastBz = bz; lastYaw = yaw; lastPitch = pitch; lastFov = fovDeg
        lastGraphVersion = graphVersion; lastChunkEnabled = chunkOn; lastPortalFrustum = pf; lastClosedDoors = cd; lastBrokenWalls = bw
        return try {
            val lc = cache?.takeIf { it.level === level } ?: LinkCache(level).also { cache = it }
            val now = System.nanoTime() / 1_000_000L
            val tiles = solver.relevantAt(cx, cy, cz, yaw, pitch, fovDeg, aspect, pf, cd, bw, lc.broken) { lc.get(it, now) }
            CullState.visibleTiles = tiles
            if (!chunkOn || tiles == 0L) (CullState.mask != null).also { CullState.mask = null; if (it) CullState.vanillaDirty = true }
            else if (CullState.mask?.tiles == tiles) false
            else { CullState.mask = CullMask(tiles); CullState.vanillaDirty = true; true }
        } catch (t: Throwable) {
            brokenIn = level; EngineerClient.logger.warn("[ec] dungeon culling: off for this world", t)
            (CullState.mask != null).also { CullState.clear() }
        }
    }

    fun loadedChunksMissing(mask: CullMask): Int {
        val level = Minecraft.getInstance().level ?: return 0
        return mask.count { cx, cz -> level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) == null }
    }

    private class LinkCache(val level: ClientLevel) : Columns, DoorBlocks {
        private val link = arrayOfNulls<Link>(Links.COUNT); private val readAt = LongArray(Links.COUNT); val broken = BooleanArray(Links.COUNT)
        fun invalidateSlot(slot: Int) { readAt[slot] = 0L }
        fun markBroken(slot: Int) { broken[slot] = true }
        fun get(i: Int, now: Long): Link {
            link[i]?.let { k ->
                val good = when (k) { Link.UNKNOWN -> UNKNOWN_MS; Link.GAP -> GAP_MS + STAGGER_MS * i; else -> OPEN_MS + STAGGER_MS * i }
                if (now - readAt[i] < good) return k
            }
            return Links.read(i, this, this).also { link[i] = it; readAt[i] = now }
        }
        override fun empty(x: Int, z: Int): Boolean? {
            val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: return null
            val lx = x and 15; val lz = z and 15
            for (sec in chunk.sections) if (!sec.hasOnlyAir()) for (y in 0..15) if (!sec.getBlockState(lx, y, lz).isAir) return false
            return true
        }
        override fun isSealed(axis: Char, tx: Int, tz: Int): Boolean {
            for (along in 14..16) {
                val x = Links.cellX(axis, tx, along); val z = Links.cellZ(axis, tz, along)
                val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: return false
                val lx = x and 15; val lz = z and 15
                for (y in 69..72) {
                    val idx = level.getSectionIndex(y)
                    if (idx < 0 || idx >= chunk.sections.size) return false
                    val sec = chunk.sections[idx]
                    if (sec.hasOnlyAir() || !sec.getBlockState(lx, y and 15, lz).isSolidRender) return false
                }
            }
            return true
        }
    }
}
