package com.adm.utils.render

import com.adm.AdmMod.mc; import com.adm.utils.Color; import com.adm.utils.Color.Companion.alpha; import com.adm.utils.Color.Companion.blue; import com.adm.utils.Color.Companion.green; import com.adm.utils.Color.Companion.red; import com.adm.utils.Color.Companion.withAlpha; import com.adm.utils.Colors
import com.mojang.blaze3d.platform.Lighting; import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat; import com.mojang.blaze3d.vertex.PoseStack; import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.renderpearl.api.GpuFormat; import com.mojang.renderpearl.api.pipeline.*; import com.mojang.renderpearl.api.textures.FilterMode; import com.mojang.renderpearl.api.vertex.VertexFormat
import net.minecraft.client.gui.GuiGraphicsExtractor; import net.minecraft.client.gui.navigation.ScreenRectangle; import net.minecraft.client.gui.render.TextureSetup; import net.minecraft.client.gui.render.pip.PictureInPictureRenderer
import net.minecraft.client.renderer.RenderPipelines; import net.minecraft.client.renderer.SubmitNodeCollector; import net.minecraft.client.renderer.item.TrackingItemStackRenderState
import net.minecraft.client.renderer.oit.OitPipelineSet; import net.minecraft.client.renderer.rendertype.LayeringTransform; import net.minecraft.client.renderer.rendertype.RenderSetup; import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.state.gui.*; import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState; import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.resources.Identifier; import net.minecraft.util.FormattedCharSequence; import net.minecraft.util.LightCoordsUtil
import net.minecraft.world.item.ItemDisplayContext; import net.minecraft.world.item.ItemStack
import org.joml.Matrix3x2f; import org.joml.Matrix3x2fc; import org.joml.Vector2f; import java.util.*; import kotlin.math.*

object CustomRenderPipelines {
    private val NO_DEPTH = Optional.empty<DepthStencilState>(); private val DEPTH_WRITE = DepthStencilState(CompareOp.GREATER_THAN_OR_EQUAL, true); private val TRANSLUCENT = ColorTargetState(BlendFunction.TRANSLUCENT)
    private fun reg(snippet: RenderPipeline.Snippet, name: String, depth: Optional<DepthStencilState>, color: ColorTargetState? = null, cull: Boolean = true, extra: (RenderPipeline.Builder.() -> Unit)? = null) =
        RenderPipelines.register(RenderPipeline.builder(snippet).apply { withDepthStencilState(depth); if (color != null) withColorTargetState(color); if (!cull) withCull(false); extra?.invoke(this); withLocation("engineerclient/$name") }.build())
    private fun reg(snippet: RenderPipeline.Snippet, name: String, depth: DepthStencilState, color: ColorTargetState? = null, cull: Boolean = true, extra: (RenderPipeline.Builder.() -> Unit)? = null) = reg(snippet, name, Optional.of(depth), color, cull, extra)
    val LINES_TRANSLUCENT_DEPTH = reg(RenderPipelines.LINES_SNIPPET, "lines_translucent_depth", DEPTH_WRITE, TRANSLUCENT)
    val LINES_ESP = reg(RenderPipelines.LINES_SNIPPET, "lines_esp", NO_DEPTH, ColorTargetState.DEFAULT); val LINES_TRANSLUCENT_ESP = reg(RenderPipelines.LINES_SNIPPET, "lines_translucent_esp", NO_DEPTH, TRANSLUCENT)
    val QUADS_OPAQUE = reg(RenderPipelines.DEBUG_FILLED_SNIPPET, "quads_opaque", DEPTH_WRITE, cull = false); val QUADS_ESP = reg(RenderPipelines.DEBUG_FILLED_SNIPPET, "quads_esp", NO_DEPTH, cull = false)
    val QUADS_TRANSLUCENT = reg(RenderPipelines.DEBUG_FILLED_SNIPPET, "quads_translucent", DEPTH_WRITE, TRANSLUCENT, cull = false) { withVertexBinding(0, DefaultVertexFormat.POSITION_COLOR); withPrimitiveTopology(PrimitiveTopology.QUADS) }
    val QUADS_TRANSLUCENT_ESP = reg(RenderPipelines.DEBUG_FILLED_SNIPPET, "quads_translucent_esp", NO_DEPTH, TRANSLUCENT, cull = false)
    val OIT_LINES_ESP: OitPipelineSet = RenderPipelines.register(OitPipelineSet.builder("core_lines_esp", RenderPipeline.builder(RenderPipelines.OIT_LINES_SNIPPET)).withoutDepthTest().build())
    val OIT_QUADS_ESP: OitPipelineSet = RenderPipelines.register(OitPipelineSet.builder("core_quads_esp", RenderPipeline.builder(RenderPipelines.OIT_DEBUG_FILLED_SNIPPET)).withoutDepthTest().build())
    val PIPELINE_ROUND_RECT = roundRect("round_rect", RenderPipelines.GUI_SNIPPET); val PIPELINE_ROUND_RECT_TEXTURED = roundRect("round_rect_textured", RenderPipelines.GUI_TEXTURED_SNIPPET); val PIPELINE_ROUND_RECT_SHADOW = roundRect("round_rect_shadow", RenderPipelines.GUI_SNIPPET)
    private fun roundRect(name: String, snippet: RenderPipeline.Snippet) = RenderPipelines.register(RenderPipeline.builder(snippet).withLocation(Identifier.fromNamespaceAndPath("engineerclient", "pipeline/$name")).withFragmentShader(Identifier.fromNamespaceAndPath("engineerclient", "core/$name")).withVertexShader(Identifier.fromNamespaceAndPath("engineerclient", "core/round_rect")).withVertexBinding(0, RoundedRectRenderer.FORMAT).build())
}

