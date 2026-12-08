package com.engineerclient.pov

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.renderpearl.api.GpuFormat
import com.mojang.renderpearl.api.buffers.GpuBuffer
import com.mojang.renderpearl.api.pipeline.*
import com.mojang.renderpearl.api.vertex.VertexFormat
import net.minecraft.client.renderer.BindGroupLayouts
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.TextureAtlasSprite
import net.minecraft.resources.Identifier
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.*
import kotlin.math.*

object CompactMesh {
    const val VERTEX = 16; const val GROUPS = 14; const val FAR_GROUPS = 6
    private const val POS_SCALE = 64f; private const val POS_OFFSET = 256f; private const val UV_SCALE = 2048f
    private const val EPS = 1e-3f; private const val MAX_RUN = 16; private const val PLANE_STEPS = 128f
    private val AXIS_A = intArrayOf(0, 0, 0, 0, 2, 2); private val AXIS_B = intArrayOf(2, 2, 1, 1, 1, 1); private val AXIS_N = intArrayOf(1, 1, 2, 2, 0, 0)
    fun groupDir(g: Int) = when { g < 6 -> g; g == 6 || g == 13 -> -1; else -> g - 7 }

    object SpriteTable {
        @Volatile private var index: IdentityHashMap<TextureAtlasSprite, Int>? = null
        @Volatile var buffer: GpuBuffer? = null; private set; @Volatile var generation = 0; private set
        val ready get() = buffer != null && index != null
        fun of(s: TextureAtlasSprite) = index?.get(s) ?: 0
        fun clear() { buffer?.close(); buffer = null; index = null }
        fun ensure(): Boolean {
            if (ready) return true; val list = MeshCodec.sprites()?.list ?: return false
            val b = ByteBuffer.allocateDirect(maxOf(1, list.size) * 16).order(ByteOrder.nativeOrder())
            val idx = IdentityHashMap<TextureAtlasSprite, Int>(list.size * 2)
            for ((i, s) in list.withIndex()) { b.putFloat(s.u0).putFloat(s.v0).putFloat(s.u1 - s.u0).putFloat(s.v1 - s.v0); idx[s] = i }
            if (list.isEmpty()) b.putFloat(0f).putFloat(0f).putFloat(0f).putFloat(0f); b.flip(); buffer?.close()
            buffer = RenderSystem.getDevice().createBuffer({ "pov previews sprites" }, GpuBuffer.USAGE_UNIFORM_TEXEL_BUFFER, b)
            index = idx; generation++; return true
        }
    }

    class Quads(capacity: Int = 256) {
        var n = 0; private set; var sprite = IntArray(capacity); private set; var dir = ByteArray(capacity); private set
        var pos = FloatArray(capacity * 12); private set; var uv = FloatArray(capacity * 8); private set; var col = IntArray(capacity * 4); private set
        fun clear() { n = 0 }
        fun add(spriteIndex: Int, side: Int): Int {
            if (n == sprite.size) { val c = n * 2; sprite = sprite.copyOf(c); dir = dir.copyOf(c); pos = pos.copyOf(c * 12); uv = uv.copyOf(c * 8); col = col.copyOf(c * 4) }
            sprite[n] = spriteIndex; dir[n] = side.toByte(); return n++
        }
    }

