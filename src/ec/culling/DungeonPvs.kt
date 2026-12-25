package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame

// Precomputed from-region room visibility (PVS) of the dungeon frame, per door state.
//
// Model ("shell"): the 6x6 tiles of DungeonFrame are rooms whose walls are opaque except at the slots between tiles. A slot
// is BLOCKED (GAP / closed door with Hide Closed Doors), a DOOR (the 3x4 opening: a tunnel through the tile's last column,
// the gap column and the next tile's first column, along 14..16 = DungeonFrame/DoorModel geometry, pinned against lossless
// captures by CullTunablesTest), or FULL (JOIN = the same room on both sides, a broken wall, or UNKNOWN = unloaded: the side is
// open). Walls are full height as in PortalRule (GAP = solid wall; above CullTunables.roofY nothing is culled). Within that
// model room interiors are treated as empty, door heights are ignored (2D top-down) and the camera may be anywhere in a cell:
// each simplification only adds visibility (PvsTest checks sampled sightlines against the table).
//
// A sightline is a straight line. Seen from above it moves monotonically in x and z, so the tiles it visits from the
// camera's cell form a monotone staircase, and it crosses each slot of that staircase through the slot's aperture. For
// one staircase (= one path of slots) "some line from the cell passes every aperture in order" is a 2-variable linear
// feasibility problem (line normal (t, t-1), offset c; each aperture or the cell box gives c >= a t + b and c <= a' t + b')
// solved exactly by clipping a convex polygon in (t, c). The builder enumerates every staircase from every cell in all 4
// directions and keeps the feasible ones (with full apertures) in a per-cell trie, flagged:
//   FLAG_DOOR = feasible when every slot on the path is a DOOR, FLAG_FULL = feasible when every slot is FULL.
// Runtime (DungeonPvs.visible): walk the camera cell's trie with the live links; a path whose slots are all passable makes
// its end tile visible if (all its slots are doors ? FLAG_DOOR : FLAG_FULL) - mixed paths use FLAG_FULL (conservative).
// No hop limit, no margins, no guessed numbers: pure geometry of DungeonFrame. Built once per session on a background thread
// (until it is ready the solver runs without it).
object PvsGeometry {
    const val SPAN = DungeonFrame.PITCH * DungeonFrame.TILES // 192 blocks from ORIGIN
    // door tunnel mouths (across, from the west/north tile's min corner): start of its last column .. end of the next tile's first
    const val DOOR_MOUTH_A = (DungeonFrame.TILE_SIZE - 1).toDouble() // 30
    const val DOOR_MOUTH_B = (DungeonFrame.PITCH + 1).toDouble() // 33
    const val DOOR_ALONG_LO = DungeonFrame.DOOR_ALONG_MIN.toDouble() // 14
    const val DOOR_ALONG_HI = (DungeonFrame.DOOR_ALONG_MAX + 1).toDouble() // 17
    // full side: one plane at the gap column's centre, along the whole pitch plus the gap column on the other end
    const val FULL_PLANE = DungeonFrame.TILE_SIZE + 0.5 // 31.5
    const val FULL_ALONG_LO = -1.0
    const val FULL_ALONG_HI = DungeonFrame.PITCH.toDouble() // 32
    // relaxes every constraint by this many blocks so a sightline exactly grazing an edge counts (conservative; numeric only)
    const val EPS = 1e-4
}

