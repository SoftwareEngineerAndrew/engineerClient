package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.pov.PovCull
import org.joml.Matrix4f
import org.joml.Vector4f
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Project I (culling side): the shared PortalBfs gives dungeon culling the same answer as the old PortalRule BFS; PovCull's
// port onto it reaches at least the old tiles (and the same on sampled poses); LinkTable's event invalidation always answers
// what a fresh read of the world says (= the poll with its windows expired) under random block / chunk events.
class ProjectIWaveTest {
    private val linkValues = arrayOf(Link.GAP, Link.GAP, Link.GAP, Link.CLOSED_DOOR, Link.OPEN_DOOR, Link.OPEN_DOOR, Link.JOIN, Link.UNKNOWN)

    @Test
    fun portalRuleUnifiedSolverEqualsOldBfs() {
        val rnd = Random(0x5eed)
        val old = OldPortalRule.Solver()
        val now = PortalRule.Solver()
        val cached = PortalRule.Solver()
        var nonEmpty = 0
        repeat(300) { world ->
            val links = Array(Links.COUNT) { linkValues[rnd.nextInt(linkValues.size)] }
            val broken = BooleanArray(Links.COUNT) { rnd.nextInt(10) == 0 }
            repeat(40) {
                val cx = DungeonFrame.ORIGIN + rnd.nextDouble() * (DungeonFrame.PITCH * DungeonFrame.TILES)
                val cz = DungeonFrame.ORIGIN + rnd.nextDouble() * (DungeonFrame.PITCH * DungeonFrame.TILES)
                val cy = 60.0 + rnd.nextDouble() * 50.0
                val yaw = rnd.nextFloat() * 360f - 180f
                val pitch = rnd.nextFloat() * 180f - 90f
                val fov = 30f + rnd.nextFloat() * 100f
                val aspect = 0.5f + rnd.nextFloat() * 2f
                val frustum = rnd.nextInt(4) != 0
                val closed = rnd.nextBoolean()
                val track = rnd.nextBoolean()
                val br = if (rnd.nextBoolean()) broken else null
                val expected = old.relevantAt(cx, cy, cz, pitchDeg = pitch, yawDeg = yaw, fovDeg = fov, aspect = aspect, useFrustum = frustum,
                    cullClosedDoors = closed, trackBrokenWalls = track, broken = br) { links[it] }
                val got = now.relevantAt(cx, cy, cz, yaw, pitch, fov, aspect, frustum, closed, track, br, links = LinkSource { links[it] })
                // topology cache: same links version across poses of this world must not change answers
                val reuse = cached.relevantAt(cx, cy, cz, yaw, pitch, fov, aspect, frustum, closed, track, br, topologyKey = world.toLong(),
                    links = LinkSource { links[it] })
                assertEquals(expected, got, "world $world pose ($cx,$cy,$cz) yaw $yaw pitch $pitch")
                assertEquals(expected, reuse, "topology cache: world $world pose ($cx,$cy,$cz)")
                if (expected != 0L) nonEmpty++
            }
        }
        assertTrue(nonEmpty > 1000, "sample must exercise the BFS ($nonEmpty non-empty)")
        assertTrue(cached.topologyReuses > 0, "topology cache never reused")
    }

