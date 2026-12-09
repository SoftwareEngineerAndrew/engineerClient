package com.engineerclient.render.overlay

import com.adm.utils.render.BoxBatch
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import io.github.aeterna.gpu.OverlayGpuBatchManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * BoxBatch -> retained vertex bytes, every variant in one buffer. Positions relative to an integer origin (floor of the batch's
 * bounds centre), so float precision depends on the layer's size, not on how far it is from 0,0 (the old path stored float world
 * coordinates). Vertex order and attribute packing are exactly what the old path's BufferBuilder produced (PrimitiveRenderer:
 * renderLineBox / addChainedFilledBoxVertices / renderSegment; LINES vertices emitted twice like BufferBuilder.endLastVertex),
 * pinned by OverlayEngineTest. Tracers (camera end resolved in the shader): Position = target on all 4 vertices, the two start
 * vertices carry Normal.x = +1, the end ones -1, LineWidth negated.
 */
object OverlayTessellator {
    private val LINE = DefaultVertexFormat.POSITION_COLOR_NORMAL_LINE_WIDTH
    private val QUAD = DefaultVertexFormat.POSITION_COLOR
    val LINE_STRIDE = LINE.vertexSize
    val QUAD_STRIDE = QUAD.vertexSize
    private val L_POS = LINE.getElement("Position")!!.offset()
    private val L_COLOR = LINE.getElement("Color")!!.offset()
    private val L_NORMAL = LINE.getElement("Normal")!!.offset()
    private val L_WIDTH = LINE.getElement("LineWidth")!!.offset()
    private val Q_POS = QUAD.getElement("Position")!!.offset()
    private val Q_COLOR = QUAD.getElement("Color")!!.offset()

    const val BOX_LINE_VERTICES = 48   // 12 edges x 2 ends x 2 (LINES duplicate)
    const val BOX_QUAD_VERTICES = 24   // 6 faces x 4
    const val SEGMENT_VERTICES = 4
    private const val REGION_ALIGN = 64

    class Result {
        var totalBytes = 0
        val offsets = IntArray(OverlayGpuBatchManager.VARIANTS)
        val counts = IntArray(OverlayGpuBatchManager.VARIANTS)
        val order = ByteArray(OverlayGpuBatchManager.VARIANTS)
        var orderLen = 0
        var originX = 0
        var originY = 0
        var originZ = 0
        var hasTracer = false
        var items = 0
        // see-through (no depth) items as runs in item order: the old path drew them through one strictly ordered NoDepthSubmit,
        // a new draw at every render type switch, so their draw order is the item order (depth variants: grouped by type)
        var runVariant = IntArray(16)
        var runStart = IntArray(16)
        var runCount = IntArray(16)
        var runLen = 0
    }

    val result = Result()
    // scratch reallocations (initial 64 KiB is structural: it only decides how often this grows; on the Overlay Engine HUD)
    @JvmField var grows = 0L
    var buffer: ByteBuffer = ByteBuffer.allocateDirect(64 * 1024).order(ByteOrder.nativeOrder())
        private set
    private val cursor = IntArray(OverlayGpuBatchManager.VARIANTS)

    fun verticesOf(kind: Int): Int = when {
        kind and (BoxBatch.KIND_SEGMENT or BoxBatch.KIND_TRACER) != 0 -> SEGMENT_VERTICES
        kind and BoxBatch.KIND_OUTLINE != 0 -> BOX_LINE_VERTICES
        else -> BOX_QUAD_VERTICES
    }

