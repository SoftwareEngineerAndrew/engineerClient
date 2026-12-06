package com.engineerclient.thorn

import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.round
import kotlin.math.sqrt

// While a bear spawns, dark dust leaves Thorn (P0 1.72 above him), arcs 19 steps, then runs at exactly 0.5/step at
// (5.5, 69, 5.5) until the next step would be under 0.92 from it; the bear appears on the last one (1/32 grid), a tick
// before it. Any point known to be on the straight part, with its tick, gives the spot and the spawn tick. Measured by
// client mods over 45 F4 bears; ADR keeps no particles (All Data boss/thorn: what picks the bear's spot).
// Network thread only: particles and server ticks both arrive there.
object BearTrail {
    class Prediction(val x: Double, val z: Double, val tick: Int)

    // server tick the current spawn started; set from the client thread, -1 = none
    @Volatile var start = -1
    @Volatile var prediction: Prediction? = null
        private set

    const val DUST = 0.09803922f
    // closest last particle sent 0.929 from the target, farthest next step never sent 0.909
    private const val END = 0.92
    private const val KEEP = 8

    private class P(val x: Double, val y: Double, val z: Double, val tick: Int)
    private val trail = ArrayList<P>()
    private var trailFor = -1

    fun particle(x: Double, y: Double, z: Double, now: Int) {
        val s = start
        if (s < 0) return
        if (trailFor != s) { trail.clear(); trailFor = s; prediction = null }
        if (prediction != null) return
        trail.removeIf { it.tick < now - KEEP }
        val q = P(x, y, z, now)
        if (!fromArc(q, s)) for (p in trail) if (straight(p, q) && lock(x, y, z, now)) break
        trail.add(q)
    }

    fun clear() { start = -1; prediction = null }

    private fun lock(x: Double, y: Double, z: Double, tick: Int): Boolean {
        val tx = 5.5 - x; val ty = 69.0 - y; val tz = 5.5 - z
        val d = sqrt(tx * tx + ty * ty + tz * tz)
        val steps = floor((d - END) / 0.5).toInt()
        if (steps < 0) return false
        val f = 0.5 * steps / d
        prediction = Prediction(floor((x + tx * f) * 32) / 32, floor((z + tz * f) * 32) / 32, tick + steps - 1)
        return true
    }

    // b a whole number of 0.5 steps after a, on the line to the target; arc steps never point at it
    private fun straight(a: P, b: P): Boolean {
        val lx = b.x - a.x; val ly = b.y - a.y; val lz = b.z - a.z
        val lengthSq = lx * lx + ly * ly + lz * lz
        val length = sqrt(lengthSq)
        val k = round(length / 0.5)
        if (k < 1 || abs(length - 0.5 * k) > 0.005) return false
        val tx = 5.5 - a.x; val ty = 69.0 - a.y; val tz = 5.5 - a.z
        if (lx * tx + ly * ty + lz * tz <= 0) return false
        val cx = ly * tz - lz * ty; val cy = lz * tx - lx * tz; val cz = lx * ty - ly * tx
        return cx * cx + cy * cy + cz * cz <= 1e-8 * lengthSq
    }

    // Arc particle n sits ds = A+B*L0 toward the middle and dy = A+B*L0 above P0 (L0: P0's distance from the middle),
    // fitted on 13 F4 trails within 0.006; each step's vertical speed has its own band.
    private val DS_A = doubleArrayOf(0.0, 0.273757, 0.532014, 0.775854, 1.006357, 1.224582, 1.431535, 1.628205, 1.815527, 1.994380, 2.165602, 2.329986, 2.488300, 2.641263, 2.789569, 2.933889, 3.074882, 3.213204, 3.349491, 3.484407)
    private val DS_B = doubleArrayOf(0.0, 0.005678, 0.011679, 0.017971, 0.024522, 0.031303, 0.038289, 0.045454, 0.052776, 0.060236, 0.067815, 0.075499, 0.083272, 0.091122, 0.099036, 0.107006, 0.115020, 0.123070, 0.131148, 0.139243)
    private val DY_A = doubleArrayOf(0.0, 0.471248, 0.881809, 1.233368, 1.527150, 1.764462, 1.946234, 2.073367, 2.146525, 2.166353, 2.133416, 2.048086, 1.910774, 1.721838, 1.481526, 1.190103, 0.847764, 0.454733, 0.011122, -0.482792)
    private val DY_B = doubleArrayOf(0.0, 0.008031, 0.016057, 0.024049, 0.031992, 0.039867, 0.047666, 0.055382, 0.063015, 0.070562, 0.078024, 0.085407, 0.092715, 0.099953, 0.107128, 0.114248, 0.121323, 0.128358, 0.135367, 0.142355)
    private val VY_LO = doubleArrayOf(0.638284, 0.577508, 0.517739, 0.458901, 0.400910, 0.343705, 0.287210, 0.231385, 0.176156, 0.121499, 0.067353, 0.013711, -0.039481, -0.092238, -0.144576, -0.196525, -0.248069, -0.299247, -0.350028)
    private val VY_HI = doubleArrayOf(0.685012, 0.624221, 0.564361, 0.505385, 0.447204, 0.389785, 0.333060, 0.276992, 0.221526, 0.166625, 0.112266, 0.058402, 0.005019, -0.047921, -0.100411, -0.152482, -0.204148, -0.255395, -0.306230)
    private const val LAST = 19

    private fun arcStep(a: P, b: P, hMin: Double, hMax: Double, dyMin: Double, dyMax: Double, cos: Double): Boolean {
        val dy = b.y - a.y
        if (dy < dyMin || dy > dyMax) return false
        val hx = b.x - a.x; val hz = b.z - a.z
        val h = hypot(hx, hz)
        if (h < hMin || h > hMax) return false
        val mx = 5.5 - a.x; val mz = 5.5 - a.z
        return (hx * mx + hz * mz) / (h * hypot(mx, mz)) > cos
    }

    // P0 (y 85.72) then P1, or any two consecutive arc particles
    private fun fromArc(q: P, s: Int): Boolean {
        for (p in trail) {
            val dt = q.tick - p.tick
            if (p.y > 85.69 && p.y < 85.76 && dt in 1..3 && arcStep(p, q, 0.38, 0.44, 0.62, 0.70, 0.999) && arcLock(p, 0, s)) return true
            if (dt != 1 || p.y < 85.6 || p.y > 90.5 || !arcStep(p, q, 0.30, 0.43, -0.40, 0.69, 0.9995)) continue
            val vy = q.y - p.y
            for (n in 0 until LAST) if (vy >= VY_LO[n] && vy <= VY_HI[n]) { if (arcLock(p, n, s)) return true; break }
        }
        return false
    }

    // p is arc particle n: move it to the arc's end, the straight part's first point
    private fun arcLock(p: P, n: Int, s: Int): Boolean {
        val t0 = p.tick - n
        // only a trail that began with this spawn
        if (t0 < s - 2 || t0 > s + 4) return false
        val ln = hypot(5.5 - p.x, 5.5 - p.z)
        val l0 = (ln + DS_A[n]) / (1 - DS_B[n])
        val ds = DS_A[LAST] - DS_A[n] + (DS_B[LAST] - DS_B[n]) * l0
        val dy = DY_A[LAST] - DY_A[n] + (DY_B[LAST] - DY_B[n]) * l0
        return lock(p.x + (5.5 - p.x) / ln * ds, p.y + dy, p.z + (5.5 - p.z) / ln * ds, t0 + LAST)
    }
}
