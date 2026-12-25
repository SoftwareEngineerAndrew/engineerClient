package com.engineerclient.pov

import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.dungeonpack.pack.Rot
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import org.joml.FrustumIntersection
import org.joml.Matrix4f
import org.joml.Vector4f
import java.util.BitSet

// Per-view cull from a snapshot, off game thread (PosePov worker, frame ahead; answer reused while eye stays near). Rooms via Portals: eye room ->
// each opening (door, over walls, broken wall) narrowing view; then pieces in view+distance minus RoomSight-hidden, facing groups, far = big faces
// only; nearest first (GPU early-z). All tests pad MARGIN blocks + ANGLE_MARGIN deg -> answer holds for nearby eye.
object PovCull {
    const val MARGIN = 1.0
    const val ANGLE_MARGIN = 5f
    // Out-of-view pieces within this (squared) still uploaded so turning doesn't find them missing.
    private const val AROUND2 = 48.0 * 48.0
    private const val DOOR_Y0 = DungeonFrame.DOOR_Y_MIN.toDouble()
    private const val DOOR_Y1 = DungeonFrame.DOOR_Y_MAX + 1.0
    // Max openings crossed (rooms this far apart in a line exceed any view distance): CullTunables.povMaxSteps.

    const val ROOM = 0
    const val ARENA = 1
    const val WORLD = 2

    // Room piece (bundle lx/ly/lz, piece; -1 = none -> only this run's geometry there), arena section, or world section; dist, eye-facing sides, past detail dist.
    class Ref(
        val kind: Int, val room: KnownWorld.Room?, val bundle: MeshBundles.Bundle?, val piece: Int, val rot: Rot, val w: Int, val d: Int,
        val lx: Int, val ly: Int, val lz: Int, val section: Long, val dist2: Double, val faces: Int, val far: Boolean,
    )

    class Result(val refs: List<Ref>, val around: List<Ref>, val rooms: Set<KnownWorld.Room>?, val eyePiece: Long)

    class Input(
        val ex: Double, val ey: Double, val ez: Double,
        // proj*view widened by ANGLE_MARGIN, world coords. No view: all directions, openings don't narrow.
        val viewProj: Matrix4f,
        val viewDist: Double, val lodDist: Double,
        val rooms: List<KnownWorld.Room>, val portals: Portals?, val clusters: BitSet?, val arena: MeshBundles.Bundle?, val world: LongArray,
        val wide: Boolean = false,
    )

    // Eye's room+piece as one number (answer valid for one piece); 0 outside rooms.
    fun eyePiece(ex: Double, ey: Double, ez: Double): Long {
        val x = Math.floor(ex).toInt(); val z = Math.floor(ez).toInt()
        val r = KnownWorld.roomAt(x, z) ?: return 0L
        val i = r.p.toCanonical(x, z)?.let { (cx, cz) -> BlockMesh.grid(r).of(cx, Math.floor(ey).toInt(), cz) } ?: -1
        return (System.identityHashCode(r).toLong() shl 32) or (i.toLong() and 0xFFFFFFFFL)
    }