    class Packed(val bytes: ByteBuffer, val counts: IntArray) { val quads get() = counts.sum() }
    private class RunKey(var side: Int = 0, var plane: Int = 0, var sprite: Int = 0, var orient: Int = 0, var shape: Long = 0L, var c0: Int = 0, var c1: Int = 0, var c2: Int = 0, var c3: Int = 0) {
        fun copy() = RunKey(side, plane, sprite, orient, shape, c0, c1, c2, c3)
        override fun hashCode(): Int { var h = side * 31 + plane; h = h * 31 + sprite; h = h * 31 + orient; h = h * 31 + shape.hashCode(); h = h * 31 + c0; h = h * 31 + c1; h = h * 31 + c2; return h * 31 + c3 }
        override fun equals(other: Any?) = other is RunKey && side == other.side && plane == other.plane && sprite == other.sprite && orient == other.orient && shape == other.shape && c0 == other.c0 && c1 == other.c1 && c2 == other.c2 && c3 == other.c3
    }
    private class Run(val key: RunKey, pattern: IntArray, frac: FloatArray) {
        val pat = pattern.copyOf(); val frac = frac.copyOf(); var cells = LongArray(16); var len = 0
        fun add(k: Long) { if (len == cells.size) cells = cells.copyOf(len * 2); cells[len++] = k }
        val alongA get() = frac[0] < EPS && frac[1] > 1 - EPS && key.c0 == key.c1 && key.c2 == key.c3
        val alongB get() = frac[2] < EPS && frac[3] > 1 - EPS && key.c0 == key.c2 && key.c1 == key.c3
    }
    private class GroupBuf {
        var buf: ByteBuffer = ByteBuffer.allocate(4096).order(ByteOrder.nativeOrder()); var quads = 0
        fun clear() { buf.clear(); quads = 0 }
        fun putV(x: Float, y: Float, z: Float, sp: Int, u: Float, v: Float, col: Int) {
            if (buf.remaining() < 16) { val p = buf.position(); buf = ByteBuffer.allocate(buf.capacity() * 2).order(ByteOrder.nativeOrder()).apply { put(buf.array(), 0, p) } }
            buf.putShort(p16(x)).putShort(p16(y)).putShort(p16(z)).putShort(sp.toShort()).putShort(uv16(u)).putShort(uv16(v)).putInt(col)
        }
    }
    private class Scratch {
        val groups = Array(GROUPS) { GroupBuf() }; val runs = HashMap<RunKey, Run>(); val probe = RunKey()
        val pattern = IntArray(8); val frac = FloatArray(4); val cell = IntArray(2); val corners = IntArray(4); val p = FloatArray(3)
        var keep = BooleanArray(256); var used = BooleanArray(256)
    }
    private val scratch = ThreadLocal.withInitial { Scratch() }
    private fun cellKey(a: Int, b: Int) = (b.toLong() shl 32) or ((a.toLong() + 0x8000_0000L) and 0xFFFFFFFFL)
    private fun p16(v: Float) = ((v + POS_OFFSET) * POS_SCALE + 0.5f).toInt().coerceIn(0, 65535).toShort()
    private fun uv16(v: Float) = (v * UV_SCALE + 0.5f).toInt().coerceIn(0, 65535).toShort()
    private fun groupIdx(side: Int, big: Boolean) = if (side in 0..5) (if (big) side else 7 + side) else (if (big) 6 else 13)
    private fun coord(q: Quads, i: Int, k: Int, axis: Int, ox: Float, oz: Float) = q.pos[i * 12 + k * 3 + axis] - (if (axis == 0) ox else if (axis == 2) oz else 0f)

