package com.engineerclient.pov

import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.p3sim.Arena
import net.minecraft.core.SectionPos
import net.minecraft.world.phys.Vec3
import java.nio.ByteBuffer
import java.util.*
import java.util.concurrent.*
import java.util.zip.GZIPInputStream
import kotlin.math.*

class PieceGrid(val w: Int, val d: Int, val y0: Int, val h: Int) {
    val nx = (w + 15) shr 4; val nz = (d + 15) shr 4; val ly0 = y0 shr 4; val ny = ((y0 + h - 1) shr 4) - ly0 + 1; val size = nx * ny * nz
    fun lx(i: Int) = i / (ny * nz); fun lz(i: Int) = (i / ny) % nz; fun ly(i: Int) = ly0 + i % ny
    fun index(lx: Int, ly: Int, lz: Int) = if (lx !in 0 until nx || lz !in 0 until nz || ly - ly0 !in 0 until ny) -1 else (lx * nz + lz) * ny + (ly - ly0)
    fun of(x: Int, y: Int, z: Int) = index(x shr 4, y shr 4, z shr 4)
}

object RoomSight {
    fun from(g: PieceGrid, from: Int, opaque: (Int, Int, Int) -> Boolean, seed: Long): ByteArray {
        val seen = BooleanArray(g.size); val rnd = Random(seed); var sources = 0
        val x0 = g.lx(from) shl 4; val x1 = minOf(x0 + 15, g.w - 1); val z0 = g.lz(from) shl 4; val z1 = minOf(z0 + 15, g.d - 1)
        val y0 = maxOf(g.ly(from) shl 4, g.y0); val y1 = minOf((g.ly(from) shl 4) + 15, g.y0 + g.h - 1)
        for (attempt in 0 until 400) {
            if (sources == 24) break
            val sx = x0 + rnd.nextInt(x1 - x0 + 1); val sy = y0 + rnd.nextInt(y1 - y0 + 1); val sz = z0 + rnd.nextInt(z1 - z0 + 1)
            if (opaque(sx, sy, sz)) continue; sources++
            repeat(64) {
                val u = rnd.nextDouble() * 2 - 1; val a = rnd.nextDouble() * Math.PI * 2; val s = sqrt(1 - u * u)
                val dx = s * cos(a); val dz = s * sin(a)
                val px = sx + rnd.nextDouble(); val py = sy + rnd.nextDouble(); val pz = sz + rnd.nextDouble()
                var x = floor(px).toInt(); var y = floor(py).toInt(); var z = floor(pz).toInt()
                val stepX = if (dx > 0) 1 else -1; val stepY = if (u > 0) 1 else -1; val stepZ = if (dz > 0) 1 else -1
                val ix = if (dx == 0.0) Double.MAX_VALUE else abs(1 / dx); val iy = if (u == 0.0) Double.MAX_VALUE else abs(1 / u); val iz = if (dz == 0.0) Double.MAX_VALUE else abs(1 / dz)
                var tx = if (dx == 0.0) Double.MAX_VALUE else (if (dx > 0) x + 1 - px else px - x) * ix
                var ty = if (u == 0.0) Double.MAX_VALUE else (if (u > 0) y + 1 - py else py - y) * iy
                var tz = if (dz == 0.0) Double.MAX_VALUE else (if (dz > 0) z + 1 - pz else pz - z) * iz
                for (step in 0 until 128) {
                    if (tx < ty && tx < tz) { x += stepX; tx += ix } else if (ty < tz) { y += stepY; ty += iy } else { z += stepZ; tz += iz }
                    if (x !in 0 until g.w || z !in 0 until g.d || y < g.y0 || y >= g.y0 + g.h) break
                    seen[g.of(x, y, z)] = true; if (opaque(x, y, z)) break
                }
            }
        }
        if (sources == 0) seen.fill(true); seen[from] = true
        val wide = BooleanArray(g.size)
        for (i in 0 until g.size) if (seen[i]) for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) g.index(g.lx(i) + dx, g.ly(i) + dy, g.lz(i) + dz).let { if (it >= 0) wide[it] = true }
        return ByteArray((g.size + 7) shr 3).also { out -> for (i in wide.indices) if (wide[i]) out[i shr 3] = (out[i shr 3].toInt() or (1 shl (i and 7))).toByte() }
    }
}

