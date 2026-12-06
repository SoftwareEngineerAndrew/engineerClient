package com.adm.features.impl.boss

import kotlin.math.cos
import kotlin.math.sin

// Hypixel shot arrow (Terminator main 3.0; Last Breath slower, see LastBreathSpeed): from eye-0.1, 0.01745 right, vel 3x look; moves on its fire tick,
// then vel x0.99, y -0.05 a tick (1.8 EntityArrow; alldata items/bows, matches ADR arrow tracks).
class ArrowFlight(val max: Int) {
    val xs = DoubleArray(max + 1)
    val ys = DoubleArray(max + 1)
    val zs = DoubleArray(max + 1)
    var flown = 0
        private set

    // xs[k]: k ticks after the fire tick's move; stops once falling under floor.
    fun fly(px: Double, eye: Double, pz: Double, yaw: Float, pitch: Float, floor: Double, speed: Double = SPEED) {
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val cy = cos(yr); val sy = sin(yr); val cp = cos(pr)
        var vx = -sy * cp * speed; var vy = -sin(pr) * speed; var vz = cy * cp * speed
        xs[0] = px - cy * RIGHT; ys[0] = eye - DROP; zs[0] = pz - sy * RIGHT
        flown = 0
        for (k in 1..max) {
            xs[k] = xs[k - 1] + vx; ys[k] = ys[k - 1] + vy; zs[k] = zs[k - 1] + vz
            flown = k
            vx *= DRAG; vy = vy * DRAG - G; vz *= DRAG
            if (vy < 0 && ys[k] < floor) break
        }
    }

    companion object {
        const val SPEED = 3.0
        const val G = 0.05
        const val DRAG = 0.99
        const val RIGHT = 0.01745
        const val DROP = 0.1

        // Dragon box aim: low arc to its middle; slow (short-draw) arrows may top out under it -> just inside the bottom.
        // dy: box feet y - arrow start y. StackPlan's timings assume this aim -> the aim target must use it too.
        fun boxPitch(h: Double, dy: Double, speed: Double = SPEED): Float? = pitchTo(h, dy + 4.0, speed) ?: pitchTo(h, dy + 0.5, speed)

        // Pitch (MC, negative up) whose low arc from the arrow start crosses height dy at horizontal h; null: out of reach.
        fun pitchTo(h: Double, dy: Double, speed: Double = SPEED): Float? {
            var lo = Float.NaN
            var p = 60f
            while (p >= -89.5f) {
                if (heightAt(h, p, speed) >= dy) { lo = p; break }
                p -= 2f
            }
            if (lo.isNaN()) return null
            var a = lo; var b = lo + 2f
            repeat(14) {
                val m = (a + b) / 2
                if (heightAt(h, m, speed) >= dy) a = m else b = m
            }
            return a
        }

        private fun heightAt(h: Double, pitch: Float, speed: Double): Double {
            val pr = Math.toRadians(pitch.toDouble())
            var vh = cos(pr) * speed; var vy = -sin(pr) * speed
            var d = 0.0; var y = 0.0
            repeat(200) {
                if (d + vh >= h) return y + vy * ((h - d) / vh)
                d += vh; y += vy
                vh *= DRAG; vy = vy * DRAG - G
                if (vh < 1e-3) return Double.NEGATIVE_INFINITY
            }
            return Double.NEGATIVE_INFINITY
        }
    }
}
