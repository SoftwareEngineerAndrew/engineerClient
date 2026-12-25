package adm.ec.utils.render

import adm.ec.AdmMod
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.kit.WorldRender
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.renderpearl.api.pipeline.RenderPipeline
import net.minecraft.client.gui.Font
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.SubmitNodeCollector
import net.minecraft.client.renderer.rendertype.RenderType
import net.minecraft.client.renderer.rendertype.RenderTypes
import net.minecraft.network.chat.Component
import net.minecraft.util.FormattedCharSequence
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import java.util.concurrent.ConcurrentHashMap

enum class BoxStyle {
    FILLED,
    OUTLINE,
    FILLED_OUTLINE,
}

data class Corners(
    val topLeft: Float,
    val topRight: Float = topLeft,
    val bottomRight: Float = topLeft,
    val bottomLeft: Float = topLeft,
)

// MC 26.3 world-space box batcher backed by adm.kit.WorldRender.Context and compatible with retained overlay engine.
class BoxBatch {
    var count: Int = 0
        private set
    var kinds: ByteArray = ByteArray(16)
        private set
    var bounds: DoubleArray = DoubleArray(16 * 6)
        private set
    var colors: IntArray = IntArray(16)
        private set
    var colors2: IntArray = IntArray(16)
        private set
    var widths: FloatArray = FloatArray(16)
        private set

    private fun ensureCap(needed: Int) {
        if (needed <= kinds.size) return
        val next = maxOf(needed, kinds.size * 2)
        kinds = kinds.copyOf(next)
        bounds = bounds.copyOf(next * 6)
        colors = colors.copyOf(next)
        colors2 = colors2.copyOf(next)
        widths = widths.copyOf(next)
    }

    fun clear() {
        count = 0
    }

    fun reset() {
        count = 0
    }

    val isEmpty: Boolean get() = count == 0

    fun addItem(
        kind: Int,
        x0: Double, y0: Double, z0: Double,
        x1: Double, y1: Double, z1: Double,
        rgba: Int,
        lineWidth: Float = 2f,
        rgba2: Int = rgba,
    ) {
        val i = count
        ensureCap(i + 1)
        kinds[i] = kind.toByte()
        val o = i * 6
        bounds[o] = x0
        bounds[o + 1] = y0
        bounds[o + 2] = z0
        bounds[o + 3] = x1
        bounds[o + 4] = y1
        bounds[o + 5] = z1
        colors[i] = rgba
        colors2[i] = rgba2
        widths[i] = lineWidth
        count = i + 1
    }

    fun addItem(other: BoxBatch, index: Int) {
        val o = index * 6
        addItem(
            other.kinds[index].toInt(),
            other.bounds[o], other.bounds[o + 1], other.bounds[o + 2],
            other.bounds[o + 3], other.bounds[o + 4], other.bounds[o + 5],
            other.colors[index],
            other.widths[index],
            other.colors2[index],
        )
    }

    fun outline(
        x0: Double, y0: Double, z0: Double,
        x1: Double, y1: Double, z1: Double,
        rgba: Int,
        lineWidth: Float = 2f,
        depth: Boolean = true,
    ) {
        if ((rgba ushr 24) == 0) return
        val opaque = if ((rgba ushr 24) == 255) V_OPAQUE else 0
        val v = V_LINE or (if (depth) V_DEPTH else 0) or opaque
        addItem(KIND_OUTLINE or v, x0, y0, z0, x1, y1, z1, rgba, lineWidth)
    }

    fun segment(
        x0: Double, y0: Double, z0: Double,
        x1: Double, y1: Double, z1: Double,
        rgba: Int,
        rgba2: Int = rgba,
        lineWidth: Float = 2f,
        depth: Boolean = true,
    ) {
        if ((rgba ushr 24) == 0 && (rgba2 ushr 24) == 0) return
        val opaque = if ((rgba ushr 24) == 255 && (rgba2 ushr 24) == 255) V_OPAQUE else 0
        val v = V_LINE or (if (depth) V_DEPTH else 0) or opaque
        addItem(KIND_SEGMENT or v, x0, y0, z0, x1, y1, z1, rgba, lineWidth, rgba2)
    }

