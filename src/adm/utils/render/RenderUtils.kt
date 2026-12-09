package com.adm.utils.render

import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.addVec
import com.adm.utils.center
import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases
import net.minecraft.client.gui.Font
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.blockentity.BeaconRenderer
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos
import net.minecraft.locale.Language
import net.minecraft.network.chat.FormattedText
import net.minecraft.util.FormattedCharSequence
import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Quaternionfc
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

private fun Int.isFullyOpaque(): Boolean = ((this ushr 24) and 0xFF) == 0xFF

private fun resolveLineRenderType(depth: Boolean, fullyOpaque: Boolean) = when {
    depth && fullyOpaque -> RenderTypes.LINES
    depth -> CustomRenderType.LINES_TRANSLUCENT_DEPTH
    fullyOpaque -> CustomRenderType.LINES_ESP
    else -> CustomRenderType.LINES_TRANSLUCENT_ESP
}

private fun resolveQuadRenderType(depth: Boolean, fullyOpaque: Boolean) = when {
    depth && fullyOpaque -> CustomRenderType.QUADS_OPAQUE
    depth -> CustomRenderType.QUADS_TRANSLUCENT
    fullyOpaque -> CustomRenderType.QUADS_ESP
    else -> CustomRenderType.QUADS_TRANSLUCENT_ESP
}

private fun RenderExtractEvent.submitGeometry(poseStack: PoseStack, renderType: RenderType, depth: Boolean, renderer: SubmitNodeCollector.CustomGeometryRenderer) {
    val collector = context.submitNodeCollector()
    if (depth) return collector.submitCustomGeometry(poseStack, renderType, renderer)
    collector.submitCustom(SubmitRenderPhases.SEE_THROUGH_NAME_TAGS, NoDepthSubmit(poseStack.last().copy(), renderType, renderer))
}

private fun RenderExtractEvent.cameraRelativePose(offset: Vec3 = Vec3.ZERO): PoseStack {
    val camera = mc.gameRenderer.mainCamera().position()
    val poseStack = context.poseStack()
    poseStack.pushPose()
    poseStack.translate(offset.x - camera.x, offset.y - camera.y, offset.z - camera.z)
    return poseStack
}

fun RenderExtractEvent.drawTracer(to: Vec3, color: Color, depth: Boolean, thickness: Float = 3f) {
    val cam = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState
    drawLine(listOf(cam.pos.add(Vec3.directionFromRotation(cam.xRot, cam.yRot)), to), color, depth, thickness)
}

fun RenderExtractEvent.drawLine(points: Collection<Vec3>, color: Color, depth: Boolean, thickness: Float = 3f) {
    drawLine(points, color.rgba, color.rgba, depth, thickness)
}

fun RenderExtractEvent.drawLine(points: Collection<Vec3>, color1: Color, color2: Color, depth: Boolean, thickness: Float = 3f) {
    drawLine(points, color1.rgba, color2.rgba, depth, thickness)
}

fun RenderExtractEvent.drawLine(points: Collection<Vec3>, rgba1: Int, rgba2: Int, depth: Boolean, thickness: Float = 3f) {
    if (points.size < 2) return

    val renderType = resolveLineRenderType(depth, rgba1.isFullyOpaque() && rgba2.isFullyOpaque())
    val coords = DoubleArray(points.size * 3)
    var n = 0
    for (p in points) { coords[n++] = p.x; coords[n++] = p.y; coords[n++] = p.z }

    val poseStack = cameraRelativePose()
    submitGeometry(poseStack, renderType, depth) { pose, buffer ->
        var i = 0
        while (i + 3 < n) {
            PrimitiveRenderer.renderSegment(
                pose, buffer,
                coords[i], coords[i + 1], coords[i + 2], coords[i + 3], coords[i + 4], coords[i + 5],
                rgba1, rgba2, thickness
            )
            i += 3
        }
    }
    poseStack.popPose()
}

// coords: x1 y1 z1 x2 y2 z2 per segment; count = doubles used.
fun RenderExtractEvent.drawSegments(coords: DoubleArray, count: Int, rgba: Int, depth: Boolean, thickness: Float = 3f) {
    if (count < 6) return
    val poseStack = cameraRelativePose()
    submitGeometry(poseStack, resolveLineRenderType(depth, rgba.isFullyOpaque()), depth) { pose, buffer ->
        var i = 0
        while (i + 5 < count) {
            PrimitiveRenderer.renderSegment(pose, buffer, coords[i], coords[i + 1], coords[i + 2], coords[i + 3], coords[i + 4], coords[i + 5], rgba, rgba, thickness)
            i += 6
        }
    }
    poseStack.popPose()
}