object CustomRenderType {
    private fun rt(name: String, pipeline: RenderPipeline, oit: OitPipelineSet? = null, layered: Boolean = false, sort: Boolean = false) =
        RenderType.create(name, RenderSetup.builder(pipeline).apply { if (oit != null) setOitPipelines(oit); if (layered) setLayeringTransform(LayeringTransform.VIEW_OFFSET_Z_LAYERING); if (sort) sortOnUpload() }.createRenderSetup())
    val LINES_ESP = rt("lines-esp", CustomRenderPipelines.LINES_ESP, layered = true); val LINES_TRANSLUCENT_DEPTH = rt("lines-translucent-depth", CustomRenderPipelines.LINES_TRANSLUCENT_DEPTH, RenderPipelines.OIT_LINES_TRANSLUCENT, layered = true)
    val LINES_TRANSLUCENT_ESP = rt("lines-translucent-esp", CustomRenderPipelines.LINES_TRANSLUCENT_ESP, CustomRenderPipelines.OIT_LINES_ESP)
    val QUADS_OPAQUE = rt("quads-opaque", CustomRenderPipelines.QUADS_OPAQUE, RenderPipelines.OIT_DEBUG_FILLED_BOX, layered = true, sort = true); val QUADS_TRANSLUCENT = rt("quads-translucent", CustomRenderPipelines.QUADS_TRANSLUCENT, RenderPipelines.OIT_DEBUG_FILLED_BOX, layered = true, sort = true)
    val QUADS_ESP = rt("quads-esp", CustomRenderPipelines.QUADS_ESP, CustomRenderPipelines.OIT_QUADS_ESP, sort = true); val QUADS_TRANSLUCENT_ESP = rt("quads-translucent-esp", CustomRenderPipelines.QUADS_TRANSLUCENT_ESP, CustomRenderPipelines.OIT_QUADS_ESP, sort = true)
}

fun GuiGraphicsExtractor.text(text: String, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true) = text(mc.font, text, x, y, color.rgba, shadow)
fun GuiGraphicsExtractor.text(text: FormattedCharSequence, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true) = text(mc.font, text, x, y, color.rgba, shadow)
fun GuiGraphicsExtractor.textDim(text: String, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true) = (mc.font.width(text) to mc.font.lineHeight).also { text(text, x, y, color, shadow) }
fun GuiGraphicsExtractor.textDim(text: FormattedCharSequence, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true) = (mc.font.width(text) to mc.font.lineHeight).also { text(text, x, y, color, shadow) }
fun getStringWidth(text: String): Int = mc.font.width(text)
fun GuiGraphicsExtractor.hollowFill(x: Int, y: Int, width: Int, height: Int, thickness: Int, color: Color) {
    val c = color.rgba; fill(x, y, x + width, y + thickness, c); fill(x, y + height - thickness, x + width, y + height, c)
    fill(x, y + thickness, x + thickness, y + height - thickness, c); fill(x + width - thickness, y + thickness, x + width, y + height - thickness, c)
}
fun GuiGraphicsExtractor.drawLine(x1: Float, y1: Float, x2: Float, y2: Float, color: Color, lineWidth: Float = 1f) {
    val dx = x2 - x1; val dy = y2 - y1; pose().pushMatrix(); pose().translate(x1, y1); pose().mul(Matrix3x2f().identity().rotate(atan2(dy, dx))); pose().scale(1f, lineWidth)
    fill(0, -1, ceil(hypot(dx, dy)).toInt(), 1, color.rgba); pose().popMatrix()
}