    fun pack(q: Quads, ox: Float = 0f, oz: Float = 0f): Packed {
        val sc = scratch.get(); val runs = sc.runs; runs.clear(); for (g in sc.groups) g.clear()
        if (sc.keep.size < q.n) sc.keep = BooleanArray(maxOf(sc.keep.size * 2, q.n))
        val keep = sc.keep; val pattern = sc.pattern; val frac = sc.frac; val cell = sc.cell; val corners = sc.corners; val probe = sc.probe
        for (i in 0 until q.n) {
            keep[i] = false; val side = q.dir[i].toInt()
            if (side !in 0..5 || !cellFace(q, i, side, ox, oz, pattern, frac, cell)) { keep[i] = true; continue }
            for (k in 0 until 4) corners[pattern[k * 2] + 2 * pattern[k * 2 + 1]] = q.col[i * 4 + k]
            if (!(corners[0] == corners[1] && corners[2] == corners[3]) && !(corners[0] == corners[2] && corners[1] == corners[3])) { keep[i] = true; continue }
            val orient = orientation(q, i, pattern, frac); if (orient < 0) { keep[i] = true; continue }
            val n = AXIS_N[side]; val plane = ((q.pos[i * 12 + n] - (if (n == 0) ox else if (n == 2) oz else 0f)) * PLANE_STEPS).roundToInt()
            val shape = ((frac[0] * PLANE_STEPS).roundToLong() shl 48) or (((frac[1] * PLANE_STEPS).roundToLong() and 0xFFFF) shl 32) or
                (((frac[2] * PLANE_STEPS).roundToLong() and 0xFFFF) shl 16) or ((frac[3] * PLANE_STEPS).roundToLong() and 0xFFFF)
            probe.side = side; probe.plane = plane; probe.sprite = q.sprite[i]; probe.orient = orient; probe.shape = shape
            probe.c0 = corners[0]; probe.c1 = corners[1]; probe.c2 = corners[2]; probe.c3 = corners[3]
            (runs[probe] ?: Run(probe.copy(), pattern, frac).also { runs[it.key] = it }).add(cellKey(cell[0], cell[1]))
        }
        for (i in 0 until q.n) if (keep[i]) {
            val gb = sc.groups[groupIdx(q.dir[i].toInt(), area(q.pos, i * 12) >= 0.5f - EPS)]; val sp = q.sprite[i]
            for (k in 0 until 4) { val p = i * 12 + k * 3; val u = i * 8 + k * 2; gb.putV(q.pos[p] - ox, q.pos[p + 1], q.pos[p + 2] - oz, sp, q.uv[u], q.uv[u + 1], q.col[i * 4 + k]) }
            gb.quads++
        }
        for (run in runs.values) {
            val cells = run.cells; Arrays.sort(cells, 0, run.len)
            var u = 0; for (idx in 0 until run.len) if (idx == 0 || cells[idx] != cells[idx - 1]) cells[u++] = cells[idx]
            if (sc.used.size < u) sc.used = BooleanArray(maxOf(sc.used.size * 2, u)); val used = sc.used; Arrays.fill(used, 0, u, false)
            val maxW = if (run.alongA) MAX_RUN else 1; val maxH = if (run.alongB) MAX_RUN else 1
            val rk = run.key; val na = AXIS_A[rk.side]; val nb = AXIS_B[rk.side]; val nn = AXIS_N[rk.side]; val pl = rk.plane / PLANE_STEPS
            val rf = run.frac; val rp = run.pat; val uAlongB = rk.orient and 4 != 0; val p = sc.p
            for (idx in 0 until u) {
                if (used[idx]) continue; val c = cells[idx]; val a = ((c and 0xFFFFFFFFL) - 0x8000_0000L).toInt(); val b = (c shr 32).toInt()
                var w = 1; while (w < maxW) { val j = Arrays.binarySearch(cells, 0, u, cellKey(a + w, b)); if (j < 0 || used[j]) break; w++ }
                var h = 1; rows@ while (h < maxH) { for (x in a until a + w) { val j = Arrays.binarySearch(cells, 0, u, cellKey(x, b + h)); if (j < 0 || used[j]) break@rows }; h++ }
                for (y in b until b + h) for (x in a until a + w) used[Arrays.binarySearch(cells, 0, u, cellKey(x, y))] = true
                val gb = sc.groups[groupIdx(rk.side, (w - 1 + rf[1] - rf[0]) * (h - 1 + rf[3] - rf[2]) >= 0.5f - EPS)]
                for (k in 0 until 4) {
                    val ca = if (rp[k * 2] == 1) w - 1 + rf[1] else rf[0]; val cb = if (rp[k * 2 + 1] == 1) h - 1 + rf[3] else rf[2]
                    p[na] = a + ca; p[nb] = b + cb; p[nn] = pl; val uRaw = if (uAlongB) cb else ca; val vRaw = if (uAlongB) ca else cb
                    val uu = if (rk.orient and 2 != 0) (if (uAlongB) h else w) - uRaw else uRaw
                    val vv = if (rk.orient and 1 != 0) (if (uAlongB) w else h) - vRaw else vRaw
                    val col = when (rp[k * 2] + 2 * rp[k * 2 + 1]) { 0 -> rk.c0; 1 -> rk.c1; 2 -> rk.c2; else -> rk.c3 }
                    gb.putV(p[0], p[1], p[2], rk.sprite, uu, vv, col)
                }
                gb.quads++
            }
        }
        val out = ByteBuffer.allocateDirect(maxOf(1, sc.groups.sumOf { it.quads }) * 4 * VERTEX).order(ByteOrder.nativeOrder())
        val counts = IntArray(GROUPS) { g -> sc.groups[g].let { if (it.quads > 0) out.put(it.buf.array(), 0, it.buf.position()); it.quads } }
        out.flip(); return Packed(out, counts)
    }

