package com.engineerclient.p3sim

import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

// Measured on Hypixel: a stall of g ms skips g / 50 - 1 ticks and the catch-up burst recovers only part of it
// (1-3 s gaps miss 38.6 and get 9.9 back); what's never recovered is the net loss the presets quote.

data class LagEvent(val gapMs: Double, val missedTicks: Int, val recoveredTicks: Int) {
    val lostTicks: Int get() = missedTicks - recoveredTicks
}

class LagParams(
    val exceedPerHour: List<Pair<Double, Double>>,
    // Linear between points, flat after the last.
    val recovery: List<Pair<Double, Double>>,
    val within5sFrac: Double,
    // Kept from the pack; the model works it out from its own rate.
    val randomWithin5s: Double,
    // The data's last bin is open-ended.
    val maxGapMs: Double = 12_000.0,
) {
    fun recovered(missed: Double): Double {
        if (missed <= 0) return 0.0
        val pts = recovery
        if (pts.isEmpty()) return 0.0
        if (missed <= pts.first().first) return pts.first().second * missed / pts.first().first.coerceAtLeast(1e-9)
        for (i in 1 until pts.size) {
            val (x0, y0) = pts[i - 1]; val (x1, y1) = pts[i]
            if (missed <= x1) return (y0 + (y1 - y0) * (missed - x0) / (x1 - x0).coerceAtLeast(1e-9)).coerceAtMost(missed)
        }
        return pts.last().second.coerceAtMost(missed)
    }

    companion object {
        // Measured on Hypixel's main network, Oct 2026.
        val DEFAULTS = LagParams(
            exceedPerHour = listOf(100.0 to 1230.25, 250.0 to 111.24, 500.0 to 36.09, 1000.0 to 23.1, 2000.0 to 16.33, 5000.0 to 0.72),
            // byGap: gaps of 0.25-0.5 s recover nothing, 0.5-1 s 6.4 of 12.2, 1-3 s 9.9 of 38.6, 3 s and more 8.6 of 78.2.
            recovery = listOf(5.6 to 0.0, 12.2 to 6.4, 38.6 to 9.9, 78.2 to 8.6),
            within5sFrac = 0.313, randomWithin5s = 0.167,
        )
    }
}

// Freezes arrive at lossPerMinute / e, e being the mean ticks lost per freeze from the fixed size mix and recovery curve.
// Only freezes of CLUSTER_FROM_MS or more cluster; gaps under 100 ms are healthy jitter and not simulated.
class LagGenerator(val params: LagParams, val lossPerMinute: Double, private val random: Random = Random.Default) {
    private class Bin(val lo: Double, val hi: Double, val weight: Double)

    private val bins: List<Bin> = run {
        val e = params.exceedPerHour
        List(e.size) { i ->
            val hi = if (i + 1 < e.size) e[i + 1].first else params.maxGapMs
            Bin(e[i].first, hi, (e[i].second - (if (i + 1 < e.size) e[i + 1].second else 0.0)).coerceAtLeast(0.0))
        }
    }
    private val small = bins.filter { it.lo < CLUSTER_FROM_MS }
    private val big = bins.filter { it.lo >= CLUSTER_FROM_MS }
    private val totalPerHour = bins.sumOf { it.weight }

    // Integrated over each bin's log-uniform gap.
    private val meanLost: Double
    val meanMissed: Double
    init {
        var lost = 0.0; var missed = 0.0
        for (b in bins) {
            val n = 400
            var l = 0.0; var m = 0.0
            for (k in 0 until n) {
                val gap = exp(ln(b.lo) + (ln(b.hi) - ln(b.lo)) * (k + 0.5) / n)
                val miss = missedFor(gap)
                l += miss - Math.round(params.recovered(miss.toDouble())).coerceIn(0, miss.toLong()); m += miss
            }
            lost += b.weight * l / n; missed += b.weight * m / n
        }
        meanLost = if (totalPerHour > 0) lost / totalPerHour else 0.0
        meanMissed = if (totalPerHour > 0) missed / totalPerHour else 0.0
    }