fun RenderExtractEvent.drawWireFrameBox(aabb: AABB, color: Color, thickness: Float = 3f, depth: Boolean = false) {
    wireFrameBox(aabb, color.rgba, color.alphaFloat >= 0.999f, thickness, depth)
}

fun RenderExtractEvent.drawWireFrameBox(aabb: AABB, rgba: Int, thickness: Float = 3f, depth: Boolean = false) {
    wireFrameBox(aabb, rgba, rgba.isFullyOpaque(), thickness, depth)
}

// drawFilledBox/drawWireFrameBox/drawStyledBox enqueue here; EventDispatcher flushes after all RenderExtractEvent handlers.
// Two batches alternate per frame (FrameBoxPool): the flushed one is submitted as-is (its arrays are read when the frame
// renders, after extract), the other is filled next frame. Was: 4 array copies per frame so the batch could be cleared.
private val frameBoxPair = arrayOf(BoxBatch(), BoxBatch())
private var frameBoxIdx = 0
private val frameBoxes: BoxBatch get() = frameBoxPair[frameBoxIdx]

object FrameBoxPool {
    // A/B: off = copy the batch's arrays per frame (old path).
    @JvmField @Volatile var enabled = true
    // stats
    @JvmField var frames = 0L
    @JvmField var boxes = 0L
    // submitted geometry ran after its batch was refilled (would have drawn a later frame's boxes): skipped, counted
    @JvmField var lateExec = 0L
    @JvmField var copiedFrames = 0L
    // MageBeam-style segment scratch
    @JvmField var segmentFrames = 0L
    @JvmField var segmentLate = 0L
}

@Suppress("UnusedReceiverParameter")
private fun RenderExtractEvent.wireFrameBox(aabb: AABB, rgba: Int, opaque: Boolean, thickness: Float, depth: Boolean) =
    frameBoxes.add(aabb, rgba, opaque, depth, thickness, true)

fun RenderExtractEvent.flushFrameBoxes() {
    val fb = frameBoxes
    if (fb.size == 0) return
    drawBoxes(fb)
    if (FrameBoxPool.enabled) {
        frameBoxIdx = frameBoxIdx xor 1
        frameBoxes.clear()
    } else fb.clear()
}

// Gradient segments (x1 y1 z1 x2 y2 z2 each, count doubles) copied into a double-buffered scratch, one submit for all:
// the caller may change coords right after. Lambda checks the scratch generation (late run = skipped, counted).
private val segScratch = arrayOf(DoubleArray(96), DoubleArray(96))
private val segGen = IntArray(2)
private var segIdx = 0

fun RenderExtractEvent.drawSegmentsGradient(coords: DoubleArray, count: Int, rgba1: Int, rgba2: Int, depth: Boolean, thickness: Float = 3f) {
    if (count < 6) return
    val slot = segIdx
    segIdx = segIdx xor 1
    if (segScratch[slot].size < count) segScratch[slot] = DoubleArray(count * 2)
    val buf = segScratch[slot]
    System.arraycopy(coords, 0, buf, 0, count)
    val gen = ++segGen[slot]
    FrameBoxPool.segmentFrames++
    val poseStack = cameraRelativePose()
    submitGeometry(poseStack, resolveLineRenderType(depth, rgba1.isFullyOpaque() && rgba2.isFullyOpaque()), depth) { pose, buffer ->
        if (segGen[slot] != gen) FrameBoxPool.segmentLate++
        else {
            var i = 0
            while (i + 5 < count) {
                PrimitiveRenderer.renderSegment(pose, buffer, buf[i], buf[i + 1], buf[i + 2], buf[i + 3], buf[i + 4], buf[i + 5], rgba1, rgba2, thickness)
                i += 6
            }
        }
    }
    poseStack.popPose()
}

fun RenderExtractEvent.drawFilledBox(aabb: AABB, color: Color, depth: Boolean = false) {
    filledBox(aabb, color.rgba, color.alphaFloat >= 0.999f, depth)
}

