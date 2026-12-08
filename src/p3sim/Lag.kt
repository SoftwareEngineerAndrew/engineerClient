package com.engineerclient.p3sim

import net.minecraft.server.MinecraftServer
import net.minecraft.util.Util
import org.slf4j.LoggerFactory
import java.lang.reflect.Field
import kotlin.math.*
import kotlin.random.Random

data class LagEvent(val gapMs: Double, val missedTicks: Int, val recoveredTicks: Int) { val lostTicks: Int get() = missedTicks - recoveredTicks }

class LagParams(val exceedPerHour: List<Pair<Double, Double>>, val recovery: List<Pair<Double, Double>>, val within5sFrac: Double, val randomWithin5s: Double, val maxGapMs: Double = 12_000.0) {
    fun recovered(missed: Double): Double {
        if (missed <= 0 || recovery.isEmpty()) return 0.0; val f = recovery.first(); if (missed <= f.first) return f.second * missed / f.first.coerceAtLeast(1e-9)
        for (i in 1 until recovery.size) { val (x0, y0) = recovery[i - 1]; val (x1, y1) = recovery[i]; if (missed <= x1) return (y0 + (y1 - y0) * (missed - x0) / (x1 - x0).coerceAtLeast(1e-9)).coerceAtMost(missed) }
        return recovery.last().second.coerceAtMost(missed)
    }
    companion object { val DEFAULTS = LagParams(listOf(100.0 to 1230.25, 250.0 to 111.24, 500.0 to 36.09, 1000.0 to 23.1, 2000.0 to 16.33, 5000.0 to 0.72), listOf(5.6 to 0.0, 12.2 to 6.4, 38.6 to 9.9, 78.2 to 8.6), 0.313, 0.167) }
}

class LagGenerator(val params: LagParams, val lossPerMinute: Double, private val random: Random = Random.Default) {
    private class Bin(val lo: Double, val hi: Double, val weight: Double)
    private val bins = params.exceedPerHour.let { e -> List(e.size) { i -> Bin(e[i].first, if (i + 1 < e.size) e[i + 1].first else params.maxGapMs, (e[i].second - (if (i + 1 < e.size) e[i + 1].second else 0.0)).coerceAtLeast(0.0)) } }
    private val small = bins.filter { it.lo < CLUSTER_FROM_MS }; private val big = bins.filter { it.lo >= CLUSTER_FROM_MS }; private val totalPerHour = bins.sumOf { it.weight }
    private val meanLost: Double; val meanMissed: Double
    init {
        var lost = 0.0; var missed = 0.0
        for (b in bins) { var l = 0.0; var m = 0.0; val n = 400; for (k in 0 until n) { val miss = missedFor(exp(ln(b.lo) + (ln(b.hi) - ln(b.lo)) * (k + 0.5) / n)); l += miss - Math.round(params.recovered(miss.toDouble())).coerceIn(0, miss.toLong()); m += miss }; lost += b.weight * l / n; missed += b.weight * m / n }
        meanLost = if (totalPerHour > 0) lost / totalPerHour else 0.0; meanMissed = if (totalPerHour > 0) missed / totalPerHour else 0.0
    }
    val freezesPerMinute = if (meanLost > 0) lossPerMinute / meanLost else 0.0; private val bigShare = if (totalPerHour > 0) big.sumOf { it.weight } / totalPerHour else 0.0
    private val follow = (1.0 - exp(-freezesPerMinute * bigShare * 5.0 / 60.0)).let { r -> ((params.within5sFrac - r) / (1.0 - r)).coerceIn(0.0, 0.9) }
    private val pSmall = freezesPerMinute * (1.0 - bigShare) / (60.0 * TICKS_PER_SECOND); private val pBig = freezesPerMinute * bigShare * (1.0 - follow) / (60.0 * TICKS_PER_SECOND)
    private var chainIn = -1; var ticks = 0L; private set; var lost = 0L; private set; var events = 0; private set

    fun nextTick(): LagEvent? {
        ticks++; var ev: LagEvent? = null; if (chainIn > 0) chainIn-- else if (chainIn == 0) { chainIn = -1; ev = draw(big) }; if (ev == null && pBig > 0 && random.nextDouble() < pBig) ev = draw(big)
        if (ev != null) { if (chainIn < 0 && random.nextDouble() < follow) chainIn = (1 + random.nextInt(5 * TICKS_PER_SECOND) - ev.missedTicks).coerceAtLeast(0); return count(ev) }
        return if (pSmall > 0 && random.nextDouble() < pSmall) count(draw(small)) else null
    }
    private fun count(ev: LagEvent) = ev.also { events++; lost += it.lostTicks }
    private fun draw(from: List<Bin>): LagEvent {
        val pool = from.ifEmpty { bins }; var u = random.nextDouble() * pool.sumOf { it.weight }; var bin = pool.last(); for (b in pool) { if (u < b.weight) { bin = b; break }; u -= b.weight }
        val missed = missedFor(exp(ln(bin.lo) + (ln(bin.hi) - ln(bin.lo)) * random.nextDouble())); return LagEvent(bin.lo, missed, Math.round(params.recovered(missed.toDouble())).toInt().coerceIn(0, missed))
    }
    companion object { const val TICK_MS = 50.0; const val TICKS_PER_SECOND = 20; const val CLUSTER_FROM_MS = 250.0; fun missedFor(gapMs: Double) = Math.round(gapMs / TICK_MS - 1).toInt().coerceAtLeast(1) }
}

