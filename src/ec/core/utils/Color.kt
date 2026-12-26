package adm.ec.utils

import kotlin.math.abs
import kotlin.math.roundToInt

class Color(@JvmField var rgba: Int) {
    constructor(r: Int, g: Int, b: Int, alpha: Float = 1f) : this(
        ((alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24) or
            ((r and 0xFF) shl 16) or
            ((g and 0xFF) shl 8) or
            (b and 0xFF)
    )

    constructor(r: Int, g: Int, b: Int, a: Int) : this(
        ((a and 0xFF) shl 24) or
            ((r and 0xFF) shl 16) or
            ((g and 0xFF) shl 8) or
            (b and 0xFF)
    )

    constructor(hex: String) : this(parseHex(hex))

    val alpha: Int get() = (rgba ushr 24) and 0xFF
    val red: Int get() = (rgba ushr 16) and 0xFF
    val green: Int get() = (rgba ushr 8) and 0xFF
    val blue: Int get() = rgba and 0xFF

    val alphaFloat: Float get() = alpha / 255f
    val redFloat: Float get() = red / 255f
    val greenFloat: Float get() = green / 255f
    val blueFloat: Float get() = blue / 255f

    val isTransparent: Boolean get() = alpha == 0
    val isOpaque: Boolean get() = alpha == 255

    val hex: String get() = "%08X".format(rgba)

    var hue: Float
        get() = toHSB()[0]
        set(v) {
            val hsb = toHSB()
            rgba = fromHSB(v, hsb[1], hsb[2], alphaFloat).rgba
        }
    var saturation: Float
        get() = toHSB()[1]
        set(v) {
            val hsb = toHSB()
            rgba = fromHSB(hsb[0], v, hsb[2], alphaFloat).rgba
        }
    var brightness: Float
        get() = toHSB()[2]
        set(v) {
            val hsb = toHSB()
            rgba = fromHSB(hsb[0], hsb[1], v, alphaFloat).rgba
        }

    fun setFrom(other: Color) {
        this.rgba = other.rgba
    }

    fun copy(): Color = Color(rgba)

    fun withAlpha(alpha: Float, newInstance: Boolean = true): Color =
        Color(red, green, blue, alpha)

    fun withAlpha(alpha: Int): Color =
        Color(red, green, blue, alpha)

    fun multiplyAlpha(factor: Float): Color =
        Color(red, green, blue, (alphaFloat * factor).coerceIn(0f, 1f))

    fun darker(factor: Float = 0.7f): Color {
        val f = factor.coerceIn(0f, 1f)
        return Color((red * f).roundToInt(), (green * f).roundToInt(), (blue * f).roundToInt(), alpha)
    }

    fun brighter(factor: Float = 1.3f): Color {
        val f = factor.coerceAtLeast(0f)
        return Color(
            (red * f).roundToInt().coerceIn(0, 255),
            (green * f).roundToInt().coerceIn(0, 255),
            (blue * f).roundToInt().coerceIn(0, 255),
            alpha,
        )
    }

    fun toHSB(): FloatArray {
        val r = redFloat
        val g = greenFloat
        val b = blueFloat
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val d = max - min
        val h = when {
            d == 0f -> 0f
            max == r -> ((g - b) / d).mod(6f) / 6f
            max == g -> ((b - r) / d + 2f) / 6f
            else -> ((r - g) / d + 4f) / 6f
        }
        val s = if (max == 0f) 0f else d / max
        return floatArrayOf(h, s, max)
    }

    fun hsbMax(): Color {
        val hsb = toHSB()
        return fromHSB(hsb[0], 1f, 1f, alphaFloat)
    }

    override fun equals(other: Any?): Boolean = other is Color && other.rgba == rgba
    override fun hashCode(): Int = rgba
    override fun toString(): String = "Color(#$hex)"

    companion object {
        fun parseHex(raw: String): Int {
            val s = raw.trim().removePrefix("#").removePrefix("0x").removePrefix("0X")
            return when (s.length) {
                6 -> ("FF$s").toLongOrNull(16)?.toInt() ?: 0xFFFFFFFF.toInt()
                8 -> s.toLongOrNull(16)?.toInt() ?: 0xFFFFFFFF.toInt()
                else -> 0xFFFFFFFF.toInt()
            }
        }

        fun fromHSB(hue: Float, sat: Float, bri: Float, alpha: Float = 1f): Color {
            val h = hue.mod(1f) * 6f
            val s = sat.coerceIn(0f, 1f)
            val v = bri.coerceIn(0f, 1f)
            val i = h.toInt() % 6
            val f = h - h.toInt()
            val p = v * (1f - s)
            val q = v * (1f - f * s)
            val t = v * (1f - (1f - f) * s)
            val (r, g, b) = when (i) {
                0 -> Triple(v, t, p)
                1 -> Triple(q, v, p)
                2 -> Triple(p, v, t)
                3 -> Triple(p, q, v)
                4 -> Triple(t, p, v)
                else -> Triple(v, p, q)
            }
            return Color((r * 255f).roundToInt(), (g * 255f).roundToInt(), (b * 255f).roundToInt(), alpha)
        }

        @Suppress("EXTENSION_SHADOWED_BY_MEMBER")
        fun Color.withAlpha(alpha: Float, newInstance: Boolean = true): Color =
            Color(red, green, blue, alpha)

        @Suppress("EXTENSION_SHADOWED_BY_MEMBER")
        fun Color.multiplyAlpha(factor: Float): Color =
            Color(red, green, blue, (alphaFloat * factor).coerceIn(0f, 1f))

        fun multiplyAlphaRgba(rgba: Int, factor: Float): Int {
            val a = (((rgba ushr 24) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
            return (a shl 24) or (rgba and 0x00FFFFFF)
        }

        @Suppress("EXTENSION_SHADOWED_BY_MEMBER")
        fun Color.darker(factor: Float = 0.7f): Color = this.darker(factor)
        @Suppress("EXTENSION_SHADOWED_BY_MEMBER")
        fun Color.brighter(factor: Float = 1.3f): Color = this.brighter(factor)
        @Suppress("EXTENSION_SHADOWED_BY_MEMBER")
        fun Color.hsbMax(): Color = this.hsbMax()

        fun Int.colorDistance(other: Int): Int {
            val dr = ((this ushr 16) and 0xFF) - ((other ushr 16) and 0xFF)
            val dg = ((this ushr 8) and 0xFF) - ((other ushr 8) and 0xFF)
            val db = (this and 0xFF) - (other and 0xFF)
            return abs(dr) + abs(dg) + abs(db)
        }
    }
}

object Colors {
    val TRANSPARENT = Color(0x00000000)
    val WHITE = Color(0xFFFFFFFF.toInt())
    val BLACK = Color(0xFF000000.toInt())
    val GRAY = Color(0xFF808080.toInt())
    val LIGHT_GRAY = Color(0xFFC0C0C0.toInt())
    val DARK_GRAY = Color(0xFF404040.toInt())
    val gray26 = Color(0xFF262626.toInt())
    val gray38 = Color(0xFF383838.toInt())
    val RED = Color(0xFFFF0000.toInt())
    val GREEN = Color(0xFF00FF00.toInt())
    val BLUE = Color(0xFF0000FF.toInt())
    val YELLOW = Color(0xFFFFFF00.toInt())
    val CYAN = Color(0xFF00FFFF.toInt())
    val MAGENTA = Color(0xFFFF00FF.toInt())
    val ORANGE = Color(0xFFFF8800.toInt())
    val PURPLE = Color(0xFFAA00FF.toInt())
    val PINK = Color(0xFFFF77CC.toInt())

    val MINECRAFT_DARK_BLUE = Color(0xFF0000AA.toInt())
    val MINECRAFT_DARK_GREEN = Color(0xFF00AA00.toInt())
    val MINECRAFT_DARK_AQUA = Color(0xFF00AAAA.toInt())
    val MINECRAFT_DARK_RED = Color(0xFFAA0000.toInt())
    val MINECRAFT_DARK_PURPLE = Color(0xFFAA00AA.toInt())
    val MINECRAFT_GOLD = Color(0xFFFFAA00.toInt())
    val MINECRAFT_GRAY = Color(0xFFAAAAAA.toInt())
    val MINECRAFT_DARK_GRAY = Color(0xFF555555.toInt())
    val MINECRAFT_BLUE = Color(0xFF5555FF.toInt())
    val MINECRAFT_GREEN = Color(0xFF55FF55.toInt())
    val MINECRAFT_AQUA = Color(0xFF55FFFF.toInt())
    val MINECRAFT_RED = Color(0xFFFF5555.toInt())
    val MINECRAFT_LIGHT_PURPLE = Color(0xFFFF55FF.toInt())
    val MINECRAFT_YELLOW = Color(0xFFFFFF55.toInt())
}