fun RenderExtractEvent.drawFilledBox(aabb: AABB, rgba: Int, depth: Boolean = false) {
    filledBox(aabb, rgba, rgba.isFullyOpaque(), depth)
}

@Suppress("UnusedReceiverParameter")
private fun RenderExtractEvent.filledBox(aabb: AABB, rgba: Int, opaque: Boolean, depth: Boolean) =
    frameBoxes.add(aabb, rgba, opaque, depth, 0f, false)

enum class BoxStyle { FILLED, OUTLINE, FILLED_OUTLINE }

fun RenderExtractEvent.drawStyledBox(
    aabb: AABB,
    color: Color,
    style: BoxStyle = BoxStyle.FILLED,
    depth: Boolean = true
) {
    when (style) {
        BoxStyle.FILLED -> drawFilledBox(aabb, color, depth = depth)
        BoxStyle.OUTLINE -> drawWireFrameBox(aabb, color, depth = depth)
        BoxStyle.FILLED_OUTLINE -> {
            drawFilledBox(aabb.inflate(0.00005), color.multiplyAlphaRgba(0.5f), depth = depth)
            drawWireFrameBox(aabb, color, depth = depth)
        }
    }
}

/**
 * World overlay primitives (boxes, outlines, segments, camera tracers) as plain arrays: one submit per render type per frame
 * on the old path (drawBoxes), or the source of a retained GPU layer (com.engineerclient.render.overlay.OverlayLayer: tessellated
 * once per content change) / per-frame instances (OverlayDynamic). Bounds are doubles: the retained path re-bases them on an
 * integer origin (no float world coordinates); the old path converts to float exactly where it always did.
 * Item i: bounds[6i..6i+5] = min xyz, max xyz (segment: a xyz, b xyz; tracer: target xyz in the first 3).
 */
class BoxBatch {
    internal var size = 0
        private set
    internal var bounds = DoubleArray(16 * 6)
        private set
    internal var colors = IntArray(16)
        private set
    // segments: end colour (gradient); everything else = colors[i]
    internal var colors2 = IntArray(16)
        private set
    internal var widths = FloatArray(16)
        private set
    internal var kinds = ByteArray(16)
        private set

    // bumped on clear: geometry submitted from this batch checks it still holds the same frame's boxes
    internal var gen = 0
        private set

    val count: Int get() = size

    fun clear() { size = 0; gen++ }

    private fun ensure(needed: Int) {
        if (needed <= colors.size) return
        var cap = colors.size
        while (cap < needed) cap *= 2
        bounds = bounds.copyOf(cap * 6); colors = colors.copyOf(cap); colors2 = colors2.copyOf(cap); widths = widths.copyOf(cap); kinds = kinds.copyOf(cap)
    }

    internal fun put(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double, rgba: Int, rgba2: Int, width: Float, kind: Int) {
        ensure(size + 1)
        val o = size * 6
        bounds[o] = x0; bounds[o + 1] = y0; bounds[o + 2] = z0
        bounds[o + 3] = x1; bounds[o + 4] = y1; bounds[o + 5] = z1
        colors[size] = rgba
        colors2[size] = rgba2
        widths[size] = width
        kinds[size] = kind.toByte()
        size++
    }

    // Without an AABB (no allocation): bounds as doubles.
    fun filled(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double, rgba: Int, depth: Boolean = false) =
        addRaw(minX, minY, minZ, maxX, maxY, maxZ, rgba, rgba.isFullyOpaque(), depth, 0f, false)
    fun outline(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double, rgba: Int, thickness: Float = 3f, depth: Boolean = false) =
        addRaw(minX, minY, minZ, maxX, maxY, maxZ, rgba, rgba.isFullyOpaque(), depth, thickness, true)

    internal fun addRaw(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double, rgba: Int, opaque: Boolean, depth: Boolean, thickness: Float, outline: Boolean) =
        put(minX, minY, minZ, maxX, maxY, maxZ, rgba, rgba, thickness, kindOf(outline, depth, opaque))

    fun filled(aabb: AABB, color: Color, depth: Boolean = false) = add(aabb, color.rgba, color.alphaFloat >= 0.999f, depth, 0f, false)
    fun filled(aabb: AABB, rgba: Int, depth: Boolean = false) = add(aabb, rgba, rgba.isFullyOpaque(), depth, 0f, false)
    fun outline(aabb: AABB, color: Color, thickness: Float = 3f, depth: Boolean = false) = add(aabb, color.rgba, color.alphaFloat >= 0.999f, depth, thickness, true)
    fun outline(aabb: AABB, rgba: Int, thickness: Float = 3f, depth: Boolean = false) = add(aabb, rgba, rgba.isFullyOpaque(), depth, thickness, true)

