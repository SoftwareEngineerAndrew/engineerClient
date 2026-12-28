package adm.ec.features.boss

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

// Arrow stack timing table: arrows inside the dragon's 16x8 spawn box on its spawn tick all hit on that tick.
// Running toward the spawn shortens later flight times so more shots overlap in the box.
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

    fun build(dy: Double, half: Double, attr: Double, speed: Double = ArrowFlight.SPEED) {
        if (dy == builtDy && half == builtHalf && attr == builtAttr && speed == builtSpeed) return
        builtDy = dy
        builtHalf = half
        builtAttr = attr
        builtSpeed = speed
        for (i in 0 until n) {
            val d = i * STEP
            tin[i] = 0
            tout[i] = 0
            val pitch = ArrowFlight.boxPitch(d, dy, speed) ?: continue
            val pr = Math.toRadians(pitch.toDouble())
            var vh = cos(pr) * speed
            var vy = -sin(pr) * speed
            var x = 0.0
            var y = 0.0
            for (k in 1..MAX_T) {
                x += vh
                y += vy
                vh *= ArrowFlight.DRAG
                vy = vy * ArrowFlight.DRAG - ArrowFlight.G
                val inside = abs(x - d) <= half && y >= dy && y <= dy + 8.0
                if (inside) {
                    if (tin[i] == 0) tin[i] = k
                    tout[i] = k
                } else if (tin[i] != 0) {
                    break
                }
            }
        }
        // 1.8 ground sprint: v' = v * 0.546 + attr * 1.3 * 0.98
        var v = 0.0
        var s = 0.0
        run[0] = 0.0
        for (k in 1..MAX_T) {
            v = v * FRICTION + attr * SPRINT
            s += v
            run[k] = s
        }
    }

    fun inBox(d: Double, ticksLeft: Int): Boolean {
        val i = idx(d)
        return tin[i] != 0 && ticksLeft >= tin[i] && ticksLeft <= tout[i]
    }

    fun tinAt(d: Double): Int = tin[idx(d)]
    fun toutAt(d: Double): Int = tout[idx(d)]

    fun plan(ticks: Int, d0: Double, earliest: Int, standShots: Boolean): Int {
        if (ticks <= 0 || ticks > MAX_T) {
            stacked = 0
            return -1
        }
        var best = 0
        var from = -1
        var to = -1
        for (r in earliest.coerceAtLeast(0)..ticks) {
            var c = 0
            if (standShots) {
                for (f in 0 until r) if (inBox(d0, ticks - f)) c++
            }
            for (f in r..ticks) if (inBox(max(0.0, d0 - run[f - r]), ticks - f)) c++
            if (c > best) {
                best = c
                from = r
                to = r
            } else if (c == best && c > 0 && to == r - 1) {
                to = r
            }
        }
        stacked = best
        return if (best == 0) -1 else (from + to) / 2
    }

    private fun idx(d: Double): Int = (d / STEP).roundToInt().coerceIn(0, n - 1)

    companion object {
        const val STEP = 0.25
        const val MAX_D = 64.0
        const val MAX_T = 120
        const val FRICTION = 0.546
        const val SPRINT = 1.3 * 0.98
    }
}