    fun compute(input: Input): Result {
        val f = FrustumIntersection(input.viewProj)
        val m = MARGIN.toFloat()
        fun inView(x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float) = input.wide || f.testAab(x0 - m, y0 - m, z0 - m, x1 + m, y1 + m, z1 + m)
        val ex = input.ex; val ey = input.ey; val ez = input.ez
        val far2 = (input.viewDist + MARGIN) * (input.viewDist + MARGIN)
        val lod2 = input.lodDist * input.lodDist
        val refs = ArrayList<Ref>(); val around = ArrayList<Ref>()
        val roomsSeen = input.portals?.visible(ex, ey, ez, if (input.wide) null else input.viewProj)
        val b = IntArray(6)
        for (r in input.rooms) {
            if (roomsSeen != null && r !in roomsSeen) continue
            val names = BlockMesh.bundleNames(r)
            val base = MeshBundles.get(names[0]) ?: continue
            val variant = if (names.size > 1) MeshBundles.get(names[1]) else null
            val roomInView = inView(r.x0.toFloat(), r.y0.toFloat(), r.z0.toFloat(), r.x1 + 1f, r.y1 + 1f, r.z1 + 1f)
            val g = BlockMesh.grid(r)
            val rx = ex - r.x0; val rz = ez - r.z0
            // Eye's piece in this room: only what's visible from there.
            val from = if (base.hasSight) r.p.toCanonical(Math.floor(ex).toInt(), Math.floor(ez).toInt())?.let { (cx, cz) -> g.of(cx, Math.floor(ey).toInt(), cz) } ?: -1 else -1
            for (i in 0 until g.size) {
                if (from >= 0 && !base.sees(from, i)) continue
                val lx = g.lx(i); val ly = g.ly(i); val lz = g.lz(i)
                BlockMesh.pieceBox(r, g, lx, ly, lz, b)
                val dist2 = away(rx, ey, rz, b)
                if (dist2 > far2) continue
                val seen = roomInView && inView(r.x0 + b[0].toFloat(), b[1].toFloat(), r.z0 + b[2].toFloat(), r.x0 + b[3] + 1f, b[4] + 1f, r.z0 + b[5] + 1f)
                if (!seen && dist2 > AROUND2) continue
                val vi = variant?.find(lx, ly, lz) ?: -1
                val bundle = if (vi >= 0) variant!! else base
                val pi = if (vi >= 0) vi else base.find(lx, ly, lz)
                if (pi < 0 && !seen) continue
                val ref = Ref(ROOM, r, bundle, pi, r.p.rot, g.w, g.d, lx, ly, lz, 0L, dist2, faces(b, rx, ey, rz), dist2 > lod2)
                if (seen) refs += ref else around += ref
            }
        }
        val arena = input.arena
        if (arena != null) for (i in arena.places.indices) {
            val p = arena.places[i]
            val sx = MeshBundles.placeX(p); val sy = MeshBundles.placeY(p); val sz = MeshBundles.placeZ(p)
            val s = SectionPos.asLong(sx, sy, sz)
            val cl = input.clusters
            if (cl != null) { val ci = PovVisibility.index(BlockMesh.cluster(s)); if (ci >= 0 && !cl[ci]) continue }
            section(b, sx, sy, sz)
            val dist2 = away(ex, ey, ez, b)
            if (dist2 > far2) continue
            val seen = inView(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(), b[3] + 1f, b[4] + 1f, b[5] + 1f)
            if (!seen && dist2 > AROUND2) continue
            val ref = Ref(ARENA, null, arena, i, Rot.SOUTH, 0, 0, 0, 0, 0, s, dist2, faces(b, ex, ey, ez), dist2 > lod2)
            if (seen) refs += ref else around += ref
        }
        for (s in input.world) {
            section(b, SectionPos.x(s), SectionPos.y(s), SectionPos.z(s))
            val dist2 = away(ex, ey, ez, b)
            if (dist2 > far2 || !inView(b[0].toFloat(), b[1].toFloat(), b[2].toFloat(), b[3] + 1f, b[4] + 1f, b[5] + 1f)) continue
            refs += Ref(WORLD, null, null, -1, Rot.SOUTH, 0, 0, 0, 0, 0, s, dist2, faces(b, ex, ey, ez), dist2 > lod2)
        }
        refs.sortBy { it.dist2 }
        around.sortBy { it.dist2 }
        return Result(refs, around, roomsSeen, eyePiece(ex, ey, ez))
    }

    private fun section(b: IntArray, sx: Int, sy: Int, sz: Int) {
        b[0] = sx shl 4; b[1] = sy shl 4; b[2] = sz shl 4; b[3] = b[0] + 15; b[4] = b[1] + 15; b[5] = b[2] + 15
    }