    // = RenderExtractEvent.drawStyledBox
    // = styled(AABB(..)) without the AABBs (inflate(0.00005) done by hand: positive, so no min/max swap)
    fun styled(minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double, color: Color, style: BoxStyle, depth: Boolean) {
        val opaque = color.alphaFloat >= 0.999f
        if (style == BoxStyle.FILLED) put(minX, minY, minZ, maxX, maxY, maxZ, color.rgba, color.rgba, 0f, kindOf(false, depth, opaque))
        if (style == BoxStyle.FILLED_OUTLINE) {
            val half = color.multiplyAlphaRgba(0.5f)
            val d = 0.00005
            put(minX - d, minY - d, minZ - d, maxX + d, maxY + d, maxZ + d, half, half, 0f, kindOf(false, depth, half.isFullyOpaque()))
        }
        if (style != BoxStyle.FILLED) put(minX, minY, minZ, maxX, maxY, maxZ, color.rgba, color.rgba, 3f, kindOf(true, depth, opaque))
    }

    fun styled(aabb: AABB, color: Color, style: BoxStyle, depth: Boolean) {
        when (style) {
            BoxStyle.FILLED -> filled(aabb, color, depth)
            BoxStyle.OUTLINE -> outline(aabb, color, depth = depth)
            BoxStyle.FILLED_OUTLINE -> {
                filled(aabb.inflate(0.00005), color.multiplyAlphaRgba(0.5f), depth)
                outline(aabb, color, depth = depth)
            }
        }
    }

    internal fun add(aabb: AABB, rgba: Int, opaque: Boolean, depth: Boolean, thickness: Float, outline: Boolean) =
        put(aabb.minX, aabb.minY, aabb.minZ, aabb.maxX, aabb.maxY, aabb.maxZ, rgba, rgba, thickness, kindOf(outline, depth, opaque))

    // = RenderExtractEvent.drawLine / drawSegments: one segment a -> b, colour rgba1 at a, rgba2 at b
    fun segment(ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double, rgba1: Int, rgba2: Int, thickness: Float = 3f, depth: Boolean = false) =
        put(ax, ay, az, bx, by, bz, rgba1, rgba2, thickness, KIND_SEGMENT or kindOf(true, depth, rgba1.isFullyOpaque() && rgba2.isFullyOpaque()))

    fun segment(a: Vec3, b: Vec3, rgba: Int, thickness: Float = 3f, depth: Boolean = false) =
        segment(a.x, a.y, a.z, b.x, b.y, b.z, rgba, rgba, thickness, depth)

    // = RenderExtractEvent.drawTracer: from 1 block ahead of the camera to the target (camera end resolved at draw time)
    fun tracer(x: Double, y: Double, z: Double, rgba: Int, thickness: Float = 3f, depth: Boolean = false) =
        put(x, y, z, x, y, z, rgba, rgba, thickness, KIND_TRACER or kindOf(true, depth, rgba.isFullyOpaque()))

    internal fun addAll(other: BoxBatch, tint: Int = -1) {
        val addN = other.size
        if (addN == 0) return
        val needed = size + addN
        ensure(needed)
        System.arraycopy(other.bounds, 0, bounds, size * 6, addN * 6)
        System.arraycopy(other.colors, 0, colors, size, addN)
        System.arraycopy(other.colors2, 0, colors2, size, addN)
        System.arraycopy(other.widths, 0, widths, size, addN)
        System.arraycopy(other.kinds, 0, kinds, size, addN)
        if (tint != -1) for (i in size until needed) applyTint(i, tint)
        size = needed
    }

    internal fun addItem(other: BoxBatch, i: Int) {
        val o = i * 6
        val b = other.bounds
        put(b[o], b[o + 1], b[o + 2], b[o + 3], b[o + 4], b[o + 5], other.colors[i], other.colors2[i], other.widths[i], other.kinds[i].toInt())
    }