class RoomCut(val w: Int, val d: Int, val y0: Int, val h: Int, val hidden: BitSet?) {
    fun hiddenAt(x: Int, y: Int, z: Int) = hidden != null && x in 0 until w && z in 0 until d && y - y0 in 0 until h && hidden.get(((y - y0) * d + z) * w + x)
    fun drops(g: Int, pos: FloatArray, pockets: Boolean): Boolean {
        val cx = (pos[0] + pos[3] + pos[6] + pos[9]) / 4f; val cy = (pos[1] + pos[4] + pos[7] + pos[10]) / 4f; val cz = (pos[2] + pos[5] + pos[8] + pos[11]) / 4f
        fun all(axis: Int, v: Int) = (0 until 4).all { abs(pos[it * 3 + axis] - v) < EPS }
        when (g) {
            0 -> if (all(1, y0)) return true; 2 -> if (all(2, 0) && !nearDoor(cx, cy)) return true; 3 -> if (all(2, d) && !nearDoor(cx, cy)) return true
            4 -> if (all(0, 0) && !nearDoor(cz, cy)) return true; 5 -> if (all(0, w) && !nearDoor(cz, cy)) return true
        }
        if (!pockets || hidden == null) return false
        var fx = floor(cx.toDouble()).toInt(); var fy = floor(cy.toDouble()).toInt(); var fz = floor(cz.toDouble()).toInt()
        if (g < 6) {
            val axis = AXIS[g]; val p = pos[axis]; val r = p.roundToInt()
            val cell = if (abs(p - r) < EPS) (if (g and 1 == 1) r else r - 1) else floor(p.toDouble()).toInt()
            when (axis) { 0 -> fx = cell; 1 -> fy = cell; else -> fz = cell }
        }
        return hiddenAt(fx, fy, fz)
    }

    companion object {
        private const val EPS = 1e-3f; private val AXIS = intArrayOf(1, 1, 2, 2, 0, 0)
        private val DOOR_Y = (DungeonFrame.DOOR_Y_MIN - 2).toFloat()..(DungeonFrame.DOOR_Y_MAX + 4).toFloat()
        private fun nearDoor(along: Float, y: Float) = y in DOOR_Y && Math.floorMod(floor(along.toDouble()).toInt(), DungeonFrame.PITCH) in 11..19

        fun pockets(w: Int, d: Int, y0: Int, h: Int, opaque: (Int, Int, Int) -> Boolean): BitSet? {
            val n = w * d * h; if (n <= 0) return null; fun idx(x: Int, y: Int, z: Int) = ((y - y0) * d + z) * w + x
            val reached = BitSet(n); val queue = IntArray(n); var head = 0; var tail = 0
            fun seed(x: Int, y: Int, z: Int) { if (x in 0 until w && z in 0 until d && y - y0 in 0 until h && !opaque(x, y, z)) idx(x, y, z).let { i -> if (!reached.get(i)) { reached.set(i); queue[tail++] = i } } }
            for (y in DungeonFrame.DOOR_Y_MIN..DungeonFrame.DOOR_Y_MAX) { var c = 15; while (c < maxOf(w, d)) { for (a in c - 1..c + 1) { if (a < d) { seed(0, y, a); seed(w - 1, y, a) }; if (a < w) { seed(a, y, 0); seed(a, y, d - 1) } }; c += DungeonFrame.PITCH } }
            if (tail == 0) return null
            while (head < tail) { val i = queue[head++]; val x = i % w; val z = (i / w) % d; val y = i / (w * d) + y0; seed(x - 1, y, z); seed(x + 1, y, z); seed(x, y - 1, z); seed(x, y + 1, z); seed(x, y, z - 1); seed(x, y, z + 1) }
            return BitSet(n).apply { for (y in y0 until y0 + h) for (z in 0 until d) for (x in 0 until w) idx(x, y, z).let { if (!reached.get(it) && !opaque(x, y, z)) set(it) } }
        }
    }
}

object PovVisibility {
    private const val FAR = 156.0; private const val SOURCES = 32; private const val RAYS = 96
    private const val CX = 5; private const val CZ = 5; private const val CY0 = -2; private const val CY = 12; private const val CLUSTERS = CX * CZ * CY
    private const val AX = 160; private const val AZ = 160; private const val AY0 = -64; private const val AY = 384