    fun away(ex: Double, ey: Double, ez: Double, b: IntArray): Double {
        val dx = maxOf(b[0] - ex, 0.0, ex - b[3] - 1); val dy = maxOf(b[1] - ey, 0.0, ey - b[4] - 1); val dz = maxOf(b[2] - ez, 0.0, ez - b[5] - 1)
        return dx * dx + dy * dy + dz * dz
    }

    // Face sides in box b visible from eye within MARGIN; Direction order, bit each.
    fun faces(b: IntArray, ex: Double, ey: Double, ez: Double): Int {
        var m = 0
        if (ey < b[4] + 1 + MARGIN) m = m or 1
        if (ey > b[1] - MARGIN) m = m or 2
        if (ez < b[5] + 1 + MARGIN) m = m or 4
        if (ez > b[2] - MARGIN) m = m or 8
        if (ex < b[3] + 1 + MARGIN) m = m or 16
        if (ex > b[0] - MARGIN) m = m or 32
        return m
    }

    fun drawn(g: Int, faces: Int, far: Boolean): Boolean {
        if (far && g >= CompactMesh.FAR_GROUPS) return false
        val d = CompactMesh.groupDir(g)
        return d < 0 || (faces shr d) and 1 != 0
    }

    // Tile steps E, W, S, N (+x, -x, +z, -z).
    private val DX = intArrayOf(1, -1, 0, 0)
    private val DZ = intArrayOf(0, 0, 1, -1)
    private val OPPOSITE = intArrayOf(1, 0, 3, 2)

    // Edge between tile and neighbour in dir; same id both sides = Links slot numbering (0..59), shared with dungeon culling.
    fun edge(tx: Int, tz: Int, dir: Int): Int = com.engineerclient.culling.Links.between(tx, tz, DX[dir], DZ[dir])