    fun tracer(
        x: Double, y: Double, z: Double,
        rgba: Int,
        lineWidth: Float = 2f,
        depth: Boolean = false,
    ) {
        if ((rgba ushr 24) == 0) return
        val opaque = if ((rgba ushr 24) == 255) V_OPAQUE else 0
        val v = V_LINE or (if (depth) V_DEPTH else 0) or opaque
        addItem(KIND_TRACER or v, x, y, z, x, y, z, rgba, lineWidth)
    }

    fun addAll(other: BoxBatch) {
        val n = other.count
        if (n == 0) return
        ensureCap(count + n)
        System.arraycopy(other.kinds, 0, kinds, count, n)
        System.arraycopy(other.bounds, 0, bounds, count * 6, n * 6)
        System.arraycopy(other.colors, 0, colors, count, n)
        System.arraycopy(other.colors2, 0, colors2, count, n)
        System.arraycopy(other.widths, 0, widths, count, n)
        count += n
    }

    fun filled(box: AABB, color: Color, depth: Boolean = true) {
        if (color.isTransparent) return
        val opaque = if (color.isOpaque) V_OPAQUE else 0
        val v = (if (depth) V_DEPTH else 0) or opaque
        addItem(v, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, 1f)
    }

    fun outline(box: AABB, color: Color, lineWidth: Float = 2f, depth: Boolean = true) {
        if (color.isTransparent) return
        val opaque = if (color.isOpaque) V_OPAQUE else 0
        val v = V_LINE or (if (depth) V_DEPTH else 0) or opaque
        addItem(KIND_OUTLINE or v, box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, lineWidth)
    }

    fun segment(start: Vec3, end: Vec3, startColor: Color, endColor: Color = startColor, lineWidth: Float = 2f, depth: Boolean = true) {
        if (startColor.isTransparent && endColor.isTransparent) return
        val opaque = if (startColor.isOpaque && endColor.isOpaque) V_OPAQUE else 0
        val v = V_LINE or (if (depth) V_DEPTH else 0) or opaque
        addItem(KIND_SEGMENT or v, start.x, start.y, start.z, end.x, end.y, end.z, startColor.rgba, lineWidth, endColor.rgba)
    }

    fun tracer(target: Vec3, color: Color, lineWidth: Float = 2f, depth: Boolean = false) {
        if (color.isTransparent) return
        val opaque = if (color.isOpaque) V_OPAQUE else 0
        val v = V_LINE or (if (depth) V_DEPTH else 0) or opaque
        addItem(KIND_TRACER or v, target.x, target.y, target.z, target.x, target.y, target.z, color.rgba, lineWidth)
    }

    fun add(box: AABB, color: Color, style: BoxStyle, lineWidth: Float = 2f, depth: Boolean = true) {
        when (style) {
            BoxStyle.FILLED -> filled(box, color, depth)
            BoxStyle.OUTLINE -> outline(box, color, lineWidth, depth)
            BoxStyle.FILLED_OUTLINE -> {
                filled(box, color.withAlpha((color.alphaFloat * 0.45f).coerceIn(0f, 1f)), depth)
                outline(box, color, lineWidth, depth)
            }
        }
    }

    fun styled(box: AABB, color: Color, style: BoxStyle = BoxStyle.FILLED_OUTLINE, depth: Boolean = true, lineWidth: Float = 2f) {
        add(box, color, style, lineWidth, depth)
    }

    fun cylinder(center: Vec3, radius: Double, height: Double, color: Color, segments: Int = 24, depth: Boolean = true) {
        val box = AABB(center.x - radius, center.y, center.z - radius, center.x + radius, center.y + height, center.z + radius)
        outline(box, color, 1.5f, depth)
    }

    fun filled(box: AABB, color: Color, depth: Boolean, tint: Float) = filled(box, color, depth)

    fun variantMask(): Int {
        var mask = 0
        for (i in 0 until count) {
            mask = mask or (1 shl (kinds[i].toInt() and VARIANT_MASK))
        }
        return mask
    }

