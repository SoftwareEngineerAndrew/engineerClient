package com.adm.features.impl.boss

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

// Arrow stack. Arrows inside the dragon's box (16 wide, 8 tall from its feet) on its spawn tick all hit that tick (ADR M7:
// removed spawn+2/3, entered up to 6t before). Running at the spot shortens later flights, so more shots share the box.
// ADR 33k spawns: runners stack ~2x standers; best start 1-5t before "a shot now leaves the box at spawn", 10t late halves it.
class StackPlan {
    private val n = (MAX_D / STEP).toInt() + 1
    private val tin = IntArray(n)
    private val tout = IntArray(n)
    private val run = DoubleArray(MAX_T + 1)
    private var builtDy = Double.NaN
    private var builtHalf = Double.NaN
    private var builtAttr = Double.NaN
    private var builtSpeed = Double.NaN

    var stacked = 0
        private set

    // dy: box feet y - arrow start y; half: box half chord along the approach; attr: movement_speed base (Speed / 1000).
    fun build(dy: Double, half: Double, attr: Double, speed: Double = ArrowFlight.SPEED) {
        if (dy == builtDy && half == builtHalf && attr == builtAttr && speed == builtSpeed) return
        builtDy = dy; builtHalf = half; builtAttr = attr; builtSpeed = speed
        for (i in 0 until n) {
            val d = i * STEP
            tin[i] = 0; tout[i] = 0
            // slow (short-draw) arrows may top out under the middle: then just inside the bottom
            val pitch = ArrowFlight.pitchTo(d, dy + 4.0, speed) ?: ArrowFlight.pitchTo(d, dy + 0.5, speed) ?: continue
            val pr = Math.toRadians(pitch.toDouble())
            var vh = Math.cos(pr) * speed; var vy = -Math.sin(pr) * speed
            var x = 0.0; var y = 0.0
            for (k in 1..MAX_T) {
                x += vh; y += vy
                vh *= ArrowFlight.DRAG; vy = vy * ArrowFlight.DRAG - ArrowFlight.G
                val inside = abs(x - d) <= half && y >= dy && y <= dy + 8.0
                if (inside) { if (tin[i] == 0) tin[i] = k; tout[i] = k }
                else if (tin[i] != 0) break
            }
        }
        // 1.8 ground sprint: v' = v * 0.546 + attr * 1.3 * 0.98 (top 2.806 * attr; ADR ~450 Speed runs 1.25-1.26 b/t)
        var v = 0.0; var s = 0.0
        run[0] = 0.0
        for (k in 1..MAX_T) { v = v * FRICTION + attr * SPRINT; s += v; run[k] = s }
    }

    fun inBox(d: Double, ticksLeft: Int): Boolean {
        val i = idx(d)
        return tin[i] != 0 && ticksLeft >= tin[i] && ticksLeft <= tout[i]
    }

    fun tinAt(d: Double) = tin[idx(d)]
    fun toutAt(d: Double) = tout[idx(d)]

    // Ticks from now to start running (middle of the best plateau), from 'earliest'; -1 if no shot can stack.
    // standShots: shots before the run count too (false when the bow comes out only at the run, after a Last Breath).
    fun plan(ticks: Int, d0: Double, earliest: Int, standShots: Boolean): Int {
        if (ticks <= 0 || ticks > MAX_T) { stacked = 0; return -1 }
        var best = 0; var from = -1; var to = -1
        for (r in earliest.coerceAtLeast(0)..ticks) {
            var c = 0
            if (standShots) for (f in 0 until r) if (inBox(d0, ticks - f)) c++
            for (f in r..ticks) if (inBox(max(0.0, d0 - run[f - r]), ticks - f)) c++
            if (c > best) { best = c; from = r; to = r } else if (c == best && c > 0 && to == r - 1) to = r
        }
        stacked = best
        return if (best == 0) -1 else (from + to) / 2
    }

    private fun idx(d: Double) = (d / STEP).roundToInt().coerceIn(0, n - 1)

    companion object {
        const val STEP = 0.25
        const val MAX_D = 64.0
        const val MAX_T = 120
        const val FRICTION = 0.546
        const val SPRINT = 1.3 * 0.98
    }
}