    // Tiles joined by openings: room per tile, wall height per tile side (lowest column top -> see over), edges broken open by block changes.
    // Every room-room edge has a door opening in its middle, known door or not. Built on game thread, read from any.
    class Portals private constructor(
        private val tiles: Array<KnownWorld.Room?>,
        private val tops: IntArray,
        private val broken: BooleanArray,
    ) {
        // Room identity per tile for the shared BFS (index of the tile's room in first-seen order, -1 = no placed room).
        private val ids = IntArray(36) { t -> val r = tiles[t]; if (r == null) -1 else (0..t).first { tiles[it] === r } }

        // null = all rooms (eye not in placed room). Room-less tile passes everything (world blocks drawn there).
        fun visible(ex: Double, ey: Double, ez: Double, vp: Matrix4f?): Set<KnownWorld.Room>? {
            val start = KnownWorld.roomAt(Math.floor(ex).toInt(), Math.floor(ez).toInt()) ?: return null
            if (ey < start.y0 - 1 || ey > start.y1 + 1 || tiles.none { it === start }) return null
            var startMask = 0L
            for (t in 0 until 36) if (tiles[t] === start) startMask = startMask or (1L shl t)
            val reached = reachedTiles(ids, tops, broken, startMask, vp)
            val seen = HashSet<KnownWorld.Room>().apply { add(start) }
            for (t in 0 until 36) if ((reached and (1L shl t)) != 0L) tiles[t]?.let { seen += it }
            return seen
        }

        companion object {
            private val roomTops = java.util.WeakHashMap<KnownWorld.Room, IntArray>()
            private val BFS = ThreadLocal.withInitial { Bfs() }

            // Tiles reached from startMask through openings (one PortalBfs, shared with dungeon culling's PortalRule.Solver).
            // ids: room identity per tile (-1 = none); tops: wall top per tile side; broken: Links slot numbering.
            fun reachedTiles(ids: IntArray, tops: IntArray, broken: BooleanArray, startMask: Long, vp: Matrix4f?): Long {
                val bfs = BFS.get()
                bfs.ids = ids; bfs.tops = tops; bfs.broken = broken; bfs.vp = vp
                return bfs.traverse(startMask, startMask, com.engineerclient.culling.CullTunables.povMaxSteps)
            }

            // Keeps old's walls if rooms unchanged. Game thread.
            fun build(old: Portals?, changed: Collection<Long>): Portals {
                val tiles = Array(36) { KnownWorld.tile(it) }
                val tops = if (old != null && old.tiles.contentEquals(tiles)) old.tops else IntArray(36 * 4) { i ->
                    val t = i / 4; val dir = i % 4
                    val r = tiles[t] ?: return@IntArray -64
                    val nx = t % 6 + DX[dir]; val nz = t / 6 + DZ[dir]
                    // Only edges to another placed room (to nothing / inside room is open anyway).
                    val there = if (nx in 0..5 && nz in 0..5) tiles[nz * 6 + nx] else null
                    if (there == null || there === r) return@IntArray -64
                    val known = roomTops.getOrPut(r) { IntArray(36 * 4) { Int.MIN_VALUE } }
                    if (known[i] == Int.MIN_VALUE) known[i] = wallTop(r, t % 6, t / 6, dir)
                    known[i]
                }
                val broken = BooleanArray(60)
                for (k in changed) {
                    val x = BlockPos.getX(k) - DungeonFrame.ORIGIN; val y = BlockPos.getY(k); val z = BlockPos.getZ(k) - DungeonFrame.ORIGIN
                    mark(broken, x, z, y, 0)
                    mark(broken, z, x, y, 1)
                }
                return Portals(tiles, tops, broken)
            }

            // axis 0: across = x (E/W edges), 1: across = z. Change within 2 blocks of an edge's gap column, outside its door -> edge broken open.
            fun mark(broken: BooleanArray, across: Int, along: Int, y: Int, axis: Int) {
                val t = Math.floorDiv(across - 15, DungeonFrame.PITCH)
                if (t !in 0..4 || across - (t * DungeonFrame.PITCH + 31) !in -2..2) return
                val ta = Math.floorDiv(along, DungeonFrame.PITCH)
                if (ta !in 0..5) return
                if (y in DungeonFrame.DOOR_Y_MIN - 1..DungeonFrame.DOOR_Y_MAX + 2 && Math.abs(along - ta * DungeonFrame.PITCH - 15) <= 2) return
                broken[if (axis == 0) com.engineerclient.culling.Links.index('E', t, ta) else com.engineerclient.culling.Links.index('S', ta, t)] = true
            }

            // Lowest of side columns' highest opaque block: above it is see-over.
            private fun wallTop(r: KnownWorld.Room, tx: Int, tz: Int, dir: Int): Int {
                val x0 = DungeonFrame.tileMin(tx); val z0 = DungeonFrame.tileMin(tz)
                var low = Int.MAX_VALUE
                for (k in 0 until DungeonFrame.TILE_SIZE) {
                    val x = when (dir) { 0 -> x0 + 30; 1 -> x0; else -> x0 + k }
                    val z = when (dir) { 2 -> z0 + 30; 3 -> z0; else -> z0 + k }
                    var top = r.y0 - 1
                    for (y in r.y1 downTo r.y0) if (r.designAt(x - r.x0, y, z - r.z0).isSolidRender) { top = y; break }
                    low = minOf(low, top)
                    if (low < r.y0) break
                }
                return low
            }
        }
    }

    // POV Previews' opening model for the shared BFS: same placed room = no hop, rect unchanged; otherwise the door opening
    // in the edge's middle plus the strip above the lower wall top (see-over), or the whole wall for room-less tiles / broken
    // edges, each projected with the view matrix and clipped to the rect. Alloc-free per call (scratch per thread).
    private class Bfs : com.engineerclient.culling.PortalBfs() {
        var ids = IntArray(0)
        var tops = IntArray(0)
        var broken = BooleanArray(0)
        var vp: Matrix4f? = null
        private val v = Vector4f()
        private val one = FloatArray(4)
        private var any = false
        private var ox0 = 0f; private var oy0 = 0f; private var ox1 = 0f; private var oy1 = 0f