    private val known = ConcurrentHashMap<Long, BitSet>(); val knownCount get() = known.size
    private val asked = ConcurrentHashMap.newKeySet<Long>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "pose pov visibility").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }
    @Volatile private var solid: BitSet? = null

    fun clusters(eye: Vec3): BitSet? {
        if (!KnownWorld.bossFloor() || eye.x < 0 || eye.z < 0 || eye.x >= AX || eye.z >= AZ) return null
        val s = SectionPos.asLong(floor(eye.x).toInt() shr 4, floor(eye.y).toInt() shr 4, floor(eye.z).toInt() shr 4)
        known[s]?.let { return it }
        if (asked.add(s)) {
            val disk = if (MeshDisk.ready) MeshDisk.read("v/$s") else null
            if (disk != null) known[s] = BitSet.valueOf(disk.second) else worker.execute { runCatching { work(s) }.onFailure { asked.remove(s) } }
        }
        return known[s]
    }

    fun index(key: Long): Int { val x = SectionPos.x(key); val y = SectionPos.y(key) - CY0; val z = SectionPos.z(key); return if (x !in 0 until CX || z !in 0 until CZ || y !in 0 until CY) -1 else (y * CZ + z) * CX + x }

    private fun work(s: Long) {
        val grid = solid ?: buildSolid().also { solid = it }
        val sx = SectionPos.x(s) shl 4; val sy = SectionPos.y(s) shl 4; val sz = SectionPos.z(s) shl 4
        val rnd = Random(s); val from = IntArray(SOURCES); var fn = 0
        for (i in 0 until 400) {
            if (fn >= SOURCES) break; val x = sx + rnd.nextInt(16); val y = sy + rnd.nextInt(16); val z = sz + rnd.nextInt(16)
            if (!opaque(grid, x, y, z)) from[fn++] = (x shl 20) or ((y - AY0) shl 10) or z
        }
        val seen = BitSet(CLUSTERS)
        if (fn == 0) seen.set(0, CLUSTERS) else for (i in 0 until CLUSTERS) {
            val cx = i % CX; val cz = (i / CX) % CZ; val cy = i / (CX * CZ) + CY0; val x0 = cx shl 5; val y0 = cy shl 5; val z0 = cz shl 5
            val nx = (sx + 8).coerceIn(x0, x0 + 31) - (sx + 8); val ny = (sy + 8).coerceIn(y0, y0 + 31) - (sy + 8); val nz = (sz + 8).coerceIn(z0, z0 + 31) - (sz + 8)
            if (sqrt((nx * nx + ny * ny + nz * nz).toDouble()) > FAR) continue
            if (sx shr 5 == cx && sy shr 5 == cy && sz shr 5 == cz) { seen.set(i); continue }
            for (t in 0 until RAYS) { val f = from[rnd.nextInt(fn)]; if (clear(grid, f ushr 20, ((f ushr 10) and 1023) + AY0, f and 1023, x0 + rnd.nextInt(32), y0 + rnd.nextInt(32), z0 + rnd.nextInt(32))) { seen.set(i); break } }
        }
        val wide = seen.clone() as BitSet; var i = seen.nextSetBit(0)
        while (i >= 0) {
            val cx = i % CX; val cz = (i / CX) % CZ; val cy = i / (CX * CZ)
            for (dx in -1..1) for (dy in -1..1) for (dz in -1..1) { val x = cx + dx; val y = cy + dy; val z = cz + dz; if (x in 0 until CX && z in 0 until CZ && y in 0 until CY) wide.set((y * CZ + z) * CX + x) }
            i = seen.nextSetBit(i + 1)
        }
        known[s] = wide; MeshDisk.write("v/$s", CLUSTERS, wide.toByteArray())
    }

    private fun opaque(g: BitSet, x: Int, y: Int, z: Int) = x in 0 until AX && z in 0 until AZ && y - AY0 in 0 until AY && g[((y - AY0) * AZ + z) * AX + x]
    private fun clear(g: BitSet, x0: Int, y0: Int, z0: Int, x1: Int, y1: Int, z1: Int): Boolean {
        val dx = (x1 - x0).toDouble(); val dy = (y1 - y0).toDouble(); val dz = (z1 - z0).toDouble()
        var x = x0; var y = y0; var z = z0; val sx = if (dx > 0) 1 else -1; val sy = if (dy > 0) 1 else -1; val sz = if (dz > 0) 1 else -1
        val tdx = if (dx != 0.0) abs(1 / dx) else Double.MAX_VALUE; val tdy = if (dy != 0.0) abs(1 / dy) else Double.MAX_VALUE; val tdz = if (dz != 0.0) abs(1 / dz) else Double.MAX_VALUE
        var tx = tdx / 2; var ty = tdy / 2; var tz = tdz / 2
        while (x != x1 || y != y1 || z != z1) {
            if (tx <= ty && tx <= tz) { x += sx; tx += tdx } else if (ty <= tz) { y += sy; ty += tdy } else { z += sz; tz += tdz }
            if (x == x1 && y == y1 && z == z1) return true; if (opaque(g, x, y, z)) return false
        }
        return true
    }

    private fun buildSolid(): BitSet {
        val a = Arena.data; val g = BitSet(AX * AZ * AY)
        for (y in 0 until AY) for (z in 0 until AZ) for (x in 0 until AX) if (a.get(x, y + AY0, z).isSolidRender) g.set((y * AZ + z) * AX + x)
        PovVisibility::class.java.getResourceAsStream("/posepov/boss-dynamic.bin.gz")?.use { raw ->
            val b = ByteBuffer.wrap(GZIPInputStream(raw).readAllBytes())
            repeat(b.int) { val x = b.get().toInt() and 255; val y = b.get().toInt() and 255; val z = b.get().toInt() and 255; if (x < AX && z < AZ && y - AY0 in 0 until AY) g.clear(((y - AY0) * AZ + z) * AX + x) }
        }
        return g
    }
}
