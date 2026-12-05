package com.engineerclient.p3sim

import kotlin.math.exp
import kotlin.math.ln
import kotlin.random.Random

// lag model (FORMAT-runstate 12, measured Hypixel main): server LOSES ticks as freeze then burst. stall g ms skips g/50-1 ticks;
// catch-up burst recovers part (1-3s gap: miss 38.6, back 9.9 within 5s); unrecovered = net loss presets quote.
// pure (no MC): LagGenerator decides when/how long; LagRuntime stalls server thread + drops unrecovered ticks.
// pack durations = lag-free sim ticks: this stretches wall time, never Run.t

// recoveredTicks = recovered by burst; rest lost
data class LagEvent(val gapMs: Double, val missedTicks: Int, val recoveredTicks: Int) {
    val lostTicks: Int get() = missedTicks - recoveredTicks
}

class LagParams(
    // pack field refs: freezes.exceedPerHour (gapMs -> freezes/h >= gap, asc), freezes.catchup.byGap,
    // freezes.clustering.within5sFrac, randomExpected
    val exceedPerHour: List<Pair<Double, Double>>,
    // (missed, recovered) asc; linear between, flat after last
    val recovery: List<Pair<Double, Double>>,
    val within5sFrac: Double,
    // memoryless share within 5s; kept from pack, model derives own from rate
    val randomWithin5s: Double,
    // max drawn gap; data last bin open-ended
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
        // hypixel-lag tables, main network, Oct 2026
        val DEFAULTS = LagParams(
            exceedPerHour = listOf(100.0 to 1230.25, 250.0 to 111.24, 500.0 to 36.09, 1000.0 to 23.1, 2000.0 to 16.33, 5000.0 to 0.72),
            // byGap: 0.25-0.5s recover 0; 0.5-1s 6.4/12.2; 1-3s 9.9/38.6; >=3s 8.6/78.2
            recovery = listOf(5.6 to 0.0, 12.2 to 6.4, 38.6 to 9.9, 78.2 to 8.6),
            within5sFrac = 0.313, randomWithin5s = 0.167,
        )
    }
}

// avg net loss = lossPerMinute: size mix + recovery fixed by data -> mean lost/freeze e; rate = lossPerMinute/e per min
// (preset = same table faster/slower). clustering (31.3% vs 16.7% chance) only for >= CLUSTER_FROM_MS; short ones independent.
// gaps <100ms (healthy jitter) not simulated. call nextTick once per running server tick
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

    // mean lost + mean missed per freeze, integrated over each bin's log-uniform gap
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

    // P(clustered freeze followed within 5s): solves share = follow + (1-follow)*r, r = Poisson P(within 5s) at this rate,
    // share = within5sFrac (31.3%)
    private val follow: Double = run {
        val perMinute = freezesPerMinute * bigShare
        val r = 1.0 - exp(-perMinute * 5.0 / 60.0)
        ((params.within5sFrac - r) / (1.0 - r)).coerceIn(0.0, 0.9)
    }
    // per-tick P: short freeze; fresh unchained clustered freeze. chained ones on top -> total = table rate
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
            // follow-up within 5s of start (freeze itself uses part of those 100t wall time)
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
        // freezes >= this cluster; population the data's within-5s share measured on
        const val CLUSTER_FROM_MS = 250.0

        fun missedFor(gapMs: Double): Int = Math.round(gapMs / TICK_MS - 1).toInt().coerceAtLeast(1) // >=1
    }
}

// pure burst pacing: recovered ticks run at rate x 20tps; sleepMs = wait after tick ending sinceLastMs after previous
object LagBurst {
    // UNMEASURED (data has recovered count, not speed); also "Lag Burst Rate" setting
    const val DEFAULT_RATE = 2.0

    fun sleepMs(sinceLastMs: Double, rate: Double): Double = (LagGenerator.TICK_MS / rate.coerceAtLeast(1.0) - sinceLastMs).coerceAtLeast(0.0)

    // each burst tick gains 1-1/rate tick -> 10 recovered at 2x = 20 burst ticks (500ms); rate<=1 -> no pacing
    fun ticksFor(recovered: Int, rate: Double): Int = if (rate <= 1.0001) recovered else Math.ceil(recovered * rate / (rate - 1.0)).toInt()
}

// net ticks lost/min, measured; OFF = no lag layer
enum class LagPreset(val label: String, val lossPerMinute: Double) {
    OFF("Off", 0.0), GOOD("Good", 14.5), TYPICAL("Typical", 30.3), BAD("Bad", 56.6),
    // instance slot >200: 1.8x typical
    HIGH_SLOT("High slot", 54.6);
    override fun toString() = label
}
