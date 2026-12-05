package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.RenderExtractEvent
import com.adm.utils.Color
import com.adm.utils.render.drawSegments
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.tan

// Hovering aim circle: two rings (outer + dot) dist out along yaw/pitch from the eye, fixed angular size.
object AimRing {
    private const val SEGMENTS = 24
    private const val DOT = 8
    private val RINGS = arrayOf(0.45 to SEGMENTS, 0.08 to DOT)
    private val ring = DoubleArray((SEGMENTS + DOT) * 6)

    fun draw(event: RenderExtractEvent, yaw: Float, pitch: Float, dist: Double, color: Color) {
        val player = mc.player ?: return
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val fx = -sin(yr) * cos(pr); val fy = -sin(pr); val fz = cos(yr) * cos(pr)
        val cx = player.x + fx * dist; val cy = player.eyeY + fy * dist; val cz = player.z + fz * dist
        // ring plane: right = f x up, up' = right x f
        var rx = -fz; var rz = fx
        val rl = hypot(rx, rz).takeIf { it > 1e-6 } ?: return
        rx /= rl; rz /= rl
        val ux = -rz * fy; val uy = rz * fx - rx * fz; val uz = rx * fy
        var n = 0
        for ((deg, segs) in RINGS) {
            val r = dist * tan(Math.toRadians(deg))
            for (i in 0 until segs) {
                val a = 2 * Math.PI * i / segs; val b = 2 * Math.PI * (i + 1) / segs
                ring[n++] = cx + r * (cos(a) * rx + sin(a) * ux); ring[n++] = cy + r * sin(a) * uy; ring[n++] = cz + r * (cos(a) * rz + sin(a) * uz)
                ring[n++] = cx + r * (cos(b) * rx + sin(b) * ux); ring[n++] = cy + r * sin(b) * uy; ring[n++] = cz + r * (cos(b) * rz + sin(b) * uz)
            }
        }
        event.drawSegments(ring, n, color.rgba, false, 2f)
    }
}