    /** Fills [buffer] / [result] (reused; read before the next call). Render thread. */
    fun tessellate(batch: BoxBatch): Result {
        val r = result
        val n = batch.count
        r.items = n
        r.orderLen = 0
        r.runLen = 0
        r.hasTracer = false
        r.counts.fill(0)
        if (n == 0) {
            r.totalBytes = 0
            r.originX = 0; r.originY = 0; r.originZ = 0
            return r
        }
        val kinds = batch.kinds
        val b = batch.bounds
        var minX = Double.POSITIVE_INFINITY; var minY = Double.POSITIVE_INFINITY; var minZ = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY; var maxY = Double.NEGATIVE_INFINITY; var maxZ = Double.NEGATIVE_INFINITY
        var seen = 0
        for (i in 0 until n) {
            val k = kinds[i].toInt()
            val v = k and BoxBatch.VARIANT_MASK
            if (seen and (1 shl v) == 0) { seen = seen or (1 shl v); r.order[r.orderLen++] = v.toByte() }
            r.counts[v] += verticesOf(k)
            if (k and BoxBatch.KIND_TRACER != 0) r.hasTracer = true
            val o = i * 6
            val ends = if (k and BoxBatch.KIND_TRACER != 0) 1 else 2
            for (e in 0 until ends) {
                val x = b[o + e * 3]; val y = b[o + e * 3 + 1]; val z = b[o + e * 3 + 2]
                if (x < minX) minX = x; if (x > maxX) maxX = x
                if (y < minY) minY = y; if (y > maxY) maxY = y
                if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
            }
        }
        r.originX = OverlayMath.originOf(minX, maxX)
        r.originY = OverlayMath.originOf(minY, maxY)
        r.originZ = OverlayMath.originOf(minZ, maxZ)
        var total = 0
        for (v in 0 until OverlayGpuBatchManager.VARIANTS) {
            r.offsets[v] = total
            cursor[v] = total
            if (r.counts[v] > 0) total = align(total + r.counts[v] * strideOf(v), REGION_ALIGN)
        }
        r.totalBytes = total
        if (buffer.capacity() < total) { buffer = ByteBuffer.allocateDirect(maxOf(total, buffer.capacity() * 2)).order(ByteOrder.nativeOrder()); grows++ }
        val buf = buffer
        buf.clear()
        val ox = r.originX.toDouble(); val oy = r.originY.toDouble(); val oz = r.originZ.toDouble()
        for (i in 0 until n) {
            val k = kinds[i].toInt()
            val v = k and BoxBatch.VARIANT_MASK
            val o = i * 6
            val rgba = batch.colors[i]
            val w = batch.widths[i]
            if (v and OverlayGpuBatchManager.V_DEPTH == 0) addRun(r, v, (cursor[v] - r.offsets[v]) / strideOf(v), verticesOf(k))
            cursor[v] = when {
                k and BoxBatch.KIND_TRACER != 0 -> tracer(buf, cursor[v], (b[o] - ox).toFloat(), (b[o + 1] - oy).toFloat(), (b[o + 2] - oz).toFloat(), rgba, w)
                k and BoxBatch.KIND_SEGMENT != 0 -> segment(
                    buf, cursor[v], b[o] - ox, b[o + 1] - oy, b[o + 2] - oz, b[o + 3] - ox, b[o + 4] - oy, b[o + 5] - oz,
                    b[o + 3] - b[o], b[o + 4] - b[o + 1], b[o + 5] - b[o + 2], rgba, batch.colors2[i], w
                )
                k and BoxBatch.KIND_OUTLINE != 0 -> lineBox(
                    buf, cursor[v], (b[o] - ox).toFloat(), (b[o + 1] - oy).toFloat(), (b[o + 2] - oz).toFloat(),
                    (b[o + 3] - ox).toFloat(), (b[o + 4] - oy).toFloat(), (b[o + 5] - oz).toFloat(),
                    b[o + 3].toFloat() - b[o].toFloat(), b[o + 4].toFloat() - b[o + 1].toFloat(), b[o + 5].toFloat() - b[o + 2].toFloat(), rgba, w
                )
                else -> filledBox(
                    buf, cursor[v], (b[o] - ox).toFloat(), (b[o + 1] - oy).toFloat(), (b[o + 2] - oz).toFloat(),
                    (b[o + 3] - ox).toFloat(), (b[o + 4] - oy).toFloat(), (b[o + 5] - oz).toFloat(), rgba
                )
            }
        }
        return r
    }

    fun strideOf(v: Int): Int = if (v and OverlayGpuBatchManager.V_LINE != 0) LINE_STRIDE else QUAD_STRIDE

    private fun addRun(r: Result, v: Int, start: Int, count: Int) {
        val last = r.runLen - 1
        if (last >= 0 && r.runVariant[last] == v && r.runStart[last] + r.runCount[last] == start) {
            r.runCount[last] += count
            return
        }
        if (r.runLen == r.runVariant.size) {
            val cap = r.runLen * 2
            r.runVariant = r.runVariant.copyOf(cap); r.runStart = r.runStart.copyOf(cap); r.runCount = r.runCount.copyOf(cap)
            grows++
        }
        r.runVariant[r.runLen] = v
        r.runStart[r.runLen] = start
        r.runCount[r.runLen] = count
        r.runLen++
    }

    private fun align(v: Int, a: Int) = (v + a - 1) / a * a