object LagBurst {
    const val DEFAULT_RATE = 2.0
    fun sleepMs(sinceLastMs: Double, rate: Double) = (LagGenerator.TICK_MS / rate.coerceAtLeast(1.0) - sinceLastMs).coerceAtLeast(0.0)
    fun ticksFor(recovered: Int, rate: Double) = if (rate <= 1.0001) recovered else ceil(recovered * rate / (rate - 1.0)).toInt()
}

enum class LagPreset(val label: String, val lossPerMinute: Double) { OFF("Off", 0.0), GOOD("Good", 14.5), TYPICAL("Typical", 30.3), BAD("Bad", 56.6), HIGH_SLOT("High slot", 54.6); override fun toString() = label }

class LagStats(private val keep: Int = 100_000) {
    private val times = ArrayList<Long>(); fun record(nanos: Long) { times += nanos; if (times.size > keep) times.subList(0, keep / 10).clear() }; fun clear() = times.clear(); val count: Int get() = times.size
    class Freeze(val gapMs: Double, val missedTicks: Double, val burstTicks: Int, val recoveredTicks: Double); class Report(val ticks: Int, val seconds: Double, val freezes: List<Freeze>, val lostTicks: Double)
    fun report(lastSeconds: Double = 0.0): Report? {
        if (times.size < 2) return null; val from = if (lastSeconds > 0) times.indexOfFirst { it >= times.last() - (lastSeconds * 1e9).toLong() }.coerceAtLeast(0) else 0; if (times.size - from < 2) return null
        val freezes = ArrayList<Freeze>(); var i = from + 1
        while (i < times.size) {
            val gap = (times[i] - times[i - 1]) / 1e6
            if (gap >= FREEZE_MS) { var n = 0; var gained = 0.0; var j = i + 1; while (j < times.size && (times[j] - times[i]) / 1e6 <= BURST_WINDOW_MS) { val d = (times[j] - times[j - 1]) / 1e6; if (d >= BURST_MS) break; n++; gained += 1.0 - d / TICK_MS; j++ }; freezes += Freeze(gap, gap / TICK_MS - 1, n, gained); i = j } else i++
        }
        val seconds = (times.last() - times[from]) / 1e9; val ticks = times.size - from - 1; return Report(ticks, seconds, freezes, seconds * 20.0 - ticks)
    }
    companion object { const val FREEZE_MS = 100.0; const val BURST_MS = 45.0; const val BURST_WINDOW_MS = 5000.0; private const val TICK_MS = 50.0 }
}

object LagRuntime {
    private val log = LoggerFactory.getLogger("engineerclient"); @Volatile var settingPreset: LagPreset = LagPreset.OFF; @Volatile var burstRate: Double = LagBurst.DEFAULT_RATE
    val effective: LagPreset get() = settingPreset; val stats = LagStats(); private var model: LagGenerator? = null; private var modelFor: LagPreset? = null
    private var burstLeft = 0; private var lastTickNs = 0L; private var fieldLooked = false; private var nextTickField: Field? = null
    private fun lookField(): Field? { if (!fieldLooked) { fieldLooked = true; nextTickField = runCatching { MinecraftServer::class.java.getDeclaredField("nextTickTimeNanos").apply { isAccessible = true } }.onFailure { log.warn("[ads] the lag layer cannot reach the server's tick clock (${it.javaClass.simpleName}); lost ticks will be caught up in full") }.getOrNull() }; return nextTickField }
    fun reset() { model = null; modelFor = null; burstLeft = 0; lastTickNs = 0; stats.clear() }
    private fun modelFor(p: LagPreset): LagGenerator? { if (p == LagPreset.OFF) return null; if (model == null || modelFor != p) { modelFor = p; model = LagGenerator(LagParams.DEFAULTS, p.lossPerMinute); log.info("[ads] lag layer: ${p.label}, ${"%.1f".format(p.lossPerMinute)} ticks lost a minute, ${"%.2f".format(model!!.freezesPerMinute)} freezes a minute") }; return model }
    fun afterTick(server: MinecraftServer) {
        val now = System.nanoTime(); stats.record(now); val m = modelFor(effective) ?: run { burstLeft = 0; lastTickNs = now; return }
        if (burstLeft > 0) { burstLeft--; sleep(LagBurst.sleepMs((now - lastTickNs) / 1e6, burstRate)); lastTickNs = System.nanoTime(); return }
        val ev = m.nextTick() ?: run { lastTickNs = now; return }; sleep(ev.gapMs - LagGenerator.TICK_MS)
        val f = lookField(); val behind = f?.let { val b = Util.getNanos() - it.getLong(server); if (b <= 0) 0 else (b / (LagGenerator.TICK_MS * 1e6)).toInt() }
        val keep = behind?.let { ev.recoveredTicks.coerceAtMost(it) } ?: ev.recoveredTicks
        if (behind != null && behind > keep) f.setLong(server, minOf(f.getLong(server) + (behind - keep) * (LagGenerator.TICK_MS * 1e6).toLong(), Util.getNanos()))
        burstLeft = LagBurst.ticksFor(keep, burstRate); lastTickNs = System.nanoTime()
    }
    private fun sleep(ms: Double) { if (ms >= 1.0) try { Thread.sleep(ms.toLong(), ((ms - ms.toLong()) * 1e6).toInt()) } catch (_: InterruptedException) { Thread.currentThread().interrupt() } }
}