class ItemStateRenderer : PictureInPictureRenderer<ItemStateRenderer.State>() {
    private var lastState: State? = null
    override fun renderToTexture(renderState: State, poseStack: PoseStack, collector: SubmitNodeCollector) {
        lastState = renderState; poseStack.scale(1f, -1f, -1f); val s = renderState.state.itemStackRenderState()
        mc.gameRenderer.lighting().setupFor(if (s.usesBlockLight()) Lighting.Entry.ITEMS_3D else Lighting.Entry.ITEMS_FLAT); s.submit(poseStack, collector, LightCoordsUtil.FULL_BRIGHT, OverlayTexture.NO_OVERLAY, 0)
    }
    override fun blitTexture(renderState: State, state: GuiRenderState) = state.addBlitToCurrentLayer(BlitRenderState(
        RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA, TextureSetup.singleTexture(textureView!!, RenderSystem.getSamplerCache().getRepeat(FilterMode.LINEAR)),
        renderState.pose(), renderState.x0(), renderState.y0(), renderState.x0() + 16, renderState.y0() + 16, 0f, 1f, 1f, 0f, -1, renderState.scissorArea(), null))
    override fun textureIsReadyToBlit(state: State) = lastState != null && lastState == state
    override fun getTranslateY(height: Int, windowScaleFactor: Int) = height / 2f; override fun getRenderStateClass() = State::class.java; override fun getTextureLabel() = "item_state"
    data class State(val state: GuiItemRenderState) : PictureInPictureRenderState {
        override fun scale() = maxOf(state.pose().m00(), state.pose().m11()) * 16f; override fun x0() = state.x(); override fun y0() = state.y()
        override fun x1() = state.x() + scale().toInt(); override fun y1() = state.y() + scale().toInt(); override fun scissorArea(): ScreenRectangle? = state.scissorArea()
        override fun bounds(): ScreenRectangle? = state.bounds(); override fun pose(): Matrix3x2f = state.pose()
        override fun equals(other: Any?) = this === other || (other is State && other.state.itemStackRenderState().modelIdentity == state.itemStackRenderState().modelIdentity && other.state.pose().m00() == state.pose().m00() && other.state.pose().m11() == state.pose().m11())
        override fun hashCode() = Objects.hash(state.itemStackRenderState().modelIdentity, state.pose().m00(), state.pose().m11())
    }
    companion object {
        fun GuiGraphicsExtractor.drawItemStack(item: ItemStack, x: Int, y: Int) {
            if (item.isEmpty) return; val tracking = TrackingItemStackRenderState()
            mc.itemModelResolver.updateForTopItem(tracking, item, ItemDisplayContext.GUI, mc.level, mc.player, 0)
            guiRenderState.addPicturesInPictureState(State(GuiItemRenderState(Matrix3x2f(pose()), tracking, x, y, scissorStack.peek())))
        }
    }
}

data class Corners(val topLeft: Float, val topRight: Float, val bottomRight: Float, val bottomLeft: Float) {
    constructor(radius: Float) : this(radius, radius, radius, radius)
    companion object { val NONE = Corners(0f); fun top(radius: Float) = Corners(radius, radius, 0f, 0f); fun bottom(radius: Float) = Corners(0f, 0f, radius, radius) }
}
enum class GradientDirection { LEFT_TO_RIGHT, TOP_TO_BOTTOM, TOP_LEFT_TO_BOTTOM_RIGHT, BOTTOM_LEFT_TO_TOP_RIGHT }