    // old path of a tinted retained layer: colours multiplied like the shader's ColorModulator; render type re-picked from the result
    private fun applyTint(i: Int, tint: Int) {
        colors[i] = tintArgb(colors[i], tint)
        colors2[i] = tintArgb(colors2[i], tint)
        val k = kinds[i].toInt()
        val opaque = colors[i].isFullyOpaque() && (k and KIND_SEGMENT == 0 || colors2[i].isFullyOpaque())
        kinds[i] = ((k and KIND_OPAQUE.inv()) or (if (opaque) KIND_OPAQUE else 0)).toByte()
    }

    // order-sensitive 64-bit hash of everything drawn (retained layers' shadow verify; zero alloc)
    fun contentHash(): Long {
        var h = -0x61c8864680b583ebL xor size.toLong()
        for (i in 0 until size * 6) h = mix(h, bounds[i].toRawBits())
        for (i in 0 until size) {
            h = mix(h, (colors[i].toLong() shl 32) or (colors2[i].toLong() and 0xFFFFFFFFL))
            h = mix(h, (widths[i].toRawBits().toLong() shl 8) or (kinds[i].toLong() and 0xFF))
        }
        return h
    }

    // bit v set = some item uses render variant v (kind and VARIANT_MASK)
    fun variantMask(): Int {
        var m = 0
        for (i in 0 until size) m = m or (1 shl (kinds[i].toInt() and VARIANT_MASK))
        return m
    }

    internal companion object {
        const val KIND_OUTLINE = 1
        const val KIND_DEPTH = 2
        const val KIND_OPAQUE = 4
        const val KIND_SEGMENT = 8
        const val KIND_TRACER = 16
        // low 3 bits = render variant (line?, depth?, opaque?) = OverlayGpuBatchManager.V_LINE/V_DEPTH/V_OPAQUE
        const val VARIANT_MASK = 7

        fun kindOf(line: Boolean, depth: Boolean, opaque: Boolean): Int =
            (if (line) KIND_OUTLINE else 0) or (if (depth) KIND_DEPTH else 0) or (if (opaque) KIND_OPAQUE else 0)

        fun renderType(kind: Int): RenderType {
            val depth = kind and KIND_DEPTH != 0
            val opaque = kind and KIND_OPAQUE != 0
            return if (kind and KIND_OUTLINE != 0) resolveLineRenderType(depth, opaque) else resolveQuadRenderType(depth, opaque)
        }

        fun mix(h: Long, v: Long): Long {
            val x = (h xor v) * -0x40a7b892e31b1a47L
            return x xor (x ushr 31)
        }

        // ARGB * ARGB per channel, rounded like a unorm8 multiply
        fun tintArgb(c: Int, tint: Int): Int {
            if (tint == -1) return c
            fun ch(s: Int) = ((((c ushr s) and 0xFF) * ((tint ushr s) and 0xFF) + 127) / 255) shl s
            return ch(24) or ch(16) or ch(8) or ch(0)
        }

        // tx/ty/tz: tracer start (world), only read for KIND_TRACER
        fun render(pose: PoseStack.Pose, buffer: VertexConsumer, kind: Int, bounds: DoubleArray, rgba: Int, rgba2: Int, width: Float, i: Int, tx: Double, ty: Double, tz: Double) {
            val o = i * 6
            when {
                kind and KIND_TRACER != 0 -> PrimitiveRenderer.renderSegment(pose, buffer, tx, ty, tz, bounds[o], bounds[o + 1], bounds[o + 2], rgba, rgba, width)
                kind and KIND_SEGMENT != 0 -> PrimitiveRenderer.renderSegment(
                    pose, buffer, bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5], rgba, rgba2, width
                )
                kind and KIND_OUTLINE != 0 -> PrimitiveRenderer.renderLineBox(
                    pose, buffer, bounds[o].toFloat(), bounds[o + 1].toFloat(), bounds[o + 2].toFloat(), bounds[o + 3].toFloat(), bounds[o + 4].toFloat(), bounds[o + 5].toFloat(), rgba, width
                )
                else -> PrimitiveRenderer.addChainedFilledBoxVertices(
                    pose, buffer, bounds[o].toFloat(), bounds[o + 1].toFloat(), bounds[o + 2].toFloat(), bounds[o + 3].toFloat(), bounds[o + 4].toFloat(), bounds[o + 5].toFloat(), rgba
                )
            }
        }
    }
}

