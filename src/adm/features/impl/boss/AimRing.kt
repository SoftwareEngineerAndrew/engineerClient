package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.render.drawSegments
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

// Hovering aim mark dist out along yaw/pitch, fixed angular size: ring + 4 arms (gap in the middle) + dot, dark outline under.
// Centred on the camera, not player.x: camera is interpolated per frame, player.x per tick -> ring would slide and snap.
object AimRing {
    private const val RING = 0.55
    private const val RING_SEGS = 32
    private const val ARM_IN = 0.2
    private const val ARM_OUT = 0.85
    private const val DOT = 0.06
    private const val DOT_SEGS = 8
    private const val LINE = 3f
    private const val OUTLINE = 6f
    private val SHADOW = Color(0, 0, 0, 0.85f).rgba

    private val lines = DoubleArray((RING_SEGS + DOT_SEGS + 4) * 6)
    private var n = 0
    private var cx = 0.0; private var cy = 0.0; private var cz = 0.0
    private var rx = 0.0; private var rz = 0.0
    private var ux = 0.0; private var uy = 0.0; private var uz = 0.0

    fun draw(event: RenderExtractEvent, yaw: Float, pitch: Float, dist: Double, color: Color) {
        val eye = mc.gameRenderer.mainCamera().position()
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val fx = -sin(yr) * cos(pr); val fy = -sin(pr); val fz = cos(yr) * cos(pr)
        cx = eye.x + fx * dist; cy = eye.y + fy * dist; cz = eye.z + fz * dist
        // plane: right = f x up, up' = right x f
        val rl = hypot(fz, fx).takeIf { it > 1e-6 } ?: return
        rx = -fz / rl; rz = fx / rl
        ux = -rz * fy; uy = rz * fx - rx * fz; uz = rx * fy
        n = 0
        circle(dist, RING, RING_SEGS)
        circle(dist, DOT, DOT_SEGS)
        val rin = dist * tan(Math.toRadians(ARM_IN)); val rout = dist * tan(Math.toRadians(ARM_OUT))
        for (i in 0 until 4) { val a = Math.PI / 2 * i; at(rin, a); at(rout, a) }
        event.drawSegments(lines, n, SHADOW, false, OUTLINE)
        event.drawSegments(lines, n, color.rgba, false, LINE)
    }

    private fun circle(dist: Double, deg: Double, segs: Int) {
        val r = dist * tan(Math.toRadians(deg))
        for (i in 0 until segs) { at(r, 2 * Math.PI * i / segs); at(r, 2 * Math.PI * (i + 1) / segs) }
    }

    private fun at(r: Double, a: Double) {
        val c = cos(a); val s = sin(a)
        lines[n++] = cx + r * (c * rx + s * ux); lines[n++] = cy + r * s * uy; lines[n++] = cz + r * (c * rz + s * uz)
    }
}