fun GuiGraphicsExtractor.roundedRect(x0: Int, y0: Int, x1: Int, y1: Int, color: Int, corners: Corners = Corners.NONE) = RoundedRectRenderer.submit(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), color, color, color, color, corners, 0f)
fun GuiGraphicsExtractor.roundedRect(x0: Int, y0: Int, x1: Int, y1: Int, color: Int, radius: Float) = roundedRect(x0, y0, x1, y1, color, Corners(radius))
fun GuiGraphicsExtractor.roundedRectClipped(x0: Int, y0: Int, x1: Int, y1: Int, clipX0: Int, clipY0: Int, clipX1: Int, clipY1: Int, color: Int, corners: Corners = Corners.NONE) = RoundedRectRenderer.submit(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), color, color, color, color, corners, 0f, clip = ScreenRectangle(clipX0, clipY0, clipX1 - clipX0, clipY1 - clipY0))
fun GuiGraphicsExtractor.roundedShadow(x0: Int, y0: Int, x1: Int, y1: Int, color: Int, blur: Float, corners: Corners = Corners.NONE) { if (blur > 0f) RoundedRectRenderer.submitShadow(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), color, corners, blur) }
fun GuiGraphicsExtractor.roundedOutline(x0: Int, y0: Int, x1: Int, y1: Int, color: Int, width: Float, corners: Corners = Corners.NONE) { if (width > 0f) RoundedRectRenderer.submit(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), color, color, color, color, corners, width) }
fun GuiGraphicsExtractor.roundedOutline(x0: Int, y0: Int, x1: Int, y1: Int, color: Int, width: Float, radius: Float) = roundedOutline(x0, y0, x1, y1, color, width, Corners(radius))
fun GuiGraphicsExtractor.roundedRectOutlined(x0: Int, y0: Int, x1: Int, y1: Int, fill: Int, outline: Int, width: Float = 1f, corners: Corners = Corners.NONE) { if (width <= 0f) return roundedRect(x0, y0, x1, y1, fill, corners); RoundedRectRenderer.submit(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), fill, fill, fill, fill, corners, -width); roundedOutline(x0, y0, x1, y1, outline, width, corners) }
fun GuiGraphicsExtractor.roundedRectOutlined(x0: Int, y0: Int, x1: Int, y1: Int, fill: Int, outline: Int, width: Float, radius: Float) = roundedRectOutlined(x0, y0, x1, y1, fill, outline, width, Corners(radius))
fun GuiGraphicsExtractor.circle(centerX: Int, centerY: Int, radius: Float, color: Int) = RoundedRectRenderer.submit(this, centerX - radius, centerY - radius, centerX + radius, centerY + radius, color, color, color, color, Corners(radius), 0f)
fun GuiGraphicsExtractor.roundedTexture(x0: Int, y0: Int, x1: Int, y1: Int, texture: Identifier, tint: Int = Colors.WHITE.rgba, corners: Corners = Corners.NONE) = RoundedRectRenderer.submit(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), tint, tint, tint, tint, corners, 0f, texture)
fun GuiGraphicsExtractor.roundedGradient(x0: Int, y0: Int, x1: Int, y1: Int, start: Int, end: Int, direction: GradientDirection = GradientDirection.LEFT_TO_RIGHT, corners: Corners = Corners.NONE) {
    val mid by lazy(LazyThreadSafetyMode.NONE) { (((start.alpha + end.alpha) / 2) shl 24) or (((start.red + end.red) / 2) shl 16) or (((start.green + end.green) / 2) shl 8) or ((start.blue + end.blue) / 2) }
    val tl = if (direction == GradientDirection.BOTTOM_LEFT_TO_TOP_RIGHT) mid else start; val tr = when (direction) { GradientDirection.LEFT_TO_RIGHT, GradientDirection.BOTTOM_LEFT_TO_TOP_RIGHT -> end; GradientDirection.TOP_TO_BOTTOM -> start; else -> mid }
    val br = if (direction == GradientDirection.BOTTOM_LEFT_TO_TOP_RIGHT) mid else end; val bl = when (direction) { GradientDirection.LEFT_TO_RIGHT, GradientDirection.BOTTOM_LEFT_TO_TOP_RIGHT -> start; GradientDirection.TOP_TO_BOTTOM -> end; else -> mid }
    RoundedRectRenderer.submit(this, x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat(), tl, tr, br, bl, corners, 0f)
}