    private fun area(p: FloatArray, o: Int): Float {
        val ax = p[o + 6] - p[o]; val ay = p[o + 7] - p[o + 1]; val az = p[o + 8] - p[o + 2]
        val bx = p[o + 9] - p[o + 3]; val by = p[o + 10] - p[o + 4]; val bz = p[o + 11] - p[o + 5]
        val cx = ay * bz - az * by; val cy = az * bx - ax * bz; val cz = ax * by - ay * bx
        return sqrt((cx * cx + cy * cy + cz * cz).toDouble()).toFloat() / 2f
    }

    private fun cellFace(q: Quads, i: Int, side: Int, ox: Float, oz: Float, pattern: IntArray, frac: FloatArray, cell: IntArray): Boolean {
        val na = AXIS_A[side]; val nb = AXIS_B[side]; val nn = AXIS_N[side]; val plane = coord(q, i, 0, nn, ox, oz)
        var amin = Float.MAX_VALUE; var bmin = Float.MAX_VALUE; var amax = -Float.MAX_VALUE; var bmax = -Float.MAX_VALUE
        for (k in 0 until 4) {
            if (abs(coord(q, i, k, nn, ox, oz) - plane) > EPS) return false
            val a = coord(q, i, k, na, ox, oz); val b = coord(q, i, k, nb, ox, oz)
            amin = minOf(amin, a); amax = maxOf(amax, a); bmin = minOf(bmin, b); bmax = maxOf(bmax, b)
        }
        if (amax - amin < EPS || bmax - bmin < EPS) return false
        val ca = floor((amin + EPS).toDouble()).toInt(); val cb = floor((bmin + EPS).toDouble()).toInt()
        if (amax > ca + 1 + EPS || bmax > cb + 1 + EPS) return false
        var seen = 0
        for (k in 0 until 4) {
            val a = coord(q, i, k, na, ox, oz); val b = coord(q, i, k, nb, ox, oz)
            val la = abs(a - amin) < EPS; val ha = abs(a - amax) < EPS; val lb = abs(b - bmin) < EPS; val hb = abs(b - bmax) < EPS
            if (!(la || ha) || !(lb || hb)) return false
            val pa = if (ha) 1 else 0; val pb = if (hb) 1 else 0; pattern[k * 2] = pa; pattern[k * 2 + 1] = pb; seen = seen or (1 shl (pa * 2 + pb))
        }
        if (seen != 15) return false; cell[0] = ca; cell[1] = cb; frac[0] = amin - ca; frac[1] = amax - ca; frac[2] = bmin - cb; frac[3] = bmax - cb; return true
    }

