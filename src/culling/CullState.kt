package com.engineerclient.culling

import com.engineerclient.performance.ChunkBuildState

// Read by Chunk Culling (Sodium + vanilla fallback), Entity Culling (incl. Aeterna GPU cells), Particle Culling (spawn+render).
object CullState {
    // Two chunk masks (null: draw everything), both from the same solve, view ⊆ graph:
    // graph = tiles open links connect to the camera's room (no view direction), narrowed by the room PVS. Prunes Sodium's
    //   occlusion graph and drives pre-mesh + the stale-graph fallback: changes only on PVS cell / room / door / wall changes.
    // view = graph narrowed by the rendered view (sightlines through doorways): filters the render lists (Sodium collector,
    //   vanilla list filter), so a turn costs one list re-read, never a graph pass.
    @Volatile @JvmField var graphMask: CullMask? = null
    @Volatile @JvmField var viewMask: CullMask? = null

    // Bumped on every graph mask change (read by Sodium's async cull pass at its start: which mask a graph pass used).
    @Volatile @JvmField var maskEpoch = 0L
    @JvmField var viewEpoch = 0L
    // Render thread: epoch of the last graph change that made something visible that the previous mask hid (door opened,
    // room entered, culling switched off), and which tiles it added (GROWN_ALL = mask removed: every column).
    @JvmField var growthEpoch = 0L
    @JvmField var grownTiles = 0L
    @JvmField var growths = 0L
    const val GROWN_ALL = -1L

    @JvmStatic
    fun setMasks(graph: CullMask?, view: CullMask?) {
        if (viewMask !== view) {
            viewMask = view
            viewEpoch++
        }
        val prev = graphMask
        if (prev === graph) return
        graphMask = graph
        ChunkBuildState.premeshActive = ChunkBuildState.premeshAllowed && graph != null
        maskEpoch++
        if (prev == null) return
        val added = if (graph == null) GROWN_ALL else graph.tiles and prev.tiles.inv()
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
        val m = viewMask ?: return false
        // Iris shadow pass: hidden rooms still cast shadows into visible ones
        if (ChunkBuildState.shadowPass()) return false
        offered++
        if (m.keeps(cx, cz)) return false
        dropped++
        return true
    }

    // Graph mask, thread-safe, counter-free (pre-mesh; may run off the render thread).
    @JvmStatic
    fun cullsColumnQuiet(cx: Int, cz: Int): Boolean {
        val m = graphMask ?: return false
        return !m.keeps(cx, cz)
    }

    @JvmStatic
    fun cullsVanilla(cx: Int, cz: Int): Boolean {
        val m = viewMask ?: return false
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

    // keepsBlock with a precomputed TileRule.span pair: bit tests only.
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

    // span values (TileRule.span / boxSpan: first * 6 + last)
    const val SPANS = 36

    // Q07: hiddenSpans(m) for the last mask entity culling asked about. Rebuilt only when the mask changes (a solve with a new
    // view), so a per-entity verdict is one array read instead of keepsSpan's loop (prof 1210-201252: keepsSpan was 10.9% of
    // EntityCulling.cullsEntity). Entity culling only: ParticleCulling keeps its own table (it holds it across solves).
    private val hiddenTable = BooleanArray(SPANS * SPANS)
    private var hiddenTableMask = 0L
    @JvmField var hiddenTableBuilds = 0L

    /** The hidden-span table for mask [m] (m != 0): table[sx * SPANS + sz] == !keepsSpan(m, sx, sz). Render thread; valid until the next call with another mask. */
    @JvmStatic
    fun hiddenTableFor(m: Long): BooleanArray {
        if (m != hiddenTableMask) {
            hiddenSpans(m, hiddenTable)
            hiddenTableMask = m
            hiddenTableBuilds++
        }
        return hiddenTable
    }

    // out[sx * SPANS + sz] = keepsSpan(m, sx, sz) is false, for every span pair with first <= last on both axes
    @JvmStatic
    fun hiddenSpans(m: Long, out: BooleanArray) {
        val n = com.engineerclient.dungeonpack.pack.DungeonFrame.TILES
        for (x0 in 0 until n) for (x1 in x0 until n) {
            val sx = x0 * n + x1
            for (z0 in 0 until n) for (z1 in z0 until n) {
                val sz = z0 * n + z1
                out[sx * SPANS + sz] = !keepsSpan(m, sx, sz)
            }
        }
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
        setMasks(null, null)
        visibleTiles = 0L
        vanillaDirty = false
    }
}