// Flattened per-cell tries (DFS order). Node i: slot, end tile, depth (1 = first slot), flags, next = index after its subtree.
class PvsTable(
    val cell: Int,
    val cellStart: IntArray,
    val slot: ByteArray,
    val tile: ByteArray,
    val depth: ByteArray,
    val flags: ByteArray,
    val next: IntArray,
) {
    val cellsPerAxis = PvsGeometry.SPAN / cell
    val nodes: Int get() = slot.size

    // -1 outside the dungeon square (caller: no PVS restriction).
    fun cellIndex(x: Double, z: Double): Int {
        val u = Math.floor(x).toInt() - DungeonFrame.ORIGIN
        val v = Math.floor(z).toInt() - DungeonFrame.ORIGIN
        if (u < 0 || v < 0 || u >= PvsGeometry.SPAN || v >= PvsGeometry.SPAN) return -1
        return (v / cell) * cellsPerAxis + (u / cell)
    }

    fun cellTile(cellIndex: Int): Int {
        val u = (cellIndex % cellsPerAxis) * cell
        val v = (cellIndex / cellsPerAxis) * cell
        return (v / DungeonFrame.PITCH) * DungeonFrame.TILES + (u / DungeonFrame.PITCH)
    }

    // Tiles some line from the cell can reach through the live links (36-bit mask, includes the cell's own tile).
    // Same slot semantics as PortalRule.Solver.edge. Zero-alloc; scratch is depth-indexed.
    fun visible(cellIndex: Int, links: LinkSource, broken: BooleanArray?, cullClosedDoors: Boolean, trackBrokenWalls: Boolean, anyFull: BooleanArray): Long {
        var mask = 1L shl cellTile(cellIndex)
        var i = cellStart[cellIndex]
        val end = cellStart[cellIndex + 1]
        while (i < end) {
            val s = slot[i].toInt()
            val lk = links.link(s)
            val isJoin = lk == Link.JOIN
            val isBroken = !isJoin && trackBrokenWalls && broken != null && s < broken.size && broken[s]
            val blocked = (lk == Link.GAP && !isBroken) || (lk == Link.CLOSED_DOOR && cullClosedDoors && !isBroken)
            if (blocked) { i = next[i]; continue }
            val full = isJoin || lk == Link.UNKNOWN || isBroken
            val d = depth[i].toInt()
            val af = full || (d > 1 && anyFull[d - 1])
            anyFull[d] = af
            val f = flags[i].toInt()
            if ((if (af) f and FLAG_FULL else f and FLAG_DOOR) != 0) mask = mask or (1L shl tile[i].toInt())
            i++
        }
        return mask
    }

    companion object {
        const val FLAG_DOOR = 1
        const val FLAG_FULL = 2
        const val MAX_DEPTH = 2 * DungeonFrame.TILES

    }
}

// Generator (pure).
object PvsBuilder {
    private const val N = DungeonFrame.TILES
    private const val BIG = 1e6

    fun build(cell: Int): PvsTable {
        require(cell > 0 && DungeonFrame.PITCH % cell == 0) { "PVS cell $cell must divide ${DungeonFrame.PITCH}" }
        val perAxis = PvsGeometry.SPAN / cell
        val cells = perAxis * perAxis
        val out = Flat()
        val start = IntArray(cells + 1)
        val w = Worker()
        for (ci in 0 until cells) {
            start[ci] = out.size
            w.cell(ci % perAxis, ci / perAxis, cell, out)
        }
        start[cells] = out.size
        return PvsTable(cell, start, out.slot.copyOf(out.size), out.tile.copyOf(out.size), out.depth.copyOf(out.size),
            out.flags.copyOf(out.size), out.next.copyOf(out.size))
    }

    private class Flat {
        var size = 0
        var slot = ByteArray(1 shl 16); var tile = ByteArray(1 shl 16); var depth = ByteArray(1 shl 16); var flags = ByteArray(1 shl 16)
        var next = IntArray(1 shl 16)
        fun add(s: Int, t: Int, d: Int, f: Int): Int {
            if (size == slot.size) {
                val n = size * 2
                slot = slot.copyOf(n); tile = tile.copyOf(n); depth = depth.copyOf(n); flags = flags.copyOf(n); next = next.copyOf(n)
            }
            slot[size] = s.toByte(); tile[size] = t.toByte(); depth[size] = d.toByte(); flags[size] = f.toByte()
            return size++
        }
    }

    // One cell's trie (children keyed by slot), merged over the 4 directions, then flattened in DFS order.
    private class Worker {
        private val nodeSlot = IntArrayList(); private val nodeTile = IntArrayList(); private val nodeFlags = IntArrayList()
        private val children = ArrayList<IntArrayList>()
        private val doorPoly = Array(PvsTable.MAX_DEPTH + 2) { Poly() }
        private val fullPoly = Array(PvsTable.MAX_DEPTH + 2) { Poly() }
        private var u0 = 0.0; private var u1 = 0.0; private var v0 = 0.0; private var v1 = 0.0
        private var sx = 1; private var sz = 1