    fun contentHash(): Long {
        var h = 0x9E3779B97F4A7C15UL.toLong()
        h = (h xor count.toLong()) * 0xBF58476D1CE4E5B9UL.toLong()
        for (i in 0 until count) {
            h = (h xor kinds[i].toLong()) * 0x94D049BB133111EBUL.toLong()
            h = (h xor colors[i].toLong()) * 0xBF58476D1CE4E5B9UL.toLong()
            h = (h xor colors2[i].toLong()) * 0x94D049BB133111EBUL.toLong()
            h = (h xor java.lang.Float.floatToRawIntBits(widths[i]).toLong()) * 0xBF58476D1CE4E5B9UL.toLong()
            val o = i * 6
            for (j in 0 until 6) {
                h = (h xor java.lang.Double.doubleToRawLongBits(bounds[o + j])) * 0x94D049BB133111EBUL.toLong()
            }
        }
        return h xor (h ushr 32)
    }

    fun draw(ctx: WorldRender.Context, tint: Int = -1) {
        for (i in 0 until count) {
            val k = kinds[i].toInt()
            val o = i * 6
            val depth = (k and V_DEPTH) != 0
            val argb = colors[i]
            if (k and KIND_SEGMENT != 0) {
                ctx.line(bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5], argb, widths[i], depth)
            } else if (k and KIND_TRACER != 0) {
                val cam = ctx.cam
                val forward = org.joml.Vector3f(0f, 0f, -1f).rotate(ctx.state.cameraRenderState.orientation)
                ctx.line(
                    cam.x + forward.x * 0.5,
                    cam.y + forward.y * 0.5,
                    cam.z + forward.z * 0.5,
                    bounds[o], bounds[o + 1], bounds[o + 2],
                    argb, widths[i], depth,
                )
            } else if (k and KIND_OUTLINE != 0) {
                ctx.outlineBox(bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5], argb, widths[i], depth)
            } else {
                ctx.filledBox(bounds[o], bounds[o + 1], bounds[o + 2], bounds[o + 3], bounds[o + 4], bounds[o + 5], argb, depth)
            }
        }
    }

    companion object {
        const val V_LINE = 1
        const val V_DEPTH = 2
        const val V_OPAQUE = 4
        const val VARIANT_MASK = 7
        const val KIND_OUTLINE = 8
        const val KIND_SEGMENT = 16
        const val KIND_TRACER = 32

        fun renderType(variant: Int): RenderType = when (variant) {
            0 -> CustomRenderType.QUADS_TRANSLUCENT_ESP
            1 -> CustomRenderType.LINES_TRANSLUCENT_ESP
            2 -> CustomRenderType.QUADS_TRANSLUCENT
            3 -> CustomRenderType.LINES_TRANSLUCENT_DEPTH
            4 -> CustomRenderType.QUADS_ESP
            5 -> CustomRenderType.LINES_ESP
            6 -> CustomRenderType.QUADS_OPAQUE
            7 -> CustomRenderType.LINES_VANILLA
            else -> CustomRenderType.QUADS_TRANSLUCENT
        }
    }
}

object CustomRenderPipelines {
    fun quadsTranslucentEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
    fun linesTranslucentEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
    fun quadsTranslucentBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
    fun linesTranslucentDepthBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
    fun quadsEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
    fun linesEspBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
    fun quadsOpaqueBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.DEBUG_FILLED_SNIPPET)
    fun linesVanillaBuilder(): RenderPipeline.Builder = RenderPipeline.builder(RenderPipelines.LINES_SNIPPET)
}

object CustomRenderType {
    val LINES_ESP: RenderType get() = RenderTypes.lines()
    val LINES_TRANSLUCENT_DEPTH: RenderType get() = RenderTypes.lines()
    val LINES_TRANSLUCENT_ESP: RenderType get() = RenderTypes.lines()
    val LINES_VANILLA: RenderType get() = RenderTypes.lines()
    val QUADS_OPAQUE: RenderType get() = RenderTypes.debugFilledBox()
    val QUADS_TRANSLUCENT: RenderType get() = RenderTypes.debugFilledBox()
    val QUADS_ESP: RenderType get() = RenderTypes.debugFilledBox()
    val QUADS_TRANSLUCENT_ESP: RenderType get() = RenderTypes.debugFilledBox()
}

object PrimitiveRenderer