object RoundedRectRenderer {
    private const val FULL_ROUND = 255; private const val MAX_RADIUS = (FULL_ROUND - 1) / 4f
    private val NO_TEXTURE: TextureSetup = TextureSetup.noTexture(); private val poseCache = arrayOfNulls<Matrix3x2f>(8); private var poseCacheNext = 0
    val FORMAT: VertexFormat = VertexFormat.builder(0).addAttribute(DefaultVertexFormat.POSITION_SEMANTIC_NAME, GpuFormat.RGB32_FLOAT).addAttribute(DefaultVertexFormat.COLOR_SEMANTIC_NAME, GpuFormat.RGBA8_UNORM).addAttribute(DefaultVertexFormat.UV0_SEMANTIC_NAME, GpuFormat.RG32_FLOAT).addAttribute(DefaultVertexFormat.UV1_SEMANTIC_NAME, GpuFormat.RG16_SINT).addAttribute(DefaultVertexFormat.UV2_SEMANTIC_NAME, GpuFormat.RG16_SINT).addAttribute(DefaultVertexFormat.LINE_WIDTH_SEMANTIC_NAME, GpuFormat.R32_FLOAT).build()

    fun submit(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, topLeftColor: Int, topRightColor: Int, bottomRightColor: Int, bottomLeftColor: Int, corners: Corners, outlineWidth: Float, texture: Identifier? = null, clip: ScreenRectangle? = null) =
        emit(context, x0, y0, x1, y1, topLeftColor, topRightColor, bottomRightColor, bottomLeftColor, corners, outlineWidth, 2f, if (texture != null) CustomRenderPipelines.PIPELINE_ROUND_RECT_TEXTURED else CustomRenderPipelines.PIPELINE_ROUND_RECT, if (texture == null) NO_TEXTURE else TextureSetup.singleTexture(mc.textureManager.getTexture(texture).textureView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.LINEAR)), clip)
    fun submitShadow(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, color: Int, corners: Corners, blur: Float) =
        emit(context, x0, y0, x1, y1, color, color, color, color, corners, blur, 2f + blur, CustomRenderPipelines.PIPELINE_ROUND_RECT_SHADOW, NO_TEXTURE, null)

    private fun emit(context: GuiGraphicsExtractor, x0: Float, y0: Float, x1: Float, y1: Float, tl: Int, tr: Int, br: Int, bl: Int, corners: Corners, edgeWidth: Float, padding: Float, pipeline: RenderPipeline, textureSetup: TextureSetup, clip: ScreenRectangle?) {
        if ((tl or tr or br or bl) and (0xFF shl 24) == 0) return
        val left = min(x0, x1); val top = min(y0, y1); val right = max(x0, x1); val bottom = max(y0, y1); val hw = (right - left) * 0.5f; val hh = (bottom - top) * 0.5f; if (hw <= 0f || hh <= 0f) return
        val full = min(hw, hh); val pose = snapshotPose(context.pose()); val scissor = context.scissorStack.peek()
        val qx0 = max(floor(left - padding).toInt(), clip?.left() ?: Int.MIN_VALUE); val qy0 = max(floor(top - padding).toInt(), clip?.top() ?: Int.MIN_VALUE)
        val qx1 = min(ceil(right + padding).toInt(), clip?.right() ?: Int.MAX_VALUE); val qy1 = min(ceil(bottom + padding).toInt(), clip?.bottom() ?: Int.MAX_VALUE); if (qx0 >= qx1 || qy0 >= qy1) return
        val quad = ScreenRectangle(qx0, qy0, qx1 - qx0, qy1 - qy0).transformOutward(pose)
        context.guiRenderState.addGuiElement(Element(pose, qx0.toFloat(), qy0.toFloat(), qx1.toFloat(), qy1.toFloat(), (left + right) * 0.5f, (top + bottom) * 0.5f, tl, tr, br, bl, fixedPoint(hw), fixedPoint(hh), packRadius(corners.topLeft, full) or (packRadius(corners.topRight, full) shl 8), packRadius(corners.bottomRight, full) or (packRadius(corners.bottomLeft, full) shl 8), edgeWidth, pipeline, textureSetup, scissor, if (scissor != null) scissor.intersection(quad) else quad))
    }

    private fun snapshotPose(current: Matrix3x2fc): Matrix3x2f { for (c in poseCache) if (c != null && c.equals(current, 0f)) return c; return Matrix3x2f(current).also { poseCache[poseCacheNext] = it; poseCacheNext = (poseCacheNext + 1) and 7 } }
    private fun fixedPoint(v: Float) = (v * 8f).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
    private fun packRadius(r: Float, full: Float) = if (r > MAX_RADIUS && r >= full) FULL_ROUND else (r.coerceIn(0f, MAX_RADIUS) * 4f).roundToInt().coerceIn(0, FULL_ROUND - 1)

    private class Element(private val pose: Matrix3x2fc, private val x0: Float, private val y0: Float, private val x1: Float, private val y1: Float, private val cx: Float, private val cy: Float, private val tl: Int, private val tr: Int, private val br: Int, private val bl: Int, private val hw: Int, private val hh: Int, private val rTop: Int, private val rBot: Int, private val edgeWidth: Float, private val pipeline: RenderPipeline, private val textureSetup: TextureSetup, private val scissorArea: ScreenRectangle?, private val bounds: ScreenRectangle?) : GuiElementRenderState {
        override fun pipeline() = pipeline; override fun textureSetup() = textureSetup; override fun scissorArea() = scissorArea; override fun bounds() = bounds
        override fun buildVertices(consumer: VertexConsumer) { v(consumer, x0, y0, tl); v(consumer, x0, y1, bl); v(consumer, x1, y1, br); v(consumer, x1, y0, tr) }
        private fun v(c: VertexConsumer, x: Float, y: Float, color: Int) { c.addVertexWith2DPose(pose, x, y).setColor(color).setUv(x - cx, y - cy).setUv1(hw, hh).setUv2(rTop, rBot).setLineWidth(edgeWidth) }
    }
}