        fun cell(cu: Int, cv: Int, cell: Int, out: Flat) {
            nodeSlot.clear(); nodeTile.clear(); nodeFlags.clear(); children.clear()
            newNode(-1, -1)
            u0 = (cu * cell).toDouble(); u1 = u0 + cell
            v0 = (cv * cell).toDouble(); v1 = v0 + cell
            val tx = cu * cell / DungeonFrame.PITCH
            val tz = cv * cell / DungeonFrame.PITCH
            for (q in 0 until 4) {
                sx = if (q and 1 == 0) 1 else -1
                sz = if (q and 2 == 0) 1 else -1
                val d = doorPoly[0]; val f = fullPoly[0]
                d.rect(0.0, 1.0, -BIG, BIG)
                // the cell box itself (mirrored into the +x,+z travel frame)
                if (!d.clipBox(mu(u0, u1, true), mu(u0, u1, false), mv(v0, v1, true), mv(v0, v1, false))) continue
                f.copyFrom(d)
                walk(0, tx, tz, 0, true)
            }
            flatten(0, 0, out)
        }

        private fun mu(a: Double, b: Double, lo: Boolean): Double = if (sx > 0) (if (lo) a else b) else (if (lo) PvsGeometry.SPAN - b else PvsGeometry.SPAN - a)
        private fun mv(a: Double, b: Double, lo: Boolean): Double = if (sz > 0) (if (lo) a else b) else (if (lo) PvsGeometry.SPAN - b else PvsGeometry.SPAN - a)

        private fun walk(node: Int, tx: Int, tz: Int, depth: Int, doorAlive: Boolean) {
            for (axis in 0..1) {
                val nx = if (axis == 0) tx + sx else tx
                val nz = if (axis == 0) tz else tz + sz
                if (nx !in 0 until N || nz !in 0 until N) continue
                val slot = Links.between(tx, tz, nx - tx, nz - tz)
                if (slot < 0) continue
                val fp = fullPoly[depth + 1]; fp.copyFrom(fullPoly[depth])
                if (!apply(fp, axis, tx, tz, nx, nz, full = true)) continue
                var door = doorAlive
                if (door) {
                    val dp = doorPoly[depth + 1]; dp.copyFrom(doorPoly[depth])
                    door = apply(dp, axis, tx, tz, nx, nz, full = false)
                }
                val child = childOf(node, slot, nz * N + nx)
                nodeFlags[child] = nodeFlags[child] or PvsTable.FLAG_FULL or (if (door) PvsTable.FLAG_DOOR else 0)
                walk(child, nx, nz, depth + 1, door)
            }
        }

        // Aperture constraints of the slot between (tx,tz) and (nx,nz) into p; planes not strictly beyond the cell in the travel
        // direction are skipped (the camera may already be past them). false = no line left.
        private fun apply(p: Poly, axis: Int, tx: Int, tz: Int, nx: Int, nz: Int, full: Boolean): Boolean {
            if (axis == 0) {
                val m = (DungeonFrame.PITCH * minOf(tx, nx)).toDouble()
                val a0 = (DungeonFrame.PITCH * tz).toDouble()
                val lo = a0 + if (full) PvsGeometry.FULL_ALONG_LO else PvsGeometry.DOOR_ALONG_LO
                val hi = a0 + if (full) PvsGeometry.FULL_ALONG_HI else PvsGeometry.DOOR_ALONG_HI
                if (full) return planeX(p, m + PvsGeometry.FULL_PLANE, lo, hi)
                return planeX(p, m + PvsGeometry.DOOR_MOUTH_A, lo, hi) && planeX(p, m + PvsGeometry.DOOR_MOUTH_B, lo, hi)
            }
            val m = (DungeonFrame.PITCH * minOf(tz, nz)).toDouble()
            val a0 = (DungeonFrame.PITCH * tx).toDouble()
            val lo = a0 + if (full) PvsGeometry.FULL_ALONG_LO else PvsGeometry.DOOR_ALONG_LO
            val hi = a0 + if (full) PvsGeometry.FULL_ALONG_HI else PvsGeometry.DOOR_ALONG_HI
            if (full) return planeZ(p, m + PvsGeometry.FULL_PLANE, lo, hi)
            return planeZ(p, m + PvsGeometry.DOOR_MOUTH_A, lo, hi) && planeZ(p, m + PvsGeometry.DOOR_MOUTH_B, lo, hi)
        }