    private fun orientation(q: Quads, i: Int, pattern: IntArray, frac: FloatArray): Int {
        for (o in 0 until 8) {
            var ok = true
            for (k in 0 until 4) {
                val a = if (pattern[k * 2] == 1) frac[1] else frac[0]; val b = if (pattern[k * 2 + 1] == 1) frac[3] else frac[2]
                val uAlongB = o and 4 != 0; val uRaw = if (uAlongB) b else a; val vRaw = if (uAlongB) a else b
                val u = if (o and 2 != 0) 1 - uRaw else uRaw; val v = if (o and 1 != 0) 1 - vRaw else vRaw
                if (abs(q.uv[i * 8 + k * 2] - u) > EPS || abs(q.uv[i * 8 + k * 2 + 1] - v) > EPS) { ok = false; break }
            }
            if (ok) return o
        }
        return -1
    }

    fun fromVertices(vertices: ByteBuffer, into: Quads): Boolean {
        val sp = MeshCodec.sprites() ?: return false; val b = vertices.duplicate().order(ByteOrder.nativeOrder())
        val base = b.position(); val quads = b.remaining() / (MeshCodec.VERTEX * 4)
        for (qi in 0 until quads) {
            val at = base + qi * 96; var cu = 0f; var cv = 0f; for (k in 0 until 4) { cu += b.getFloat(at + k * 24 + 12); cv += b.getFloat(at + k * 24 + 16) }
            val s = sp.at(cu / 4, cv / 4) ?: continue; val i = into.add(SpriteTable.of(s), MeshCodec.facing(b, at))
            for (k in 0 until 4) {
                val v = at + k * 24; into.pos[i * 12 + k * 3] = b.getFloat(v); into.pos[i * 12 + k * 3 + 1] = b.getFloat(v + 4); into.pos[i * 12 + k * 3 + 2] = b.getFloat(v + 8)
                into.uv[i * 8 + k * 2] = if (s.u1 > s.u0) (b.getFloat(v + 12) - s.u0) / (s.u1 - s.u0) else 0f
                into.uv[i * 8 + k * 2 + 1] = if (s.v1 > s.v0) (b.getFloat(v + 16) - s.v0) / (s.v1 - s.v0) else 0f; into.col[i * 4 + k] = b.getInt(v + 20)
            }
        }
        return true
    }
}

object PoseShader {
    val FORMAT: VertexFormat = VertexFormat.builder(0).addAttribute("Position", GpuFormat.RGBA16_UINT).addAttribute("UV0", GpuFormat.RG16_UINT).addAttribute("Color", GpuFormat.RGBA8_UNORM).build()
    private val SPRITES: BindGroupLayout = BindGroupLayout.builder().withUniform("PoseSprites", UniformType.TEXEL_BUFFER, GpuFormat.RGBA32_FLOAT).build()
    val PIPELINE: RenderPipeline = pipeline("pose_pov_compact", false); val CULLED: RenderPipeline = pipeline("pose_pov_compact_culled", true)
    private fun pipeline(name: String, cull: Boolean) = RenderPipelines.register(RenderPipeline.builder()
        .withLocation(Identifier.fromNamespaceAndPath("engineerclient", "pipeline/$name"))
        .withVertexShader(Identifier.fromNamespaceAndPath("engineerclient", "core/pose_pov")).withFragmentShader(Identifier.fromNamespaceAndPath("engineerclient", "core/pose_pov"))
        .withBindGroupLayout(BindGroupLayouts.GLOBALS).withBindGroupLayout(BindGroupLayouts.PROJECTION)
        .withBindGroupLayout(BindGroupLayouts.DYNAMIC_TRANSFORMS).withBindGroupLayout(BindGroupLayouts.SAMPLER0).withBindGroupLayout(SPRITES)
        .withVertexBinding(0, FORMAT).withPrimitiveTopology(PrimitiveTopology.QUADS).withColorTargetState(ColorTargetState.DEFAULT)
        .withCull(cull).withDepthStencilState(DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true)).build())
}