    val freezesPerMinute: Double = if (meanLost > 0) lossPerMinute / meanLost else 0.0

    private val bigShare = if (totalPerHour > 0) big.sumOf { it.weight } / totalPerHour else 0.0

    // Chosen so that with this rate's chance arrivals added, within5sFrac of these freezes start within 5 s of another:
    // share = follow + (1 - follow) * r.
    private val follow: Double = run {
        val perMinute = freezesPerMinute * bigShare
        val r = 1.0 - exp(-perMinute * 5.0 / 60.0)
        ((params.within5sFrac - r) / (1.0 - r)).coerceIn(0.0, 0.9)
    }
    // Chained follow-ups come on top, so the total rate is the table's.
    private val pSmall: Double = freezesPerMinute * (1.0 - bigShare) / (60.0 * TICKS_PER_SECOND)
    private val pBig: Double = freezesPerMinute * bigShare * (1.0 - follow) / (60.0 * TICKS_PER_SECOND)

    private var chainIn = -1
    var ticks = 0L
        private set
    var lost = 0L
        private set
    var events = 0
        private set

    fun nextTick(): LagEvent? {
        ticks++
        var ev: LagEvent? = null
        if (chainIn > 0) chainIn--
        else if (chainIn == 0) { chainIn = -1; ev = draw(big) }
        if (ev == null && pBig > 0 && random.nextDouble() < pBig) ev = draw(big)
        if (ev != null) {
            // A follow-up inside 5 s of this one's start (the freeze itself uses up part of those 100 ticks of wall time).
            if (chainIn < 0 && random.nextDouble() < follow) chainIn = (1 + random.nextInt(5 * TICKS_PER_SECOND) - ev.missedTicks).coerceAtLeast(0)
            return count(ev)
        }
        if (pSmall > 0 && random.nextDouble() < pSmall) return count(draw(small))
        return null
    }

    private fun count(ev: LagEvent): LagEvent { events++; lost += ev.lostTicks; return ev }

    private fun draw(from: List<Bin>): LagEvent {
        val pool = from.ifEmpty { bins }
        var u = random.nextDouble() * pool.sumOf { it.weight }
        var bin = pool.last()
        for (b in pool) { if (u < b.weight) { bin = b; break }; u -= b.weight }
        val gap = exp(ln(bin.lo) + (ln(bin.hi) - ln(bin.lo)) * random.nextDouble())
        val missed = missedFor(gap)
        return LagEvent(gap, missed, Math.round(params.recovered(missed.toDouble())).toInt().coerceIn(0, missed))
    }

    companion object {
        const val TICK_MS = 50.0
        const val TICKS_PER_SECOND = 20
        // The share the data's "within 5 s of another" is measured on.
        const val CLUSTER_FROM_MS = 250.0

        fun missedFor(gapMs: Double): Int = Math.round(gapMs / TICK_MS - 1).toInt().coerceAtLeast(1)
    }
}

object LagBurst {
    // UNMEASURED: the data has the recovered count, not the speed.
    const val DEFAULT_RATE = 2.0

    fun sleepMs(sinceLastMs: Double, rate: Double): Double = (LagGenerator.TICK_MS / rate.coerceAtLeast(1.0) - sinceLastMs).coerceAtLeast(0.0)

    // Each burst tick gains 1 - 1/rate of a tick, so 10 recovered ticks at 2x take 20 burst ticks.
    fun ticksFor(recovered: Int, rate: Double): Int = if (rate <= 1.0001) recovered else Math.ceil(recovered * rate / (rate - 1.0)).toInt()
}

// net ticks lost per minute, measured; OFF is no lag layer at all
enum class LagPreset(val label: String, val lossPerMinute: Double) {
    OFF("Off", 0.0), GOOD("Good", 14.5), TYPICAL("Typical", 30.3), BAD("Bad", 56.6),
    /** An instance slot above 200: 1.8 times the typical loss. */
    HIGH_SLOT("High slot", 54.6);
    override fun toString() = label
}
