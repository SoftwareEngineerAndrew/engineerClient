package com.adm.utils.render

import com.adm.AdmMod.mc; import com.adm.events.RenderExtractEvent; import com.adm.utils.Color; import com.adm.utils.Color.Companion.multiplyAlphaRgba; import com.adm.utils.addVec; import com.adm.utils.center
import com.mojang.blaze3d.vertex.PoseStack; import com.mojang.blaze3d.vertex.VertexConsumer; import net.fabricmc.fabric.api.client.rendering.v1.SubmitRenderPhases
import net.minecraft.client.gui.Font; import net.minecraft.client.renderer.SubmitNodeCollector; import net.minecraft.client.renderer.blockentity.BeaconRenderer
import net.minecraft.client.renderer.feature.*; import net.minecraft.client.renderer.feature.submit.TranslucentSubmit; import net.minecraft.client.renderer.rendertype.RenderType; import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.core.BlockPos; import net.minecraft.locale.Language; import net.minecraft.network.chat.FormattedText; import net.minecraft.util.FormattedCharSequence; import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.phys.AABB; import net.minecraft.world.phys.Vec3; import org.joml.Matrix4f; import org.joml.Quaternionfc; import java.util.function.Function; import kotlin.math.*

fun interface MultiTypeRenderer { fun render(pose: PoseStack.Pose, buffers: Function<RenderType, VertexConsumer>) }

class NoDepthSubmit private constructor(val pose: PoseStack.Pose, val renderType: RenderType?, val renderer: SubmitNodeCollector.CustomGeometryRenderer?, val multiRenderer: MultiTypeRenderer?) : TranslucentSubmit {
    constructor(pose: PoseStack.Pose, renderType: RenderType, renderer: SubmitNodeCollector.CustomGeometryRenderer) : this(pose, renderType, renderer, null)
    constructor(pose: PoseStack.Pose, renderer: MultiTypeRenderer) : this(pose, null, null, renderer)
    override fun distanceToCameraSq() = Float.MAX_VALUE; override fun featureType() = NoDepthFeatureRenderer.TYPE
}
class NoDepthFeatureRenderer : RenderTypeFeatureRenderer<NoDepthSubmit>() {
    private val buffers = Function<RenderType, VertexConsumer> { getVertexBuilder(it) }
    override fun buildGroup(context: FeatureFrameContext, submits: List<NoDepthSubmit>) { for (s in submits) s.multiRenderer?.render(s.pose, buffers) ?: s.renderer!!.render(s.pose, getVertexBuilder(s.renderType!!)) }
    companion object { val TYPE: FeatureRendererType<NoDepthSubmit> = FeatureRendererType.create("core_no_depth") }
}

private fun Int.isFullyOpaque() = ((this ushr 24) and 0xFF) == 0xFF
private fun resolveLineRenderType(depth: Boolean, opaque: Boolean) = when { depth && opaque -> RenderTypes.LINES; depth -> CustomRenderType.LINES_TRANSLUCENT_DEPTH; opaque -> CustomRenderType.LINES_ESP; else -> CustomRenderType.LINES_TRANSLUCENT_ESP }
private fun resolveQuadRenderType(depth: Boolean, opaque: Boolean) = when { depth && opaque -> CustomRenderType.QUADS_OPAQUE; depth -> CustomRenderType.QUADS_TRANSLUCENT; opaque -> CustomRenderType.QUADS_ESP; else -> CustomRenderType.QUADS_TRANSLUCENT_ESP }
private fun RenderExtractEvent.submitGeometry(poseStack: PoseStack, renderType: RenderType, depth: Boolean, renderer: SubmitNodeCollector.CustomGeometryRenderer) {
    val c = context.submitNodeCollector(); if (depth) c.submitCustomGeometry(poseStack, renderType, renderer) else c.submitCustom(SubmitRenderPhases.SEE_THROUGH_NAME_TAGS, NoDepthSubmit(poseStack.last().copy(), renderType, renderer))
}
private fun RenderExtractEvent.cameraRelativePose(offset: Vec3 = Vec3.ZERO): PoseStack {
    val cam = mc.gameRenderer.mainCamera().position(); return context.poseStack().apply { pushPose(); translate(offset.x - cam.x, offset.y - cam.y, offset.z - cam.z) }
}