    // Old PovCull.Portals.visible BFS (pre-unification), over int room ids instead of rooms; broken in old edge numbering.
    // minSteps = the one semantic difference of the shared BFS: a tile reached again by a path crossing fewer openings keeps
    // the smaller count (the old BFS skipped it when its rect was already covered, or overwrote the count with a larger one).
    private fun oldReached(ids: IntArray, tops: IntArray, brokenOld: BooleanArray, startMask: Long, vp: Matrix4f?, maxSteps: Int, minSteps: Boolean = false): Long {
        val dx = intArrayOf(1, -1, 0, 0); val dz = intArrayOf(0, 0, 1, -1); val opposite = intArrayOf(1, 0, 3, 2)
        val reached = arrayOfNulls<FloatArray>(36)
        val steps = IntArray(36)
        val queue = ArrayDeque<Int>()
        for (t in 0 until 36) if ((startMask shr t) and 1L != 0L) { reached[t] = floatArrayOf(-1f, -1f, 1f, 1f); queue += t }
        val v = Vector4f()
        while (queue.isNotEmpty()) {
            val t = queue.removeFirst()
            val rect = reached[t]!!
            val tx = t % 6; val tz = t / 6
            val here = ids[t]
            for (dir in 0 until 4) {
                val nx = tx + dx[dir]; val nz = tz + dz[dir]
                if (nx !in 0..5 || nz !in 0..5) continue
                val n = nz * 6 + nx
                val there = ids[n]
                val same = here >= 0 && here == there
                val next: FloatArray = if (same) rect else {
                    if (steps[t] >= maxSteps) continue
                    val m = PovCull.MARGIN
                    val acrossX = dir < 2
                    val gap = (DungeonFrame.ORIGIN + DungeonFrame.PITCH * (if (acrossX) minOf(tx, nx) else minOf(tz, nz)) + 31).toDouble()
                    val a0 = DungeonFrame.tileMin(if (acrossX) tz else tx).toDouble()
                    var out: FloatArray? = null
                    fun through(y0: Double, y1: Double, s0: Double, s1: Double) {
                        val r = (if (acrossX) project(vp, gap - 1 - m, y0, s0, gap + 2 + m, y1, s1, rect, v) else project(vp, s0, y0, gap - 1 - m, s1, y1, gap + 2 + m, rect, v)) ?: return
                        out = out?.let { floatArrayOf(minOf(it[0], r[0]), minOf(it[1], r[1]), maxOf(it[2], r[2]), maxOf(it[3], r[3])) } ?: r
                    }
                    val oldEdge = when (dir) { 0 -> tz * 5 + tx; 1 -> tz * 5 + tx - 1; 2 -> 30 + tx * 5 + tz; else -> 30 + tx * 5 + tz - 1 }
                    if (here < 0 || there < 0 || brokenOld[oldEdge]) through(-64.0, 320.0, a0 - m, a0 + 31 + m)
                    else {
                        val c = a0 + 15
                        through(DungeonFrame.DOOR_Y_MIN - m, DungeonFrame.DOOR_Y_MAX + 1.0 + m, c - 1 - m, c + 2 + m)
                        val top = minOf(tops[(tz * 6 + tx) * 4 + dir], tops[(nz * 6 + nx) * 4 + opposite[dir]])
                        through(top + 1 - m, 320.0, a0 - m, a0 + 31 + m)
                    }
                    out ?: continue
                }
                val prev = reached[n]
                val nSteps = if (same) steps[t] else steps[t] + 1
                if (prev != null && prev[0] <= next[0] && prev[1] <= next[1] && prev[2] >= next[2] && prev[3] >= next[3] && (!minSteps || steps[n] <= nSteps)) continue
                reached[n] = if (prev == null) next else floatArrayOf(minOf(prev[0], next[0]), minOf(prev[1], next[1]), maxOf(prev[2], next[2]), maxOf(prev[3], next[3]))
                steps[n] = if (minSteps && prev != null) minOf(steps[n], nSteps) else nSteps
                queue += n
            }
        }
        var mask = 0L
        for (t in 0 until 36) if (reached[t] != null) mask = mask or (1L shl t)
        return mask
    }

    private fun project(vp: Matrix4f?, x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double, clip: FloatArray, v: Vector4f): FloatArray? {
        if (vp == null) return clip
        var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
        for (k in 0 until 8) {
            v.set((if (k and 1 == 0) x0 else x1).toFloat(), (if (k and 2 == 0) y0 else y1).toFloat(), (if (k and 4 == 0) z0 else z1).toFloat(), 1f).mul(vp)
            if (v.w <= 0.05f) return clip
            val sx = v.x / v.w; val sy = v.y / v.w
            minX = minOf(minX, sx); maxX = maxOf(maxX, sx); minY = minOf(minY, sy); maxY = maxOf(maxY, sy)
        }
        val r = floatArrayOf(maxOf(minX, clip[0]), maxOf(minY, clip[1]), minOf(maxX, clip[2]), minOf(maxY, clip[3]))
        return if (r[0] < r[2] && r[1] < r[3]) r else null
    }

    // Random room layout: tiles merged with right/down neighbours into rooms, some tiles without a room (-1).
    private fun layout(rnd: Random): IntArray {
        val ids = IntArray(36) { it }
        fun find(t: Int): Int { var x = t; while (ids[x] != x) x = ids[x]; return x }
        for (t in 0 until 36) {
            if (t % 6 < 5 && rnd.nextInt(4) == 0) { val a = find(t); val b = find(t + 1); if (a != b) ids[maxOf(a, b)] = minOf(a, b) }
            if (t / 6 < 5 && rnd.nextInt(4) == 0) { val a = find(t); val b = find(t + 6); if (a != b) ids[maxOf(a, b)] = minOf(a, b) }
        }
        val out = IntArray(36) { find(it) }
        for (t in 0 until 36) if (rnd.nextInt(8) == 0) out[t] = -1
        return out
    }

