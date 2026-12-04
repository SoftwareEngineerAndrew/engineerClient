package com.engineerclient.culling

/**
 * Shared O(1) dungeon culling state read by Chunk Culling (Sodium & vanilla fallback),
 * Entity Culling (including Aeterna GPU cells), and Particle Culling (spawn & render).
 */
object CullState {
    /** Chunk columns to draw, or null: draw everything. */
    @Volatile @JvmField var mask: CullMask? = null

    /** 36-bit visible dungeon tile mask (0L = culling inactive: keep everything). */
    @Volatile @JvmField var visibleTiles: Long = 0L

    /** True once Sodium 0.9 hooks have run so the vanilla fallback stays idle. */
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

    /** Whether the chunk section in ([cx], [cz]) stays off the render list. */
    @JvmStatic
    fun culls(cx: Int, cz: Int): Boolean {
        listHook = true
        sodiumHook = true
        val m = mask ?: return false
        offered++
        if (m.keeps(cx, cz)) return false
        dropped++
        return true
    }

    /** Whether the chunk section in ([cx], [cz]) should be culled on vanilla's occlusion graph. */
    @JvmStatic
    fun cullsVanilla(cx: Int, cz: Int): Boolean {
        val m = mask ?: return false
        offered++
        if (m.keeps(cx, cz)) return false
        dropped++
        return true
    }

    /** Whether world block coordinate ([bx], [bz]) belongs to a currently visible dungeon tile (or is off-grid). */
    @JvmStatic
    fun keepsBlock(bx: Int, bz: Int): Boolean {
        val m = visibleTiles
        if (m == 0L) return true
        val txRange = TileRule.tilesAt(bx)
        val tzRange = TileRule.tilesAt(bz)
        if (txRange.isEmpty() || tzRange.isEmpty()) return true
        for (tz in tzRange) {
            for (tx in txRange) {
                if ((m and (1L shl (tz * 6 + tx))) != 0L) return true
            }
        }
        return false
    }

    /** Whether an entire 16x16 chunk column ([cx], [cz]) lies strictly outside all visible dungeon tiles. */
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

    /** Whether an axis-aligned world box lies strictly outside all visible dungeon tiles. */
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
    }

    fun clear() {
        mask = null
        visibleTiles = 0L
        vanillaDirty = false
    }
}