    // = BufferBuilder.putNormals (Mth.clamp keeps NaN: a zero-length direction packs as 0)
    private fun normalByte(c: Float): Byte {
        val clamped = if (c < -1.0f) -1.0f else Math.min(c, 1.0f)
        return ((clamped * 127.0f).toInt() and 0xFF).toByte()
    }

    private fun lineVertex(buf: ByteBuffer, at: Int, x: Float, y: Float, z: Float, rgba: Int, nx: Byte, ny: Byte, nz: Byte, width: Float): Int {
        var p = at
        for (copy in 0 until 2) {
            buf.putFloat(p + L_POS, x); buf.putFloat(p + L_POS + 4, y); buf.putFloat(p + L_POS + 8, z)
            buf.put(p + L_COLOR, (rgba shr 16).toByte()); buf.put(p + L_COLOR + 1, (rgba shr 8).toByte())
            buf.put(p + L_COLOR + 2, rgba.toByte()); buf.put(p + L_COLOR + 3, (rgba ushr 24).toByte())
            buf.put(p + L_NORMAL, nx); buf.put(p + L_NORMAL + 1, ny); buf.put(p + L_NORMAL + 2, nz); buf.put(p + L_NORMAL + 3, 0)
            buf.putFloat(p + L_WIDTH, width)
            p += LINE_STRIDE
        }
        return p
    }

    // = PrimitiveRenderer.renderLineBox edge(): both ends carry (b - a) as given to setNormal(pose, ..). The level pose has
    // trustedNormals (PoseStack default), so it is NOT normalized: BufferBuilder clamps each component to [-1, 1]. (dx, dy, dz)
    // come from the old path's float world coordinates so the packed bytes match it exactly.
    private fun edge(buf: ByteBuffer, at: Int, ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float, dx: Float, dy: Float, dz: Float, rgba: Int, width: Float): Int {
        val nx = normalByte(dx); val ny = normalByte(dy); val nz = normalByte(dz)
        val p = lineVertex(buf, at, ax, ay, az, rgba, nx, ny, nz, width)
        return lineVertex(buf, p, bx, by, bz, rgba, nx, ny, nz, width)
    }

    // local corners + world-float extents (wx = maxX - minX in the old path's float world coordinates)
    private fun lineBox(buf: ByteBuffer, at: Int, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, wx: Float, wy: Float, wz: Float, rgba: Int, w: Float): Int {
        var p = at
        p = edge(buf, p, x0, y0, z0, x1, y0, z0, wx, 0f, 0f, rgba, w)
        p = edge(buf, p, x1, y0, z0, x1, y0, z1, 0f, 0f, wz, rgba, w)
        p = edge(buf, p, x1, y0, z1, x0, y0, z1, -wx, 0f, 0f, rgba, w)
        p = edge(buf, p, x0, y0, z1, x0, y0, z0, 0f, 0f, -wz, rgba, w)
        p = edge(buf, p, x0, y1, z0, x1, y1, z0, wx, 0f, 0f, rgba, w)
        p = edge(buf, p, x1, y1, z0, x1, y1, z1, 0f, 0f, wz, rgba, w)
        p = edge(buf, p, x1, y1, z1, x0, y1, z1, -wx, 0f, 0f, rgba, w)
        p = edge(buf, p, x0, y1, z1, x0, y1, z0, 0f, 0f, -wz, rgba, w)
        p = edge(buf, p, x0, y0, z0, x0, y1, z0, 0f, wy, 0f, rgba, w)
        p = edge(buf, p, x1, y0, z0, x1, y1, z0, 0f, wy, 0f, rgba, w)
        p = edge(buf, p, x1, y0, z1, x1, y1, z1, 0f, wy, 0f, rgba, w)
        p = edge(buf, p, x0, y0, z1, x0, y1, z1, 0f, wy, 0f, rgba, w)
        return p
    }

    // = PrimitiveRenderer.renderSegment: normal = (b - a) rounded to float, clamped per component (trusted normals, see edge())
    private fun segment(
        buf: ByteBuffer, at: Int, ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double,
        dxd: Double, dyd: Double, dzd: Double, c1: Int, c2: Int, w: Float,
    ): Int {
        val nx = normalByte(dxd.toFloat()); val ny = normalByte(dyd.toFloat()); val nz = normalByte(dzd.toFloat())
        val p = lineVertex(buf, at, ax.toFloat(), ay.toFloat(), az.toFloat(), c1, nx, ny, nz, w)
        return lineVertex(buf, p, bx.toFloat(), by.toFloat(), bz.toFloat(), c2, nx, ny, nz, w)
    }