    @Test
    fun povCullUnifiedBfsReachesTheOldTiles() {
        val rnd = Random(0xb0b)
        var samples = 0
        var equal = 0
        var supersets = 0
        val maxSteps = CullTunables.povMaxSteps
        assertEquals(CullTunables.DEF_POV_MAX_STEPS, maxSteps)
        repeat(400) {
            val ids = layout(rnd)
            val tops = IntArray(36 * 4) { if (rnd.nextInt(3) == 0) -64 else 70 + rnd.nextInt(40) }
            val brokenNew = BooleanArray(60) { rnd.nextInt(12) == 0 }
            // same broken edges in the old numbering (E edges equal; S edges were 30 + tx * 5 + tz, now 30 + tz * 6 + tx)
            val brokenOld = BooleanArray(60)
            for (tz in 0..5) for (tx in 0..5) {
                if (tx < 5) brokenOld[tz * 5 + tx] = brokenNew[Links.index('E', tx, tz)]
                if (tz < 5) brokenOld[30 + tx * 5 + tz] = brokenNew[Links.index('S', tx, tz)]
            }
            repeat(20) {
                val start = rnd.nextInt(36)
                if (ids[start] < 0) return@repeat
                var startMask = 0L
                for (t in 0 until 36) if (ids[t] == ids[start]) startMask = startMask or (1L shl t)
                val ex = DungeonFrame.tileMin(start % 6) + rnd.nextDouble() * 31
                val ez = DungeonFrame.tileMin(start / 6) + rnd.nextDouble() * 31
                val ey = 65.0 + rnd.nextDouble() * 30
                val vp: Matrix4f? = if (rnd.nextInt(5) == 0) null else {
                    val yaw = rnd.nextDouble() * Math.PI * 2; val pitch = (rnd.nextDouble() - 0.5) * Math.PI * 0.9
                    Matrix4f().perspective(Math.toRadians(50.0 + rnd.nextDouble() * 70).toFloat(), 16f / 9f, 0.05f, 512f)
                        .lookAt(ex.toFloat(), ey.toFloat(), ez.toFloat(),
                            (ex + Math.cos(pitch) * Math.sin(yaw)).toFloat(), (ey + Math.sin(pitch)).toFloat(), (ez + Math.cos(pitch) * Math.cos(yaw)).toFloat(),
                            0f, 1f, 0f)
                }
                val expected = oldReached(ids, tops, brokenOld, startMask, vp, maxSteps)
                val got = PovCull.Portals.reachedTiles(ids, tops, brokenNew, startMask, vp)
                assertEquals(expected, got and expected, "unified BFS lost tiles the old one reached (layout sample $samples)")
                // exactly the old BFS once its step bookkeeping keeps the fewest openings crossed
                assertEquals(oldReached(ids, tops, brokenOld, startMask, vp, maxSteps, minSteps = true), got, "unified BFS != old BFS with min steps (sample $samples)")
                samples++
                if (got == expected) equal++ else supersets++
            }
        }
        println("[PovCull unification] samples=$samples equal=$equal strictSuperset=$supersets")
        assertTrue(samples > 3000)
        // the extra tiles are rooms within povMaxSteps openings by their shortest path that the old bookkeeping cut off
        assertTrue(equal > 0)
    }

    // Synthetic dungeon world: solid blocks, loaded chunks. Columns/DoorBlocks read it like LevelLinks reads ClientLevel.
    private class World(rnd: Random) : Columns, DoorBlocks {
        val solid = HashMap<Long, Boolean>()
        val unloaded = HashSet<Long>()
        val colCount = HashMap<Long, Int>()

        fun key(x: Int, y: Int, z: Int) = (x.toLong() and 0xFFFFF) or ((z.toLong() and 0xFFFFF) shl 20) or (y.toLong() shl 40)
        fun col(x: Int, z: Int) = (x.toLong() and 0xFFFFFFFFL) or (z.toLong() shl 32)
        fun chunk(cx: Int, cz: Int) = (cx.toLong() and 0xFFFFFFFFL) or (cz.toLong() shl 32)

        fun isSolid(x: Int, y: Int, z: Int) = solid[key(x, y, z)] == true
        fun set(x: Int, y: Int, z: Int, s: Boolean) {
            val was = isSolid(x, y, z)
            if (was == s) return
            solid[key(x, y, z)] = s
            colCount.merge(col(x, z), if (s) 1 else -1, Int::plus)
        }

        override fun empty(x: Int, z: Int): Boolean? {
            if (chunk(x shr 4, z shr 4) in unloaded) return null
            return (colCount[col(x, z)] ?: 0) == 0
        }