        private fun planeX(p: Poly, u: Double, zLo: Double, zHi: Double): Boolean {
            if (if (sx > 0) u <= u1 else u >= u0) return !p.empty()
            val mu = if (sx > 0) u else PvsGeometry.SPAN - u
            return p.clipBox(mu, mu, mv(zLo, zHi, true), mv(zLo, zHi, false))
        }

        private fun planeZ(p: Poly, v: Double, xLo: Double, xHi: Double): Boolean {
            if (if (sz > 0) v <= v1 else v >= v0) return !p.empty()
            val mvv = if (sz > 0) v else PvsGeometry.SPAN - v
            return p.clipBox(mu(xLo, xHi, true), mu(xLo, xHi, false), mvv, mvv)
        }

        private fun newNode(slot: Int, tile: Int): Int {
            nodeSlot.add(slot); nodeTile.add(tile); nodeFlags.add(0); children.add(IntArrayList())
            return nodeSlot.size - 1
        }

        private fun childOf(node: Int, slot: Int, tile: Int): Int {
            val ch = children[node]
            for (k in 0 until ch.size) if (nodeSlot[ch[k]] == slot) return ch[k]
            val c = newNode(slot, tile)
            children[node].add(c)
            return c
        }

        // DFS order, children sorted by slot (deterministic bytes for the resource test).
        private fun flatten(node: Int, depth: Int, out: Flat) {
            val ch = children[node]
            val sorted = IntArray(ch.size) { ch[it] }.sortedBy { nodeSlot[it] }
            for (c in sorted) {
                val idx = out.add(nodeSlot[c], nodeTile[c], depth + 1, nodeFlags[c])
                flatten(c, depth + 1, out)
                out.next[idx] = out.size
            }
        }
    }

    // Convex polygon in (t, c) space: line normal (t, t-1) (t in 0..1 = every direction with dx, dz >= 0), offset c.
    class Poly {
        var n = 0
        var t = DoubleArray(160); var c = DoubleArray(160)
        private var tt = DoubleArray(160); private var tc = DoubleArray(160)

        fun rect(t0: Double, t1: Double, c0: Double, c1: Double) {
            n = 4
            t[0] = t0; c[0] = c0; t[1] = t1; c[1] = c0; t[2] = t1; c[2] = c1; t[3] = t0; c[3] = c1
        }

        fun copyFrom(o: Poly) {
            n = o.n
            if (t.size < n) { t = DoubleArray(n * 2); c = DoubleArray(n * 2); tt = DoubleArray(n * 2); tc = DoubleArray(n * 2) }
            System.arraycopy(o.t, 0, t, 0, n); System.arraycopy(o.c, 0, c, 0, n)
        }

        fun empty(): Boolean = n == 0

        // Line passes the box [x0,x1] x [z0,z1] (travel frame): t*x0 + (t-1)*z1 <= c <= t*x1 + (t-1)*z0.
        fun clipBox(x0: Double, x1: Double, z0: Double, z1: Double): Boolean {
            // c >= t*(x0 + z1) - z1 - EPS
            clip(x0 + z1, -z1 - PvsGeometry.EPS, true)
            if (n == 0) return false
            // c <= t*(x1 + z0) - z0 + EPS
            clip(x1 + z0, -z0 + PvsGeometry.EPS, false)
            return n > 0
        }

        // Keep the side c >= a t + b (lower) or c <= a t + b (upper). Sutherland-Hodgman on a convex polygon.
        private fun clip(a: Double, b: Double, lower: Boolean) {
            if (n == 0) return
            if (tt.size < n * 2 + 2) { tt = DoubleArray(n * 2 + 2); tc = DoubleArray(n * 2 + 2) }
            var m = 0
            for (i in 0 until n) {
                val j = if (i + 1 == n) 0 else i + 1
                val di = side(t[i], c[i], a, b, lower)
                val dj = side(t[j], c[j], a, b, lower)
                if (di >= 0) { tt[m] = t[i]; tc[m] = c[i]; m++ }
                if ((di >= 0) != (dj >= 0)) {
                    val k = di / (di - dj)
                    tt[m] = t[i] + (t[j] - t[i]) * k; tc[m] = c[i] + (c[j] - c[i]) * k; m++
                }
            }
            if (t.size < m) { t = DoubleArray(m * 2); c = DoubleArray(m * 2) }
            System.arraycopy(tt, 0, t, 0, m); System.arraycopy(tc, 0, c, 0, m)
            n = m
        }