object NoDepthSubmits {
    @JvmField var pooled: Boolean = true
    @JvmField var obtained: Long = 0L
    @JvmField var created: Long = 0L
    @JvmField var drawn: Long = 0L
    @JvmField var unconsumedSkips: Long = 0L
    @JvmField var growths: Long = 0L
    @JvmField var poolSize: Int = 0
    @JvmField var peakFrameUse: Int = 0
    @JvmField var tripStaleBuild: Long = 0L
    @JvmField var tripPoolExceedsPeak: Long = 0L

    fun beginFrame() {}
}

object FrameBoxPool {
    private val pool = ArrayList<BoxBatch>()
    private var cursor = 0

    @Volatile var enabled: Boolean = true
    @Volatile var frames: Long = 0L
    @Volatile var boxes: Long = 0L
    @Volatile var copiedFrames: Long = 0L
    @Volatile var lateExec: Long = 0L

    fun beginFrame() {
        for (i in 0 until cursor) pool[i].clear()
        cursor = 0
        frames++
    }

    fun acquire(): BoxBatch {
        if (cursor < pool.size) return pool[cursor++]
        return BoxBatch().also {
            pool += it
            cursor++
        }
    }
}

object VisualOrderCache {
    private val cache = ConcurrentHashMap<String, FormattedCharSequence>()

    @Volatile var cap: Int = 512
    @Volatile var clears: Long = 0L
    @Volatile var misses: Long = 0L

    val size: Int get() = cache.size

    fun get(text: String, maxSize: Int = cap): FormattedCharSequence {
        cache[text]?.let { return it }
        misses++
        if (cache.size >= maxSize) {
            cache.clear()
            clears++
        }
        val seq = Component.literal(text).visualOrderText
        cache[text] = seq
        return seq
    }

    fun clear() {
        cache.clear()
        clears++
    }
}

// Active world render context set during RenderExtractEvent dispatch.
object WorldDrawState {
    var active: WorldRender.Context? = null
}

fun drawText(text: String, pos: Vec3, scale: Float = 1f, depth: Boolean = true, distance: Double = 0.0) {
    val ctx = WorldDrawState.active ?: return
    ctx.label(pos.x, pos.y, pos.z, text)
}

fun drawBeaconBeam(pos: net.minecraft.core.BlockPos, color: Color, depth: Boolean = false, height: Double = 100.0) {
    drawCustomBeacon("", Vec3(pos.x + 0.5, pos.y.toDouble(), pos.z + 0.5), color, depth, height)
}

fun renderBoundingBox(box: AABB, color: Color, style: BoxStyle = BoxStyle.FILLED_OUTLINE, lineWidth: Float = 2f, depth: Boolean = true) {
    val ctx = WorldDrawState.active ?: return
    when (style) {
        BoxStyle.FILLED -> ctx.filledBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, depth)
        BoxStyle.OUTLINE -> ctx.outlineBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, lineWidth, depth)
        BoxStyle.FILLED_OUTLINE -> {
            val fill = color.withAlpha((color.alphaFloat * 0.4f).coerceIn(0f, 1f))
            ctx.filledBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, fill.rgba, depth)
            ctx.outlineBox(box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, color.rgba, lineWidth, depth)
        }
    }
}

fun drawBoxes(batch: BoxBatch, tint: Int = -1) {
    val ctx = WorldDrawState.active ?: return
    batch.draw(ctx, tint)
}

fun drawCustomBeacon(label: String, pos: Vec3, color: Color, depth: Boolean = false, height: Double = 100.0) {
    val ctx = WorldDrawState.active ?: return
    val x = pos.x
    val y = pos.y
    val z = pos.z
    ctx.filledBox(x - 0.2, y, z - 0.2, x + 0.2, y + height, z + 0.2, color.withAlpha(0.35f).rgba, depth)
    if (label.isNotEmpty()) ctx.label(x, y + 1.5, z, label)
}

// --- 2D MC 26.3 GuiGraphicsExtractor helpers ---

fun GuiGraphicsExtractor.text(text: String, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true) {
    val font = AdmMod.mc.font
    this.text(font, text, x, y, color.rgba, shadow)
}

fun GuiGraphicsExtractor.text(text: String, x: Float, y: Float, color: Color = Colors.WHITE, shadow: Boolean = true) {
    this.text(AdmMod.mc.font, text, x.toInt(), y.toInt(), color.rgba, shadow)
}