// Old (per-frame CPU) path. Same vertex order as per-item drawing; batch reusable right after. tint: see BoxBatch.applyTint.
fun RenderExtractEvent.drawBoxes(batch: BoxBatch, tint: Int = -1) {
    val n = batch.size
    if (n == 0) return
    if (batch !== frameBoxes) {
        frameBoxes.addAll(batch, tint)
        return
    }
    val pooled = FrameBoxPool.enabled
    FrameBoxPool.frames++
    FrameBoxPool.boxes += n
    if (!pooled) FrameBoxPool.copiedFrames++
    // pooled: this batch isn't written again until the frame after next (flushFrameBoxes alternates); gen guards a late run
    val bounds = if (pooled) batch.bounds else batch.bounds.copyOf(n * 6)
    val colors = if (pooled) batch.colors else batch.colors.copyOf(n)
    val colors2 = if (pooled) batch.colors2 else batch.colors2.copyOf(n)
    val widths = if (pooled) batch.widths else batch.widths.copyOf(n)
    val kinds = if (pooled) batch.kinds else batch.kinds.copyOf(n)
    val gen = batch.gen
    val owner = if (pooled) batch else null

    var depthVariants = 0
    var anyNoDepth = false
    var anyTracer = false
    for (i in 0 until n) {
        val k = kinds[i].toInt()
        if (k and BoxBatch.KIND_TRACER != 0) anyTracer = true
        if (k and BoxBatch.KIND_DEPTH != 0) depthVariants = depthVariants or (1 shl (k and BoxBatch.VARIANT_MASK)) else anyNoDepth = true
    }
    // = drawTracer's start: camera + look direction, this frame's camera
    var tx = 0.0; var ty = 0.0; var tz = 0.0
    if (anyTracer) {
        val cam = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState
        val dir = Vec3.directionFromRotation(cam.xRot, cam.yRot)
        tx = cam.pos.x + dir.x; ty = cam.pos.y + dir.y; tz = cam.pos.z + dir.z
    }

    val poseStack = cameraRelativePose()
    val collector = context.submitNodeCollector()
    for (variant in 0 until 8) {
        if (depthVariants and (1 shl variant) == 0) continue
        collector.submitCustomGeometry(poseStack, BoxBatch.renderType(variant)) { pose, buffer ->
            if (owner != null && owner.gen != gen) FrameBoxPool.lateExec++
            else for (i in 0 until n) {
                val k = kinds[i].toInt()
                if (k and BoxBatch.KIND_DEPTH != 0 && k and BoxBatch.VARIANT_MASK == variant) BoxBatch.render(pose, buffer, k, bounds, colors[i], colors2[i], widths[i], i, tx, ty, tz)
            }
        }
    }
    if (anyNoDepth) collector.submitCustom(SubmitRenderPhases.SEE_THROUGH_NAME_TAGS, NoDepthSubmit(poseStack.last().copy()) { pose, buffers ->
        if (owner != null && owner.gen != gen) FrameBoxPool.lateExec++
        else for (i in 0 until n) {
            val k = kinds[i].toInt()
            if (k and BoxBatch.KIND_DEPTH == 0) BoxBatch.render(pose, buffers.apply(BoxBatch.renderType(k)), k, bounds, colors[i], colors2[i], widths[i], i, tx, ty, tz)
        }
    })
    poseStack.popPose()
}

fun RenderExtractEvent.drawBeaconBeam(position: BlockPos, color: Color) {
    val camera = mc.gameRenderer.mainCamera().position()
    val animationTime = (mc.level?.gameTime ?: 0L).mod(40L) +  mc.deltaTracker.getGameTimeDeltaPartialTick(false)
    val scale = if (mc.player?.isScoping == true) 1f else max(1f, camera.subtract(Vec3.atCenterOf(position)).horizontalDistance().toFloat() / 96f)

    val poseStack = cameraRelativePose(Vec3.atLowerCornerOf(position))
    BeaconRenderer.submitBeaconBeam(
        poseStack, context.submitNodeCollector(), BeaconRenderer.BEAM_LOCATION, 1f,
        animationTime, 0, BeaconRenderer.MAX_RENDER_Y, color.rgba,
        BeaconRenderer.SOLID_BEAM_RADIUS * scale, BeaconRenderer.BEAM_GLOW_RADIUS * scale
    )
    poseStack.popPose()
}

private val visualOrders = HashMap<String, FormattedCharSequence>()
private var visualOrderLanguage: Language? = null