        private fun side(t: Double, c: Double, a: Double, b: Double, lower: Boolean): Double {
            val d = c - (a * t + b)
            return if (lower) d else -d
        }
    }

    private class IntArrayList {
        var size = 0
        private var a = IntArray(8)
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        operator fun get(i: Int): Int = a[i]
        operator fun set(i: Int, v: Int) { a[i] = v }
        fun clear() { size = 0 }
    }
}

// Runtime side: the table (built once on a background thread) + a per-(cell, links) cache. Render thread except the builder,
// which only publishes `table`.
object DungeonPvs {
    // cell edge (blocks), divides the 32-block pitch; any size is conservative, smaller is tighter and bigger
    const val CELL = 4

    @Volatile @JvmField var table: PvsTable? = null
    @Volatile private var started = false
    @Volatile @JvmField var buildMillis = 0L
    @Volatile @JvmField var error = ""

    // session totals: Culling HUD
    @JvmField var evals = 0L
    @JvmField var cacheHits = 0L
    @JvmField var outsideGrid = 0L
    @JvmField var tilesRemoved = 0L
    @JvmField var solvesNarrowed = 0L
    @JvmField var evalNanos = 0L

    private val anyFull = BooleanArray(PvsTable.MAX_DEPTH + 2)
    private var cCell = -1
    private var cKey = Long.MIN_VALUE
    private var cClosed = false
    private var cBroken = false
    private var cMask = 0L

    // The table once built; the first call starts the build.
    @JvmStatic
    fun ready(): PvsTable? {
        val t = table
        if (t != null || started) return t
        started = true
        val th = Thread({ build() }, "EC-PVS")
        th.isDaemon = true
        th.priority = Thread.MIN_PRIORITY
        th.start()
        return null
    }

    private fun build() {
        val t0 = System.nanoTime()
        try {
            val t = PvsBuilder.build(CELL)
            buildMillis = (System.nanoTime() - t0) / 1_000_000L
            table = t
            com.engineerclient.EngineerClient.logger.info("[CULL][PVS] built cell={} nodes={} ms={}", CELL, t.nodes, buildMillis)
        } catch (e: Throwable) {
            error = e.toString()
            com.engineerclient.EngineerClient.logger.warn("[CULL][PVS] build failed: culling runs without the PVS", e)
        }
    }

    // PVS mask for a camera at (x, z) under the live links; -1L = no restriction (not built / outside the grid).
    @JvmStatic
    fun mask(x: Double, z: Double, links: LinkSource, linkKey: Long, broken: BooleanArray?, cullClosedDoors: Boolean, trackBrokenWalls: Boolean): Long {
        val t = table ?: return -1L
        val ci = t.cellIndex(x, z)
        if (ci < 0) { outsideGrid++; return -1L }
        if (linkKey != Long.MIN_VALUE && ci == cCell && linkKey == cKey && cullClosedDoors == cClosed && trackBrokenWalls == cBroken) {
            cacheHits++
            return cMask
        }
        val n0 = System.nanoTime()
        val m = t.visible(ci, links, broken, cullClosedDoors, trackBrokenWalls, anyFull)
        evalNanos += System.nanoTime() - n0
        evals++
        cCell = ci; cKey = linkKey; cClosed = cullClosedDoors; cBroken = trackBrokenWalls; cMask = m
        return m
    }

    @JvmStatic
    fun resetCache() {
        cCell = -1; cKey = Long.MIN_VALUE
    }

    fun describe(): String {
        val t = table
        return if (t == null) (if (error.isNotEmpty()) "build failed: $error" else "building")
        else "cell ${t.cell}, ${t.nodes} nodes (${buildMillis}ms)"
    }
}