fun RenderExtractEvent.drawTracer(to: Vec3, color: Color, depth: Boolean, thickness: Float = 3f) {
    val cam = mc.gameRenderer.gameRenderState().levelRenderState.cameraRenderState; val dir = Vec3.directionFromRotation(cam.xRot, cam.yRot); val rgba = color.rgba; val pose = cameraRelativePose()
    submitGeometry(pose, resolveLineRenderType(depth, rgba.isFullyOpaque()), depth) { p, b -> PrimitiveRenderer.renderSegment(p, b, cam.pos.x + dir.x, cam.pos.y + dir.y, cam.pos.z + dir.z, to.x, to.y, to.z, rgba, rgba, thickness) }; pose.popPose()
}
fun RenderExtractEvent.drawLine(points: Collection<Vec3>, color: Color, depth: Boolean, thickness: Float = 3f) = drawLine(points, color.rgba, color.rgba, depth, thickness)
fun RenderExtractEvent.drawLine(points: Collection<Vec3>, color1: Color, color2: Color, depth: Boolean, thickness: Float = 3f) = drawLine(points, color1.rgba, color2.rgba, depth, thickness)
fun RenderExtractEvent.drawLine(points: Collection<Vec3>, rgba1: Int, rgba2: Int, depth: Boolean, thickness: Float = 3f) {
    if (points.size < 2) return; val coords = DoubleArray(points.size * 3); var n = 0; for (p in points) { coords[n++] = p.x; coords[n++] = p.y; coords[n++] = p.z }; val pose = cameraRelativePose()
    submitGeometry(pose, resolveLineRenderType(depth, rgba1.isFullyOpaque() && rgba2.isFullyOpaque()), depth) { p, b -> var i = 0; while (i + 3 < n) { PrimitiveRenderer.renderSegment(p, b, coords[i], coords[i + 1], coords[i + 2], coords[i + 3], coords[i + 4], coords[i + 5], rgba1, rgba2, thickness); i += 3 } }; pose.popPose()
}
fun RenderExtractEvent.drawSegments(coords: DoubleArray, count: Int, rgba: Int, depth: Boolean, thickness: Float = 3f) {
    if (count < 6) return; val pose = cameraRelativePose()
    submitGeometry(pose, resolveLineRenderType(depth, rgba.isFullyOpaque()), depth) { p, b -> var i = 0; while (i + 5 < count) { PrimitiveRenderer.renderSegment(p, b, coords[i], coords[i + 1], coords[i + 2], coords[i + 3], coords[i + 4], coords[i + 5], rgba, rgba, thickness); i += 6 } }; pose.popPose()
}

private var frameBoxes = BoxBatch(); private var frameBoxesBack = BoxBatch()
fun RenderExtractEvent.drawWireFrameBox(aabb: AABB, color: Color, thickness: Float = 3f, depth: Boolean = false) = frameBoxes.add(aabb, color.rgba, color.alphaFloat >= 0.999f, depth, thickness, true)
fun RenderExtractEvent.drawWireFrameBox(aabb: AABB, rgba: Int, thickness: Float = 3f, depth: Boolean = false) = frameBoxes.add(aabb, rgba, rgba.isFullyOpaque(), depth, thickness, true)
fun RenderExtractEvent.drawFilledBox(aabb: AABB, color: Color, depth: Boolean = false) = frameBoxes.add(aabb, color.rgba, color.alphaFloat >= 0.999f, depth, 0f, false)
fun RenderExtractEvent.drawFilledBox(aabb: AABB, rgba: Int, depth: Boolean = false) = frameBoxes.add(aabb, rgba, rgba.isFullyOpaque(), depth, 0f, false)
fun RenderExtractEvent.flushFrameBoxes() { val b = frameBoxes; if (b.size == 0) return; frameBoxes = frameBoxesBack; frameBoxesBack = b; frameBoxes.clear(); submitBoxes(b, copy = false) }
enum class BoxStyle { FILLED, OUTLINE, FILLED_OUTLINE }
fun RenderExtractEvent.drawStyledBox(aabb: AABB, color: Color, style: BoxStyle = BoxStyle.FILLED, depth: Boolean = true) = when (style) {
    BoxStyle.FILLED -> drawFilledBox(aabb, color, depth); BoxStyle.OUTLINE -> drawWireFrameBox(aabb, color, depth = depth)
    BoxStyle.FILLED_OUTLINE -> { drawFilledBox(aabb.inflate(0.00005), color.multiplyAlphaRgba(0.5f), depth); drawWireFrameBox(aabb, color, depth = depth) }
}