        override fun isSealed(axis: Char, tx: Int, tz: Int): Boolean {
            for (along in DungeonFrame.DOOR_ALONG_MIN..DungeonFrame.DOOR_ALONG_MAX) for (y in DungeonFrame.DOOR_Y_MIN..DungeonFrame.DOOR_Y_MAX) {
                val x = Links.cellX(axis, tx, along); val z = Links.cellZ(axis, tz, along)
                if (!isSolid(x, y, z)) return false
            }
            return true
        }

        init {
            // walls on most gap columns so links start as a mix of GAP / JOIN / doors
            for (i in 0 until Links.COUNT) {
                val e = i < 30
                val axis = if (e) 'E' else 'S'
                val tx = if (e) i % 5 else (i - 30) % 6
                val tz = if (e) i / 5 else (i - 30) / 6
                val kind = rnd.nextInt(4)
                for (along in 0 until DungeonFrame.TILE_SIZE) {
                    val x = Links.cellX(axis, tx, along); val z = Links.cellZ(axis, tz, along)
                    val door = along in DungeonFrame.DOOR_ALONG_MIN..DungeonFrame.DOOR_ALONG_MAX
                    when (kind) {
                        0 -> {}                                     // gap (no wall)
                        1 -> for (y in 60..80) set(x, y, z, true)   // joined room
                        else -> for (y in 60..80) if (!door || y !in DungeonFrame.DOOR_Y_MIN..DungeonFrame.DOOR_Y_MAX || kind == 3) set(x, y, z, true)
                    }
                }
            }
        }
    }

    @Test
    fun linkTableEventInvalidationMatchesFreshReads() {
        val rnd = Random(0x11ee)
        repeat(20) {
            val world = World(rnd)
            val events = LinkTable(world, world).apply { eventMode = true }
            val poll = LinkTable(world, world).apply { eventMode = false }
            var t = 0L
            fun check(step: Int) {
                t += 1_000_000L // past every poll window
                events.now = t
                poll.now = t
                for (i in 0 until Links.COUNT) {
                    val fresh = Links.read(i, world, world)
                    assertEquals(fresh, events.get(i), "event table slot $i after step $step")
                    assertEquals(fresh, poll.get(i), "poll table slot $i after step $step")
                }
            }
            check(-1)
            repeat(600) { step ->
                when (rnd.nextInt(10)) {
                    0 -> {
                        // chunk unload / reload, blocks may change while it is away
                        val slot = rnd.nextInt(Links.COUNT)
                        val cx = LinkTable.slotChunkX(slot); val cz = LinkTable.slotChunkZ(slot)
                        val k = world.chunk(cx, cz)
                        if (k in world.unloaded) {
                            world.unloaded -= k
                            events.onChunkChanged(cx, cz, true)
                        } else {
                            world.unloaded += k
                            events.onChunkChanged(cx, cz, false)
                        }
                    }
                    else -> {
                        // block change near a gap column (door cells, MIDDLE/BESIDE columns, walls), any height
                        val slot = rnd.nextInt(Links.COUNT)
                        val e = slot < 30
                        val axis = if (e) 'E' else 'S'
                        val tx = if (e) slot % 5 else (slot - 30) % 6
                        val tz = if (e) slot / 5 else (slot - 30) / 6
                        val along = when (rnd.nextInt(3)) {
                            0 -> DungeonFrame.DOOR_ALONG_MIN + rnd.nextInt(3)
                            1 -> Links.BESIDE[rnd.nextInt(Links.BESIDE.size)]
                            else -> rnd.nextInt(DungeonFrame.TILE_SIZE)
                        }
                        var x = Links.cellX(axis, tx, along); var z = Links.cellZ(axis, tz, along)
                        val acrossShift = rnd.nextInt(3) - 1 // the wall blocks each side of the gap column too
                        if (axis == 'E') x += acrossShift else z += acrossShift
                        val y = if (rnd.nextBoolean()) DungeonFrame.DOOR_Y_MIN + rnd.nextInt(4) else rnd.nextInt(256)
                        if (world.chunk(x shr 4, z shr 4) in world.unloaded) return@repeat
                        val old = world.isSolid(x, y, z)
                        val now = rnd.nextBoolean()
                        world.set(x, y, z, now)
                        if (old != now) events.onBlockChanged(x, y, z, old, now)
                    }
                }
                check(step)
            }
        }
    }

    @Test
    fun projectITunableDefaults() {
        assertEquals(6, CullTunables.DEF_POV_MAX_STEPS) // PovCull's old MAX_STEPS literal
        assertEquals(50, CullTunables.DEF_SHADOW_LOG_BUDGET)
    }
}
