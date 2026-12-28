package adm.ec.features.boss

import adm.ec.AdmMod.mc
import adm.ec.events.RenderExtractEvent
import adm.ec.utils.Color
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

// Hovering camera-anchored aim mark: ring + 4 crosshair arms + center dot with dark shadow outline.
object AimRing {
    private const val RING = 0.55
    private const val RING_SEGS = 32
    private const val ARM_IN = 0.2
    private const val ARM_OUT = 0.85
    private const val DOT = 0.06
    private const val DOT_SEGS = 8
    private const val LINE = 3f
    private const val OUTLINE = 6f
    private const val GLIDE_NS = 50_000_000L
    private val SHADOW = Color(0, 0, 0, 0.85f).rgba

    class Glide {
        private var fromYaw = 0f
        private var fromPitch = 0f
        private var fromDist = 0.0
        private var toYaw = 0f
        private var toPitch = 0f
        private var toDist = 0.0
        private var at = 0L
        private var shown = false

        fun draw(event: RenderExtractEvent, yaw: Float, pitch: Float?, dist: Double, color: Color) {
            if (pitch == null) {
                shown = false
                return
            }
            val now = System.nanoTime()
            if (!shown) {
                fromYaw = yaw
                fromPitch = pitch
                fromDist = dist
                toYaw = yaw
                toPitch = pitch
                toDist = dist
                at = now
                shown = true
            } else if (yaw != toYaw || pitch != toPitch || dist != toDist) {
                val t = progress(now)
                fromYaw += wrap(toYaw - fromYaw) * t
                fromPitch += (toPitch - fromPitch) * t
                fromDist += (toDist - fromDist) * t
                toYaw = yaw
                toPitch = pitch
                toDist = dist
                at = now
            }
            val t = progress(now)
            drawRing(
                event,
                fromYaw + wrap(toYaw - fromYaw) * t,
                fromPitch + (toPitch - fromPitch) * t,
                fromDist + (toDist - fromDist) * t,
                color,
            )
        }

        private fun progress(now: Long): Float = ((now - at) / GLIDE_NS.toFloat()).coerceIn(0f, 1f)

        private fun wrap(d: Float): Float {
            var x = d % 360f
            if (x > 180f) x -= 360f
            if (x < -180f) x += 360f
            return x
        }
    }

    private val lines = DoubleArray((RING_SEGS + DOT_SEGS + 4) * 6)
    private var n = 0
    private var cx = 0.0
    private var cy = 0.0
    private var cz = 0.0
    private var rx = 0.0
    private var rz = 0.0
    private var ux = 0.0
    private var uy = 0.0
    private var uz = 0.0

    fun drawRing(event: RenderExtractEvent, yaw: Float, pitch: Float, dist: Double, color: Color) {
        val eye = mc.gameRenderer.mainCamera().position()
        val yr = Math.toRadians(yaw.toDouble())
        val pr = Math.toRadians(pitch.toDouble())
        val fx = -sin(yr) * cos(pr)
        val fy = -sin(pr)
        val fz = cos(yr) * cos(pr)
        cx = eye.x + fx * dist
        cy = eye.y + fy * dist
        cz = eye.z + fz * dist
        val rl = hypot(fz, fx).takeIf { it > 1e-6 } ?: return
        rx = -fz / rl
        rz = fx / rl
        ux = -rz * fy
        uy = rz * fx - rx * fz
        uz = rx * fy
        n = 0
        circle(dist, RING, RING_SEGS)
        circle(dist, DOT, DOT_SEGS)
        val rin = dist * tan(Math.toRadians(ARM_IN))
        val rout = dist * tan(Math.toRadians(ARM_OUT))
        for (i in 0 until 4) {
            val a = Math.PI / 2 * i
            at(rin, a)
            at(rout, a)
        }
        val ctx = event.context
        var i = 0
        while (i < n) {
            ctx.line(lines[i], lines[i + 1], lines[i + 2], lines[i + 3], lines[i + 4], lines[i + 5], SHADOW, OUTLINE, depth = false)
            i += 6
        }
        i = 0
        while (i < n) {
            ctx.line(lines[i], lines[i + 1], lines[i + 2], lines[i + 3], lines[i + 4], lines[i + 5], color.rgba, LINE, depth = false)
            i += 6
        }
    }

    private fun circle(dist: Double, deg: Double, segs: Int) {
        val r = dist * tan(Math.toRadians(deg))
        for (i in 0 until segs) {
            at(r, 2 * Math.PI * i / segs)
            at(r, 2 * Math.PI * (i + 1) / segs)
        }
    }

    private fun at(r: Double, a: Double) {
        val c = cos(a)
        val s = sin(a)
        lines[n++] = cx + r * (c * rx + s * ux)
        lines[n++] = cy + r * s * uy
        lines[n++] = cz + r * (c * rz + s * uz)
    }
}