object VisualOrderCache {
    // Cap (not derived from data; TickEngine setting + overlay): changing texts (timers, distances) would grow it unbounded.
    @JvmField @Volatile var cap = 512
    @JvmField var clears = 0L
    @JvmField var misses = 0L
    @JvmField var lookups = 0L
    val size: Int get() = visualOrders.size
}

private fun visualOrder(text: String): FormattedCharSequence {
    val language = Language.getInstance()
    VisualOrderCache.lookups++
    // Cap: changing texts (timers, distances) would grow cache unbounded.
    if (language !== visualOrderLanguage || visualOrders.size >= VisualOrderCache.cap) {
        if (visualOrders.isNotEmpty()) VisualOrderCache.clears++
        visualOrders.clear()
        visualOrderLanguage = language
    }
    visualOrders[text]?.let { return it }
    VisualOrderCache.misses++
    return visualOrders.getOrPut(text) { language.getVisualOrder(FormattedText.of(text)) }
}

fun RenderExtractEvent.drawText(text: String, pos: Vec3, scale: Float, depth: Boolean) =
    drawText(visualOrder(text), pos, scale, depth)

internal fun textPose(pose: Matrix4f, offset: Vec3, rotation: Quaternionfc, scale: Float): Matrix4f {
    val s = scale * 0.025f
    // z unscaled: font puts glyphs 0.03 before shadow; scaled down that's below depth precision -> z-fight.
    return pose.translate(offset.x.toFloat(), offset.y.toFloat(), offset.z.toFloat()).rotate(rotation).scale(s, -s, 1f)
}

fun RenderExtractEvent.drawText(string: FormattedCharSequence, pos: Vec3, scale: Float, depth: Boolean) {
    val displayMode = if (depth) Font.DisplayMode.POLYGON_OFFSET else Font.DisplayMode.SEE_THROUGH
    val x = -mc.font.width(string).toFloat() / 2f
    val camera = mc.gameRenderer.mainCamera()
    val cameraPos = camera.position()

    val poseStack = context.poseStack()
    poseStack.pushPose()
    textPose(poseStack.last().pose(), pos.subtract(cameraPos), camera.rotation(), scale)

    context.submitNodeCollector().submitText(poseStack, x, 0f, string, true, displayMode, LightCoordsUtil.FULL_BRIGHT, -1, 0, 0)
    poseStack.popPose()
}

fun RenderExtractEvent.drawCustomBeacon(title: String, position: BlockPos, color: Color, increase: Boolean = true, distance: Boolean = true) {
    val dist = mc.player?.blockPosition()?.distManhattan(position) ?: return

    drawWireFrameBox(AABB(position), color, depth = false)
    drawBeaconBeam(position, color)
    drawText(
        (if (distance) ("$title §f(§3${dist}m§f)") else title),
        position.center.addVec(y = 1.7),
        if (increase) max(1f, dist * 0.05f) else 2f,
        false
    )
}

fun RenderExtractEvent.drawCylinder(
    center: Vec3,
    radius: Float,
    height: Float,
    color: Color,
    segments: Int = 32,
    thickness: Float = 5f,
    depth: Boolean = false
) {
    val rgba = color.rgba
    val renderType = resolveLineRenderType(depth, rgba.isFullyOpaque())
    val angleStep = 2.0 * Math.PI / segments
    val cx = center.x
    val cy = center.y
    val cz = center.z
    val top = cy + height.toDouble()
    val bottom = cy + 0.0

    val poseStack = cameraRelativePose()
    submitGeometry(poseStack, renderType, depth) { pose, buffer ->
        var x1 = cx + (radius * cos(0 * angleStep)).toFloat().toDouble()
        var z1 = cz + (radius * sin(0 * angleStep)).toFloat().toDouble()
        for (i in 0 until segments) {
            val angle2 = (i + 1) * angleStep
            val x2 = cx + (radius * cos(angle2)).toFloat().toDouble()
            val z2 = cz + (radius * sin(angle2)).toFloat().toDouble()

            PrimitiveRenderer.renderSegment(pose, buffer, x1, top, z1, x2, top, z2, rgba, rgba, thickness)
            PrimitiveRenderer.renderSegment(pose, buffer, x1, bottom, z1, x2, bottom, z2, rgba, rgba, thickness)
            PrimitiveRenderer.renderSegment(pose, buffer, x1, bottom, z1, x1, top, z1, rgba, rgba, thickness)
            x1 = x2
            z1 = z2
        }
    }
    poseStack.popPose()
}