fun GuiGraphicsExtractor.pushScissor(x0: Int, y0: Int, x1: Int, y1: Int) { scissorStack.push(ScreenRectangle(x0, y0, x1 - x0, y1 - y0).transformOutward(pose())) }
inline fun GuiGraphicsExtractor.scissored(x0: Int, y0: Int, x1: Int, y1: Int, block: () -> Unit) { pushScissor(x0, y0, x1, y1); try { block() } finally { disableScissor() } }
fun GuiGraphicsExtractor.pushPixelSnap(x: Int, y: Int, width: Int, height: Int): Boolean {
    val pose = pose(); if (pose.m01() != 0f || pose.m10() != 0f || pose.m00() <= 0f || pose.m11() <= 0f) return false
    val px = mc.window.guiScale.toFloat(); val devL = (pose.m00() * x + pose.m20()) * px; val devT = (pose.m11() * y + pose.m21()) * px
    val devW = pose.m00() * width * px; val devH = pose.m11() * height * px; if (devW < 1e-3f || devH < 1e-3f) return false
    val l = round(devL); val t = round(devT); val sx = (round(devL + devW).coerceAtLeast(l + 1f) - l) / devW; val sy = (round(devT + devH).coerceAtLeast(t + 1f) - t) / devH
    val dx = (l - devL) / (px * pose.m00()); val dy = (t - devT) / (px * pose.m11()); if (abs(dx) < 1e-4f && abs(dy) < 1e-4f && abs(sx - 1f) < 1e-4f && abs(sy - 1f) < 1e-4f) return false
    pose.pushMatrix(); pose.translate(x + dx, y + dy); pose.scale(sx, sy); pose.translate(-x.toFloat(), -y.toFloat()); return true
}
fun ScreenRectangle.transformOutward(pose: Matrix3x2fc): ScreenRectangle {
    val c = scratch; val l = left().toFloat(); val t = top().toFloat(); val r = right().toFloat(); val b = bottom().toFloat()
    pose.transformPosition(l, t, c); var minX = c.x; var maxX = c.x; var minY = c.y; var maxY = c.y
    fun expand(px: Float, py: Float) { pose.transformPosition(px, py, c); minX = min(minX, c.x); maxX = max(maxX, c.x); minY = min(minY, c.y); maxY = max(maxY, c.y) }
    expand(r, t); expand(r, b); expand(l, b); val left = floor(minX).toInt(); val top = floor(minY).toInt(); return ScreenRectangle(left, top, ceil(maxX).toInt() - left, ceil(maxY).toInt() - top)
}
private val scratch = Vector2f()
