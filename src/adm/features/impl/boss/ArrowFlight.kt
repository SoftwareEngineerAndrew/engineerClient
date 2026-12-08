package com.adm.features.impl.boss

import kotlin.math.*

class ArrowFlight(val max: Int) {
    val xs = DoubleArray(max + 1); val ys = DoubleArray(max + 1); val zs = DoubleArray(max + 1)
    var flown = 0; private set

    fun fly(px: Double, eye: Double, pz: Double, yaw: Float, pitch: Float, floor: Double, speed: Double = SPEED) {
        val yr = Math.toRadians(yaw.toDouble()); val pr = Math.toRadians(pitch.toDouble())
        val cy = cos(yr); val sy = sin(yr); val cp = cos(pr)
        var vx = -sy * cp * speed; var vy = -sin(pr) * speed; var vz = cy * cp * speed
        xs[0] = px - cy * RIGHT; ys[0] = eye - DROP; zs[0] = pz - sy * RIGHT; flown = 0
        for (k in 1..max) {
            xs[k] = xs[k - 1] + vx; ys[k] = ys[k - 1] + vy; zs[k] = zs[k - 1] + vz; flown = k
            vx *= DRAG; vy = vy * DRAG - G; vz *= DRAG; if (vy < 0 && ys[k] < floor) break
        }
    }

    companion object {
        const val SPEED = 3.0; const val G = 0.05; const val DRAG = 0.99; const val RIGHT = 0.01745; const val DROP = 0.1
        fun boxPitch(h: Double, dy: Double, speed: Double = SPEED): Float? = pitchTo(h, dy + 4.0, speed) ?: pitchTo(h, dy + 0.5, speed)
        fun pitchTo(h: Double, dy: Double, speed: Double = SPEED): Float? {
            var lo = Float.NaN; var p = 60f; while (p >= -89.5f) { if (heightAt(h, p, speed) >= dy) { lo = p; break }; p -= 2f }
            if (lo.isNaN()) return null; var a = lo; var b = lo + 2f
            repeat(14) { val m = (a + b) / 2; if (heightAt(h, m, speed) >= dy) a = m else b = m }; return a
        }
        private fun heightAt(h: Double, pitch: Float, speed: Double): Double {
            val pr = Math.toRadians(pitch.toDouble()); var vh = cos(pr) * speed; var vy = -sin(pr) * speed; var d = 0.0; var y = 0.0
            repeat(200) { if (d + vh >= h) return y + vy * ((h - d) / vh); d += vh; y += vy; vh *= DRAG; vy = vy * DRAG - G; if (vh < 1e-3) return Double.NEGATIVE_INFINITY }
            return Double.NEGATIVE_INFINITY
        }
    }
}

class StackPlan {
    private val n = (MAX_D / STEP).toInt() + 1
    private val tin = IntArray(n); private val tout = IntArray(n); private val run = DoubleArray(MAX_T + 1)
    private var builtDy = Double.NaN; private var builtHalf = Double.NaN; private var builtAttr = Double.NaN; private var builtSpeed = Double.NaN
    var stacked = 0; private set

    fun build(dy: Double, half: Double, attr: Double, speed: Double = ArrowFlight.SPEED) {
        if (dy == builtDy && half == builtHalf && attr == builtAttr && speed == builtSpeed) return
        builtDy = dy; builtHalf = half; builtAttr = attr; builtSpeed = speed
        for (i in 0 until n) {
            val d = i * STEP; tin[i] = 0; tout[i] = 0
            val pitch = ArrowFlight.boxPitch(d, dy, speed) ?: continue
            val pr = Math.toRadians(pitch.toDouble()); var vh = cos(pr) * speed; var vy = -sin(pr) * speed; var x = 0.0; var y = 0.0
            for (k in 1..MAX_T) {
                x += vh; y += vy; vh *= ArrowFlight.DRAG; vy = vy * ArrowFlight.DRAG - ArrowFlight.G
                if (abs(x - d) <= half && y in dy..(dy + 8.0)) { if (tin[i] == 0) tin[i] = k; tout[i] = k } else if (tin[i] != 0) break
            }
        }
        var v = 0.0; var s = 0.0; run[0] = 0.0
        for (k in 1..MAX_T) { v = v * FRICTION + attr * SPRINT; s += v; run[k] = s }
    }

    fun inBox(d: Double, ticksLeft: Int) = idx(d).let { i -> tin[i] != 0 && ticksLeft in tin[i]..tout[i] }
    fun tinAt(d: Double) = tin[idx(d)]; fun toutAt(d: Double) = tout[idx(d)]

    fun plan(ticks: Int, d0: Double, earliest: Int, standShots: Boolean): Int {
        if (ticks <= 0 || ticks > MAX_T) { stacked = 0; return -1 }
        var best = 0; var from = -1; var to = -1
        for (r in earliest.coerceAtLeast(0)..ticks) {
            var c = 0; if (standShots) for (f in 0 until r) if (inBox(d0, ticks - f)) c++
            for (f in r..ticks) if (inBox(max(0.0, d0 - run[f - r]), ticks - f)) c++
            if (c > best) { best = c; from = r; to = r } else if (c == best && c > 0 && to == r - 1) to = r
        }
        stacked = best; return if (best == 0) -1 else (from + to) / 2
    }

    private fun idx(d: Double) = (d / STEP).roundToInt().coerceIn(0, n - 1)
    companion object { const val STEP = 0.25; const val MAX_D = 64.0; const val MAX_T = 120; const val FRICTION = 0.546; const val SPRINT = 1.3 * 0.98 }
}