        override fun edge(t: Int, n: Int, d: Int, slot: Int): Int {
            val here = ids[t]
            return if (here >= 0 && here == ids[n]) EDGE_SAME_ROOM else EDGE_OPENING
        }

        override fun clip(t: Int, n: Int, d: Int, slot: Int, c0: Float, c1: Float, c2: Float, c3: Float, out: FloatArray): Boolean {
            val here = ids[t]
            if (here >= 0 && here == ids[n]) {
                out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3
                return true
            }
            val tx = t % 6; val tz = t / 6; val nx = n % 6; val nz = n / 6
            val m = MARGIN
            // Across edge: gap column + wall each side; along: tile's 31 blocks.
            val acrossX = d < 2
            val gap = (DungeonFrame.ORIGIN + DungeonFrame.PITCH * (if (acrossX) minOf(tx, nx) else minOf(tz, nz)) + 31).toDouble()
            val a0 = DungeonFrame.tileMin(if (acrossX) tz else tx).toDouble()
            any = false
            if (here < 0 || ids[n] < 0 || broken[slot]) through(acrossX, gap, -64.0, 320.0, a0 - m, a0 + 31 + m, c0, c1, c2, c3)
            else {
                val c = a0 + 15
                through(acrossX, gap, DOOR_Y0 - m, DOOR_Y1 + m, c - 1 - m, c + 2 + m, c0, c1, c2, c3)
                val top = minOf(tops[(tz * 6 + tx) * 4 + d], tops[(nz * 6 + nx) * 4 + OPPOSITE[d]])
                through(acrossX, gap, top + 1 - m, 320.0, a0 - m, a0 + 31 + m, c0, c1, c2, c3)
            }
            if (!any) return false
            out[0] = ox0; out[1] = oy0; out[2] = ox1; out[3] = oy1
            return true
        }

        private fun through(acrossX: Boolean, gap: Double, y0: Double, y1: Double, s0: Double, s1: Double, c0: Float, c1: Float, c2: Float, c3: Float) {
            val m = MARGIN
            val ok = if (acrossX) project(vp, gap - 1 - m, y0, s0, gap + 2 + m, y1, s1, c0, c1, c2, c3, v, one)
            else project(vp, s0, y0, gap - 1 - m, s1, y1, gap + 2 + m, c0, c1, c2, c3, v, one)
            if (!ok) return
            if (!any) {
                ox0 = one[0]; oy0 = one[1]; ox1 = one[2]; oy1 = one[3]
                any = true
            } else {
                ox0 = minOf(ox0, one[0]); oy0 = minOf(oy0, one[1]); ox1 = maxOf(ox1, one[2]); oy1 = maxOf(oy1, one[3])
            }
        }
    }

    // Box corners -> screen rect clipped to clip (c0..c3) into out; false if empty. Corner behind eye -> all of clip.
    private fun project(
        vp: Matrix4f?, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double,
        c0: Float, c1: Float, c2: Float, c3: Float, v: Vector4f, out: FloatArray,
    ): Boolean {
        if (vp == null) { out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3; return true }
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (k in 0 until 8) {
            v.set((if (k and 1 == 0) x0 else x1).toFloat(), (if (k and 2 == 0) y0 else y1).toFloat(), (if (k and 4 == 0) z0 else z1).toFloat(), 1f).mul(vp)
            if (v.w <= 0.05f) { out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3; return true }
            val sx = v.x / v.w; val sy = v.y / v.w
            minX = minOf(minX, sx); maxX = maxOf(maxX, sx); minY = minOf(minY, sy); maxY = maxOf(maxY, sy)
        }
        val r0 = maxOf(minX, c0); val r1 = maxOf(minY, c1); val r2 = minOf(maxX, c2); val r3 = minOf(maxY, c3)
        if (!(r0 < r2 && r1 < r3)) return false
        out[0] = r0; out[1] = r1; out[2] = r2; out[3] = r3
        return true
    }
}