class BoxBatch {
    internal var size = 0; private set; internal var bounds = FloatArray(16 * 6); private set; internal var colors = IntArray(16); private set; internal var widths = FloatArray(16); private set; internal var kinds = ByteArray(16); private set
    fun clear() { size = 0 }
    fun filled(aabb: AABB, color: Color, depth: Boolean = false) = add(aabb, color.rgba, color.alphaFloat >= 0.999f, depth, 0f, false)
    fun filled(aabb: AABB, rgba: Int, depth: Boolean = false) = add(aabb, rgba, rgba.isFullyOpaque(), depth, 0f, false)
    fun outline(aabb: AABB, color: Color, thickness: Float = 3f, depth: Boolean = false) = add(aabb, color.rgba, color.alphaFloat >= 0.999f, depth, thickness, true)
    fun outline(aabb: AABB, rgba: Int, thickness: Float = 3f, depth: Boolean = false) = add(aabb, rgba, rgba.isFullyOpaque(), depth, thickness, true)
    internal fun add(aabb: AABB, rgba: Int, opaque: Boolean, depth: Boolean, thickness: Float, outline: Boolean) {
        if (size == colors.size) { val cap = size * 2; bounds = bounds.copyOf(cap * 6); colors = colors.copyOf(cap); widths = widths.copyOf(cap); kinds = kinds.copyOf(cap) }
        val o = size * 6; bounds[o] = aabb.minX.toFloat(); bounds[o + 1] = aabb.minY.toFloat(); bounds[o + 2] = aabb.minZ.toFloat(); bounds[o + 3] = aabb.maxX.toFloat(); bounds[o + 4] = aabb.maxY.toFloat(); bounds[o + 5] = aabb.maxZ.toFloat()
        colors[size] = rgba; widths[size] = thickness; kinds[size] = ((if (outline) 1 else 0) or (if (depth) 2 else 0) or (if (opaque) 4 else 0)).toByte(); size++
    }
    internal fun addAll(other: BoxBatch) {
        val addN = other.size; if (addN == 0) return; val needed = size + addN
        if (needed > colors.size) { var cap = colors.size; while (cap < needed) cap *= 2; bounds = bounds.copyOf(cap * 6); colors = colors.copyOf(cap); widths = widths.copyOf(cap); kinds = kinds.copyOf(cap) }
        System.arraycopy(other.bounds, 0, bounds, size * 6, addN * 6); System.arraycopy(other.colors, 0, colors, size, addN)
        System.arraycopy(other.widths, 0, widths, size, addN); System.arraycopy(other.kinds, 0, kinds, size, addN); size = needed
    }
    internal companion object {
        fun renderType(kind: Int) = if (kind and 1 != 0) resolveLineRenderType(kind and 2 != 0, kind and 4 != 0) else resolveQuadRenderType(kind and 2 != 0, kind and 4 != 0)
        fun render(pose: PoseStack.Pose, buffer: VertexConsumer, kind: Int, bounds: FloatArray, rgba: Int, width: Float, i: Int) {
            val o = i * 6; if (kind and 1 != 0) PrimitiveRenderer.renderLineBox(pose, buffer, bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5], rgba, width)
            else PrimitiveRenderer.addChainedFilledBoxVertices(pose, buffer, bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5], rgba)
        }
    }
}

fun RenderExtractEvent.drawBoxes(batch: BoxBatch) { if (batch.size == 0) return; if (batch !== frameBoxes) { frameBoxes.addAll(batch); return }; submitBoxes(batch, copy = true) }
private fun RenderExtractEvent.submitBoxes(batch: BoxBatch, copy: Boolean) {
    val n = batch.size; if (n == 0) return
    val bounds = if (copy) batch.bounds.copyOf(n * 6) else batch.bounds; val colors = if (copy) batch.colors.copyOf(n) else batch.colors; val widths = if (copy) batch.widths.copyOf(n) else batch.widths; val kinds = if (copy) batch.kinds.copyOf(n) else batch.kinds
    var depthKinds = 0; var anyNoDepth = false; for (i in 0 until n) { val k = kinds[i].toInt(); if (k and 2 != 0) depthKinds = depthKinds or (1 shl k) else anyNoDepth = true }
    val poseStack = cameraRelativePose(); val collector = context.submitNodeCollector()
    for (kind in 0 until 8) if (depthKinds and (1 shl kind) != 0) collector.submitCustomGeometry(poseStack, BoxBatch.renderType(kind)) { pose, buffer -> for (i in 0 until n) if (kinds[i].toInt() == kind) BoxBatch.render(pose, buffer, kind, bounds, colors[i], widths[i], i) }
    if (anyNoDepth) collector.submitCustom(SubmitRenderPhases.SEE_THROUGH_NAME_TAGS, NoDepthSubmit(poseStack.last().copy()) { pose, buffers -> for (i in 0 until n) { val k = kinds[i].toInt(); if (k and 2 == 0) BoxBatch.render(pose, buffers.apply(BoxBatch.renderType(k)), k, bounds, colors[i], widths[i], i) } })
    poseStack.popPose()
}

