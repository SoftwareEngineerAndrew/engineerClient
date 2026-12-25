package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import kotlin.math.max
import kotlin.math.min

// Link reads for the solver: a fun interface (not a Kotlin function type) so the render-thread LinkCache passes itself with no
// per-solve capturing lambda, while tests keep passing `{ links[it] }`.
fun interface LinkSource {
    fun link(slot: Int): Link
}

// The one portal BFS over the 6x6 tile grid, shared by dungeon culling (PortalRule.Solver: live links) and POV Previews
// (PovCull.Portals: known room placements). Seeds: camera tiles get the full screen rect (-1..1) and hop 0; other start
// tiles (startMask) count as reached with an empty rect until a path reaches them. Per edge the opening model says
// SAME_ROOM (no hop, no step limit), BLOCKED or OPENING (one hop, refused at maxSteps); clip() narrows the rect through the
// edge (or passes it). A tile's rect is the union of every rect it was reached with and its hop count the minimum; a tile
// is re-queued only when its rect grows or its hop count drops. Alloc-free (reused scratch): one instance per thread.
abstract class PortalBfs {
    protected val rx0 = FloatArray(DungeonFrame.TILE_COUNT)
    protected val ry0 = FloatArray(DungeonFrame.TILE_COUNT)
    protected val rx1 = FloatArray(DungeonFrame.TILE_COUNT)
    protected val ry1 = FloatArray(DungeonFrame.TILE_COUNT)
    protected val steps = IntArray(DungeonFrame.TILE_COUNT)
    private val queue = IntArray(QUEUE_CAP)
    private val clipOut = FloatArray(4)

    // edges examined / rect clips run by the last traverse (solver cost on the Chunk Build HUD)
    @JvmField var lastEdges = 0
    @JvmField var lastClips = 0

    protected abstract fun edge(t: Int, n: Int, d: Int, slot: Int): Int

    // Rect (c0..c3) through the opening between t and n into out; false = nothing of it is on screen.
    protected abstract fun clip(t: Int, n: Int, d: Int, slot: Int, c0: Float, c1: Float, c2: Float, c3: Float, out: FloatArray): Boolean

    fun traverse(cameraMask: Long, startMask: Long, maxSteps: Int): Long {
        var head = 0
        var tail = 0
        var edges = 0
        var clips = 0
        var reachedMask = startMask or cameraMask
        var inQueueMask = cameraMask
        for (t in 0 until DungeonFrame.TILE_COUNT) {
            val bit = 1L shl t
            if ((cameraMask and bit) != 0L) {
                rx0[t] = -1f; ry0[t] = -1f; rx1[t] = 1f; ry1[t] = 1f
                steps[t] = 0
                queue[tail++ and QUEUE_MASK] = t
            } else if ((startMask and bit) != 0L) {
                rx0[t] = 1f; ry0[t] = 1f; rx1[t] = -1f; ry1[t] = -1f
                steps[t] = Int.MAX_VALUE
            }
        }
        val out = clipOut
        while (head < tail) {
            val t = queue[head++ and QUEUE_MASK]
            inQueueMask = inQueueMask and (1L shl t).inv()
            val tx = t % DungeonFrame.TILES
            val tz = t / DungeonFrame.TILES
            val c0 = rx0[t]; val c1 = ry0[t]; val c2 = rx1[t]; val c3 = ry1[t]
            val curSteps = steps[t]
            for (d in 0 until 4) {
                val nx = tx + DX[d]
                val nz = tz + DZ[d]
                if (nx !in 0 until DungeonFrame.TILES || nz !in 0 until DungeonFrame.TILES) continue
                val slot = Links.between(tx, tz, DX[d], DZ[d])
                if (slot < 0) continue
                val n = nz * DungeonFrame.TILES + nx
                edges++
                val kind = edge(t, n, d, slot)
                if (kind == EDGE_BLOCKED) continue
                if (kind == EDGE_OPENING && curSteps >= maxSteps) continue
                clips++
                if (!clip(t, n, d, slot, c0, c1, c2, c3, out)) continue
                val nx0 = out[0]; val ny0 = out[1]; val nx1 = out[2]; val ny1 = out[3]
                val nSteps = if (kind == EDGE_SAME_ROOM) curSteps else curSteps + 1
                val nBit = 1L shl n
                if ((reachedMask and nBit) != 0L) {
                    if (rx0[n] > rx1[n]) {
                        rx0[n] = nx0; ry0[n] = ny0; rx1[n] = nx1; ry1[n] = ny1
                        steps[n] = nSteps
                    } else if (rx0[n] <= nx0 && ry0[n] <= ny0 && rx1[n] >= nx1 && ry1[n] >= ny1 && steps[n] <= nSteps) {
                        continue
                    } else {
                        rx0[n] = min(rx0[n], nx0)
                        ry0[n] = min(ry0[n], ny0)
                        rx1[n] = max(rx1[n], nx1)
                        ry1[n] = max(ry1[n], ny1)
                        steps[n] = min(steps[n], nSteps)
                    }
                } else {
                    reachedMask = reachedMask or nBit
                    rx0[n] = nx0; ry0[n] = ny0; rx1[n] = nx1; ry1[n] = ny1
                    steps[n] = nSteps
                }
                if ((inQueueMask and nBit) == 0L) {
                    inQueueMask = inQueueMask or nBit
                    queue[tail++ and QUEUE_MASK] = n
                }
            }
        }
        lastEdges = edges
        lastClips = clips
        return reachedMask
    }

    companion object {
        const val EDGE_BLOCKED = 0
        const val EDGE_SAME_ROOM = 1
        const val EDGE_OPENING = 2
        // >= 36 tiles in flight at once (each tile is queued at most once at a time)
        private const val QUEUE_CAP = 64
        private const val QUEUE_MASK = QUEUE_CAP - 1
        // Tile steps E, W, S, N (+x, -x, +z, -z).
        private val DX = intArrayOf(1, -1, 0, 0)
        private val DZ = intArrayOf(0, 0, 1, -1)
    }
}