object PrimitiveRenderer {

    fun renderLineBox(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        x0: Float, y0: Float, z0: Float,
        x1: Float, y1: Float, z1: Float,
        rgba: Int,
        thickness: Float
    ) {
        val r = (rgba shr 16) and 0xFF
        val g = (rgba shr 8) and 0xFF
        val b = rgba and 0xFF
        val a = (rgba ushr 24) and 0xFF

        fun edge(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float) {
            val dx = bx - ax
            val dy = by - ay
            val dz = bz - az
            buffer.addVertex(pose, ax, ay, az).setColor(r, g, b, a).setNormal(pose, dx, dy, dz).setLineWidth(thickness)
            buffer.addVertex(pose, bx, by, bz).setColor(r, g, b, a).setNormal(pose, dx, dy, dz).setLineWidth(thickness)
        }

        edge(x0, y0, z0, x1, y0, z0)
        edge(x1, y0, z0, x1, y0, z1)
        edge(x1, y0, z1, x0, y0, z1)
        edge(x0, y0, z1, x0, y0, z0)
        edge(x0, y1, z0, x1, y1, z0)
        edge(x1, y1, z0, x1, y1, z1)
        edge(x1, y1, z1, x0, y1, z1)
        edge(x0, y1, z1, x0, y1, z0)
        edge(x0, y0, z0, x0, y1, z0)
        edge(x1, y0, z0, x1, y1, z0)
        edge(x1, y0, z1, x1, y1, z1)
        edge(x0, y0, z1, x0, y1, z1)
    }

    fun addChainedFilledBoxVertices(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        minX: Float, minY: Float, minZ: Float,
        maxX: Float, maxY: Float, maxZ: Float,
        rgba: Int
    ) {
        val matrix = pose.pose()
        val r = (rgba shr 16) and 0xFF
        val g = (rgba shr 8) and 0xFF
        val b = rgba and 0xFF
        val a = (rgba ushr 24) and 0xFF

        fun vertex(x: Float, y: Float, z: Float) {
            buffer.addVertex(matrix, x, y, z).setColor(r, g, b, a)
        }

        vertex(minX, minY, minZ)
        vertex(minX, minY, maxZ)
        vertex(minX, maxY, maxZ)
        vertex(minX, maxY, minZ)

        vertex(maxX, minY, maxZ)
        vertex(maxX, minY, minZ)
        vertex(maxX, maxY, minZ)
        vertex(maxX, maxY, maxZ)

        vertex(minX, minY, minZ)
        vertex(minX, maxY, minZ)
        vertex(maxX, maxY, minZ)
        vertex(maxX, minY, minZ)

        vertex(maxX, minY, maxZ)
        vertex(maxX, maxY, maxZ)
        vertex(minX, maxY, maxZ)
        vertex(minX, minY, maxZ)

        vertex(minX, minY, minZ)
        vertex(maxX, minY, minZ)
        vertex(maxX, minY, maxZ)
        vertex(minX, minY, maxZ)

        vertex(minX, maxY, maxZ)
        vertex(maxX, maxY, maxZ)
        vertex(maxX, maxY, minZ)
        vertex(minX, maxY, minZ)
    }

    fun renderSegment(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        ax: Double, ay: Double, az: Double,
        bx: Double, by: Double, bz: Double,
        startColor: Int,
        endColor: Int,
        thickness: Float
    ) = segment(pose, buffer, ax.toFloat(), ay.toFloat(), az.toFloat(), (bx - ax).toFloat(), (by - ay).toFloat(), (bz - az).toFloat(), startColor, endColor, thickness)

    private fun segment(
        pose: PoseStack.Pose,
        buffer: VertexConsumer,
        sx: Float, sy: Float, sz: Float,
        nx: Float, ny: Float, nz: Float,
        startColor: Int,
        endColor: Int,
        thickness: Float
    ) {
        buffer.addVertex(pose, sx, sy, sz)
            .setColor(startColor)
            .setNormal(pose, nx, ny, nz)
            .setLineWidth(thickness)

        buffer.addVertex(pose, sx + nx, sy + ny, sz + nz)
            .setColor(endColor)
            .setNormal(pose, nx, ny, nz)
            .setLineWidth(thickness)
    }
}