fun RenderExtractEvent.drawBeaconBeam(position: BlockPos, color: Color) {
    val camera = mc.gameRenderer.mainCamera().position(); val anim = (mc.level?.gameTime ?: 0L).mod(40L) + mc.deltaTracker.getGameTimeDeltaPartialTick(false)
    val scale = if (mc.player?.isScoping == true) 1f else max(1f, camera.subtract(Vec3.atCenterOf(position)).horizontalDistance().toFloat() / 96f); val pose = cameraRelativePose(Vec3.atLowerCornerOf(position))
    BeaconRenderer.submitBeaconBeam(pose, context.submitNodeCollector(), BeaconRenderer.BEAM_LOCATION, 1f, anim, 0, BeaconRenderer.MAX_RENDER_Y, color.rgba, BeaconRenderer.SOLID_BEAM_RADIUS * scale, BeaconRenderer.BEAM_GLOW_RADIUS * scale); pose.popPose()
}

private var visualOrders = HashMap<String, FormattedCharSequence>(); private var prevVisualOrders = HashMap<String, FormattedCharSequence>(); private var visualOrderLanguage: Language? = null
private fun visualOrder(text: String): FormattedCharSequence {
    val lang = Language.getInstance(); if (lang !== visualOrderLanguage) { visualOrders.clear(); prevVisualOrders.clear(); visualOrderLanguage = lang }
    visualOrders[text]?.let { return it }; val hit = prevVisualOrders[text]
    if (visualOrders.size >= 512) { prevVisualOrders.clear(); val tmp = prevVisualOrders; prevVisualOrders = visualOrders; visualOrders = tmp }
    return (hit ?: lang.getVisualOrder(FormattedText.of(text))).also { visualOrders[text] = it }
}

fun RenderExtractEvent.drawText(text: String, pos: Vec3, scale: Float, depth: Boolean) = drawText(visualOrder(text), pos, scale, depth)
internal fun textPose(pose: Matrix4f, offset: Vec3, rotation: Quaternionfc, scale: Float): Matrix4f = (scale * 0.025f).let { s -> pose.translate(offset.x.toFloat(), offset.y.toFloat(), offset.z.toFloat()).rotate(rotation).scale(s, -s, 1f) }
fun RenderExtractEvent.drawText(string: FormattedCharSequence, pos: Vec3, scale: Float, depth: Boolean) {
    val mode = if (depth) Font.DisplayMode.POLYGON_OFFSET else Font.DisplayMode.SEE_THROUGH; val cam = mc.gameRenderer.mainCamera()
    val pose = context.poseStack().apply { pushPose(); textPose(last().pose(), pos.subtract(cam.position()), cam.rotation(), scale) }
    context.submitNodeCollector().submitText(pose, -mc.font.width(string) / 2f, 0f, string, true, mode, LightCoordsUtil.FULL_BRIGHT, -1, 0, 0); pose.popPose()
}
fun RenderExtractEvent.drawCustomBeacon(title: String, position: BlockPos, color: Color, increase: Boolean = true, distance: Boolean = true) {
    val dist = mc.player?.blockPosition()?.distManhattan(position) ?: return; drawWireFrameBox(AABB(position), color, depth = false); drawBeaconBeam(position, color)
    drawText(if (distance) "$title §f(§3${dist}m§f)" else title, position.center.addVec(y = 1.7), if (increase) max(1f, dist * 0.05f) else 2f, false)
}

