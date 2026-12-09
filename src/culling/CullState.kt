package com.engineerclient.culling

// Read by Chunk Culling (Sodium + vanilla fallback), Entity Culling (incl. Aeterna GPU cells), Particle Culling (spawn+render).
object CullState {
    // null: draw everything. Assign through setMask (epochs + growth tracking for the Chunk Build engine).
    @Volatile @JvmField var mask: CullMask? = null

    // Bumped on every mask change (read by Sodium's async cull pass at its start: which mask a graph pass used).
    @Volatile @JvmField var maskEpoch = 0L
    // Render thread: epoch of the last change that made something visible that the previous mask hid (door opened, room
    // entered, culling switched off), and which tiles it added (GROWN_ALL = mask removed: every column).
    @JvmField var growthEpoch = 0L
    @JvmField var grownTiles = 0L
    @JvmField var growths = 0L
    const val GROWN_ALL = -1L

    @JvmStatic
    fun setMask(next: CullMask?) {
        val prev = mask
        if (prev === next) return
        mask = next
        maskEpoch++
        if (prev == null) return
        val added = if (next == null) GROWN_ALL else next.tiles and prev.tiles.inv()
        if (added != 0L) {
            grownTiles = added
            growthEpoch = maskEpoch
            growths++
        }
    }

    // 36-bit visible tile mask; 0L: culling off, keep everything.
    @Volatile @JvmField var visibleTiles: Long = 0L

    // Set once Sodium 0.9 hooks run -> vanilla fallback idle.
    @Volatile @JvmField var sodiumHook = false
    @Volatile @JvmField var vanillaDirty = false

    var frameHook = false; private set
    var listHook = false; private set

    private var offered = 0
    private var dropped = 0
    var lastOffered = 0; private set
    var lastDropped = 0; private set

    @JvmField var frameEntitiesCulled = 0
    @JvmField var lastEntitiesCulled = 0
    @JvmField var frameParticlesSpawnCulled = 0
    @JvmField var lastParticlesSpawnCulled = 0
    @JvmField var frameParticlesRenderCulled = 0
    @JvmField var lastParticlesRenderCulled = 0
    // checks = particles a cull test was run for (spawn: every spawn while spawn cull active; render: particles the frustum
    // kept while render cull active, or every particle with Hook Engine > Lazy Particle Cull off). Render thread only.
    @JvmField var frameParticlesSpawnChecked = 0
    @JvmField var lastParticlesSpawnChecked = 0
    @JvmField var frameParticlesRenderChecked = 0
    @JvmField var lastParticlesRenderChecked = 0
    // session totals (never reset): Hook Engine HUD rates + /aeterna prof hookWave deltas
    @JvmField var totalParticlesSpawnChecked = 0L
    @JvmField var totalParticlesSpawnCulled = 0L
    @JvmField var totalParticlesRenderChecked = 0L
    @JvmField var totalParticlesRenderCulled = 0L

    // Sodium render-list check, per section (render thread). Hook flags are set once per frame by markSodiumFrame(),
    // not here: two volatile stores per visited section were fenced writes on the hottest culling path.
    @JvmStatic
    fun culls(cx: Int, cz: Int): Boolean {
        val m = mask ?: return false
        offered++
        if (m.keeps(cx, cz)) return false
        dropped++
        return true
    }

    // Thread-safe, counter-free check for Sodium OcclusionCuller graph traversal (may run off render thread).
    @JvmStatic
    fun cullsColumnQuiet(cx: Int, cz: Int): Boolean {
        val m = mask ?: return false
        return !m.keeps(cx, cz)
    }

    @JvmStatic
    fun cullsVanilla(cx: Int, cz: Int): Boolean {
        val m = mask ?: return false
        offered++
        if (m.keeps(cx, cz)) return false
        dropped++
        return true
    }

    @JvmStatic
    fun keepsBlock(bx: Int, bz: Int): Boolean {
        val m = visibleTiles
        if (m == 0L) return true
        val sx = TileRule.span(bx)
        val sz = TileRule.span(bz)
        if (sx < 0 || sz < 0) return true
        val x0 = sx / 6; val x1 = sx % 6
        val z0 = sz / 6; val z1 = sz % 6
        for (tz in z0..z1) {
            val row = tz * 6
            for (tx in x0..x1) {
                if ((m and (1L shl (row + tx))) != 0L) return true
            }
        }
        return false
    }

    // keepsBlock with a precomputed TileRule.span pair (EntityVisState): bit tests only.
    @JvmStatic
    fun keepsSpan(m: Long, sx: Int, sz: Int): Boolean {
        if (m == 0L) return true
        if (sx < 0 || sz < 0) return true
        val x0 = sx / 6; val x1 = sx % 6
        val z0 = sz / 6; val z1 = sz % 6
        for (tz in z0..z1) {
            val row = tz * 6
            for (tx in x0..x1) {
                if ((m and (1L shl (row + tx))) != 0L) return true
            }
        }
        return false
    }

    @JvmStatic
    fun cullsChunkColumn(cx: Int, cz: Int): Boolean {
        if (visibleTiles == 0L) return false
        val m = mask
        if (m != null) return !m.keeps(cx, cz)
        val x0 = cx shl 4
        val z0 = cz shl 4
        val x1 = x0 + 15
        val z1 = z0 + 15
        return !keepsBlock(x0, z0) && !keepsBlock(x1, z0) && !keepsBlock(x0, z1) && !keepsBlock(x1, z1)
    }

    @JvmStatic
    fun cullsBox(minX: Double, minZ: Double, maxX: Double, maxZ: Double): Boolean {
        if (visibleTiles == 0L || (!ChunkCulling.enabled && !EntityCulling.dungeonCullActive)) return false
        val x0 = Math.floor(minX).toInt()
        val z0 = Math.floor(minZ).toInt()
        val x1 = Math.floor(maxX).toInt()
        val z1 = Math.floor(maxZ).toInt()
        if (x1 - x0 <= 30 && z1 - z0 <= 30) {
            return !keepsBlock(x0, z0) && !keepsBlock(x1, z0) && !keepsBlock(x0, z1) && !keepsBlock(x1, z1)
        }
        var x = x0
        while (true) {
            var z = z0
            while (true) {
                if (keepsBlock(x, z)) return false
                if (z >= z1) break
                z = minOf(z + 31, z1)
            }
            if (x >= x1) break
            x = minOf(x + 31, x1)
        }
        return true
    }

    // Called once per Sodium frame (RenderSectionManager.prepareFrame).
    @JvmStatic
    fun markSodiumFrame() {
        if (!sodiumHook) sodiumHook = true
        listHook = true
    }

    @JvmStatic
    fun newFrame() {
        frameHook = true
        if (offered > 0) {
            lastOffered = offered
            lastDropped = dropped
            offered = 0
            dropped = 0
        }
        lastEntitiesCulled = frameEntitiesCulled
        frameEntitiesCulled = 0
        lastParticlesSpawnCulled = frameParticlesSpawnCulled
        frameParticlesSpawnCulled = 0
        lastParticlesRenderCulled = frameParticlesRenderCulled
        frameParticlesRenderCulled = 0
        lastParticlesSpawnChecked = frameParticlesSpawnChecked
        frameParticlesSpawnChecked = 0
        lastParticlesRenderChecked = frameParticlesRenderChecked
        frameParticlesRenderChecked = 0
    }

    fun clear() {
        setMask(null)
        visibleTiles = 0L
        vanillaDirty = false
    }
}