    private fun tracer(buf: ByteBuffer, at: Int, x: Float, y: Float, z: Float, rgba: Int, w: Float): Int {
        val p = lineVertex(buf, at, x, y, z, rgba, 127, 0, 0, -w)
        return lineVertex(buf, p, x, y, z, rgba, -127, 0, 0, -w)
    }

    private fun quadVertex(buf: ByteBuffer, p: Int, x: Float, y: Float, z: Float, rgba: Int): Int {
        buf.putFloat(p + Q_POS, x); buf.putFloat(p + Q_POS + 4, y); buf.putFloat(p + Q_POS + 8, z)
        buf.put(p + Q_COLOR, (rgba shr 16).toByte()); buf.put(p + Q_COLOR + 1, (rgba shr 8).toByte())
        buf.put(p + Q_COLOR + 2, rgba.toByte()); buf.put(p + Q_COLOR + 3, (rgba ushr 24).toByte())
        return p + QUAD_STRIDE
    }

    // = PrimitiveRenderer.addChainedFilledBoxVertices
    private fun filledBox(buf: ByteBuffer, at: Int, minX: Float, minY: Float, minZ: Float, maxX: Float, maxY: Float, maxZ: Float, c: Int): Int {
        var p = at
        p = quadVertex(buf, p, minX, minY, minZ, c); p = quadVertex(buf, p, minX, minY, maxZ, c); p = quadVertex(buf, p, minX, maxY, maxZ, c); p = quadVertex(buf, p, minX, maxY, minZ, c)
        p = quadVertex(buf, p, maxX, minY, maxZ, c); p = quadVertex(buf, p, maxX, minY, minZ, c); p = quadVertex(buf, p, maxX, maxY, minZ, c); p = quadVertex(buf, p, maxX, maxY, maxZ, c)
        p = quadVertex(buf, p, minX, minY, minZ, c); p = quadVertex(buf, p, minX, maxY, minZ, c); p = quadVertex(buf, p, maxX, maxY, minZ, c); p = quadVertex(buf, p, maxX, minY, minZ, c)
        p = quadVertex(buf, p, maxX, minY, maxZ, c); p = quadVertex(buf, p, maxX, maxY, maxZ, c); p = quadVertex(buf, p, minX, maxY, maxZ, c); p = quadVertex(buf, p, minX, minY, maxZ, c)
        p = quadVertex(buf, p, minX, minY, minZ, c); p = quadVertex(buf, p, maxX, minY, minZ, c); p = quadVertex(buf, p, maxX, minY, maxZ, c); p = quadVertex(buf, p, minX, minY, maxZ, c)
        p = quadVertex(buf, p, minX, maxY, maxZ, c); p = quadVertex(buf, p, maxX, maxY, maxZ, c); p = quadVertex(buf, p, maxX, maxY, minZ, c); p = quadVertex(buf, p, minX, maxY, minZ, c)
        return p
    }

    class Cubes(val lines: ByteBuffer, val lineVertices: Int, val quads: ByteBuffer, val quadVertices: Int)

    // Unit cube (0..1) meshes for instancing: same vertex order as the boxes above (white, width 1; the instance supplies both).
    fun unitCubes(): Cubes {
        val lines = ByteBuffer.allocateDirect(BOX_LINE_VERTICES * LINE_STRIDE).order(ByteOrder.nativeOrder())
        lineBox(lines, 0, 0f, 0f, 0f, 1f, 1f, 1f, 1f, 1f, 1f, -1, 1f)
        val quads = ByteBuffer.allocateDirect(BOX_QUAD_VERTICES * QUAD_STRIDE).order(ByteOrder.nativeOrder())
        filledBox(quads, 0, 0f, 0f, 0f, 1f, 1f, 1f, -1)
        return Cubes(lines, BOX_LINE_VERTICES, quads, BOX_QUAD_VERTICES)
    }
}

internal object OverlayMath {
    // integer origin = floor of the bounds' centre (clamped into int range); everything stays within half the layer's extent of it
    fun originOf(min: Double, max: Double): Int {
        val c = floor((min + max) * 0.5)
        return when {
            c.isNaN() -> 0
            c >= Int.MAX_VALUE -> Int.MAX_VALUE
            c <= Int.MIN_VALUE -> Int.MIN_VALUE
            else -> c.toInt()
        }
    }
}