private class CircleTable(val cos: DoubleArray, val sin: DoubleArray)
private val circleTables = HashMap<Int, CircleTable>()
private fun circleTable(segments: Int) = circleTables.getOrPut(segments) { val step = 2.0 * Math.PI / segments; CircleTable(DoubleArray(segments + 1) { cos(it * step) }, DoubleArray(segments + 1) { sin(it * step) }) }
fun RenderExtractEvent.drawCylinder(center: Vec3, radius: Float, height: Float, color: Color, segments: Int = 32, thickness: Float = 5f, depth: Boolean = false) {
    val rgba = color.rgba; val table = circleTable(segments); val r = radius.toDouble(); val bottom = center.y; val top = bottom + height.toDouble(); val pose = cameraRelativePose()
    submitGeometry(pose, resolveLineRenderType(depth, rgba.isFullyOpaque()), depth) { p, b ->
        var x1 = center.x + (r * table.cos[0]).toFloat(); var z1 = center.z + (r * table.sin[0]).toFloat()
        for (i in 0 until segments) {
            val x2 = center.x + (r * table.cos[i + 1]).toFloat(); val z2 = center.z + (r * table.sin[i + 1]).toFloat()
            PrimitiveRenderer.renderSegment(p, b, x1, top, z1, x2, top, z2, rgba, rgba, thickness); PrimitiveRenderer.renderSegment(p, b, x1, bottom, z1, x2, bottom, z2, rgba, rgba, thickness)
            PrimitiveRenderer.renderSegment(p, b, x1, bottom, z1, x1, top, z1, rgba, rgba, thickness); x1 = x2; z1 = z2
        }
    }; pose.popPose()
}

object PrimitiveRenderer {
    fun renderLineBox(pose: PoseStack.Pose, buffer: VertexConsumer, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, rgba: Int, thickness: Float) {
        val r = (rgba shr 16) and 0xFF; val g = (rgba shr 8) and 0xFF; val b = rgba and 0xFF; val a = (rgba ushr 24) and 0xFF
        fun edge(ax: Float, ay: Float, az: Float, bx: Float, by: Float, bz: Float) { val dx = bx - ax; val dy = by - ay; val dz = bz - az; buffer.addVertex(pose, ax, ay, az).setColor(r, g, b, a).setNormal(pose, dx, dy, dz).setLineWidth(thickness); buffer.addVertex(pose, bx, by, bz).setColor(r, g, b, a).setNormal(pose, dx, dy, dz).setLineWidth(thickness) }
        edge(x0, y0, z0, x1, y0, z0); edge(x1, y0, z0, x1, y0, z1); edge(x1, y0, z1, x0, y0, z1); edge(x0, y0, z1, x0, y0, z0)
        edge(x0, y1, z0, x1, y1, z0); edge(x1, y1, z0, x1, y1, z1); edge(x1, y1, z1, x0, y1, z1); edge(x0, y1, z1, x0, y1, z0)
        edge(x0, y0, z0, x0, y1, z0); edge(x1, y0, z0, x1, y1, z0); edge(x1, y0, z1, x1, y1, z1); edge(x0, y0, z1, x0, y1, z1)
    }
    fun addChainedFilledBoxVertices(pose: PoseStack.Pose, buffer: VertexConsumer, x0: Float, y0: Float, z0: Float, x1: Float, y1: Float, z1: Float, rgba: Int) {
        val m = pose.pose(); val r = (rgba shr 16) and 0xFF; val g = (rgba shr 8) and 0xFF; val b = rgba and 0xFF; val a = (rgba ushr 24) and 0xFF
        fun v(x: Float, y: Float, z: Float) { buffer.addVertex(m, x, y, z).setColor(r, g, b, a) }
        v(x0, y0, z0); v(x0, y0, z1); v(x0, y1, z1); v(x0, y1, z0); v(x1, y0, z1); v(x1, y0, z0); v(x1, y1, z0); v(x1, y1, z1)
        v(x0, y0, z0); v(x0, y1, z0); v(x1, y1, z0); v(x1, y0, z0); v(x1, y0, z1); v(x1, y1, z1); v(x0, y1, z1); v(x0, y0, z1)
        v(x0, y0, z0); v(x1, y0, z0); v(x1, y0, z1); v(x0, y0, z1); v(x0, y1, z1); v(x1, y1, z1); v(x1, y1, z0); v(x0, y1, z0)
    }
    fun renderSegment(pose: PoseStack.Pose, buffer: VertexConsumer, ax: Double, ay: Double, az: Double, bx: Double, by: Double, bz: Double, startColor: Int, endColor: Int, thickness: Float) {
        val sx = ax.toFloat(); val sy = ay.toFloat(); val sz = az.toFloat(); val nx = (bx - ax).toFloat(); val ny = (by - ay).toFloat(); val nz = (bz - az).toFloat()
        buffer.addVertex(pose, sx, sy, sz).setColor(startColor).setNormal(pose, nx, ny, nz).setLineWidth(thickness); buffer.addVertex(pose, sx + nx, sy + ny, sz + nz).setColor(endColor).setNormal(pose, nx, ny, nz).setLineWidth(thickness)
    }
}