fun GuiGraphicsExtractor.textDim(text: String, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true): Pair<Int, Int> {
    val font = AdmMod.mc.font
    val w = font.width(text)
    if (text.isNotEmpty()) {
        this.text(font, text, x, y, color.rgba, shadow)
    }
    return w to font.lineHeight
}

fun textDim(text: String, x: Int, y: Int, color: Color = Colors.WHITE, shadow: Boolean = true): Pair<Int, Int> {
    val font = runCatching { AdmMod.mc.font }.getOrNull() ?: return (text.length * 6) to 9
    return font.width(text) to font.lineHeight
}

fun GuiGraphicsExtractor.roundedRect(x1: Int, y1: Int, x2: Int, y2: Int, color: Int, radius: Float = 0f) {
    if (x2 <= x1 || y2 <= y1 || (color ushr 24) == 0) return
    this.fill(x1, y1, x2, y2, color)
}

fun GuiGraphicsExtractor.roundedRect(x1: Int, y1: Int, x2: Int, y2: Int, color: Int, corners: Corners) {
    if (x2 <= x1 || y2 <= y1 || (color ushr 24) == 0) return
    this.fill(x1, y1, x2, y2, color)
}

fun GuiGraphicsExtractor.roundedRectOutlined(
    x1: Int, y1: Int, x2: Int, y2: Int,
    fillColor: Int, borderColor: Int, borderWidth: Float = 1f, corners: Corners = Corners(0f),
) {
    if (x2 <= x1 || y2 <= y1) return
    if ((fillColor ushr 24) != 0) this.fill(x1, y1, x2, y2, fillColor)
    roundedOutline(x1, y1, x2, y2, borderColor, borderWidth, corners)
}

fun GuiGraphicsExtractor.roundedRectOutlined(
    x1: Int, y1: Int, x2: Int, y2: Int,
    fillColor: Int, borderColor: Int, borderWidth: Float, radius: Float,
) {
    roundedRectOutlined(x1, y1, x2, y2, fillColor, borderColor, borderWidth, Corners(radius))
}

fun GuiGraphicsExtractor.roundedOutline(
    x1: Int, y1: Int, x2: Int, y2: Int,
    color: Int, width: Float = 1f, corners: Corners = Corners(0f),
) {
    if (x2 <= x1 || y2 <= y1 || (color ushr 24) == 0) return
    val t = maxOf(1, width.toInt())
    this.fill(x1, y1, x2, y1 + t, color)
    this.fill(x1, y2 - t, x2, y2, color)
    this.fill(x1, y1 + t, x1 + t, y2 - t, color)
    this.fill(x2 - t, y1 + t, x2, y2 - t, color)
}

fun GuiGraphicsExtractor.roundedOutline(
    x1: Int, y1: Int, x2: Int, y2: Int,
    color: Int, width: Float, radius: Float,
) {
    roundedOutline(x1, y1, x2, y2, color, width, Corners(radius))
}

fun GuiGraphicsExtractor.roundedShadow(x1: Int, y1: Int, x2: Int, y2: Int, color: Int, radius: Float = 0f, spread: Float = 2f) {
    val s = maxOf(1, spread.toInt())
    this.fill(x1 - s, y1 - s, x2 + s, y2 + s, color)
}

fun GuiGraphicsExtractor.hollowFill(x1: Int, y1: Int, x2: Int, y2: Int, thickness: Int, color: Int) {
    if (x2 <= x1 || y2 <= y1 || thickness <= 0) return
    val t = minOf(thickness, (x2 - x1) / 2, (y2 - y1) / 2).coerceAtLeast(1)
    this.fill(x1, y1, x2, y1 + t, color)
    this.fill(x1, y2 - t, x2, y2, color)
    this.fill(x1, y1 + t, x1 + t, y2 - t, color)
    this.fill(x2 - t, y1 + t, x2, y2 - t, color)
}

inline fun GuiGraphicsExtractor.pushScissor(x1: Int, y1: Int, x2: Int, y2: Int, block: () -> Unit) {
    enableScissor(x1, y1, x2, y2)
    try {
        block()
    } finally {
        disableScissor()
    }
}
