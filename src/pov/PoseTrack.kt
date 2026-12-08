package com.engineerclient.pov

import net.minecraft.util.Mth
import net.minecraft.world.phys.Vec3
import java.util.Arrays
import kotlin.math.abs

class PoseTrack(private val tuning: Tuning = Tuning()) {
    data class Tuning(val rise: Double = 0.25, val ease: Double = 0.97, val posBufferMaxNs: Long = POS_BUFFER_MAX_NS)
    class Sample(val seq: Long, val time: Long, val arrived: Long, val pos: Vec3, val yaw: Float, val pitch: Float, val flags: Int, val item: Int, val delayMs: Int, val direct: Boolean)
    class Drawn(val pos: Vec3, val yaw: Float, val pitch: Float, val item: Int, val swingAt: Long, val sneaking: Boolean, val via: String?, val direct: Boolean, val delayMs: Int, val bufferNs: Long, val timed: Boolean)

    val samples = ArrayDeque<Sample>(); var offset = Long.MAX_VALUE; var lastSeq = -1L; var timed = false
    val ticks = ArrayDeque<Pair<Long, Vec3>>(); val phases = IntArray(16); private val sortedPhases = IntArray(16); var phaseN = 0
    var item = 0; var sneaking = false; var lastArrived = 0L; var jitter = 3_000_000.0; var gap = TICK_NS.toDouble()
    var buffer = 70_000_000L; var tickLate = 30_000_000.0; var source = 0; var via: String? = null; var swingAt = 0L; var arrivals = 0L
    @Volatile var gui: PoseShare.Gui? = null; var turnLeftAt = 0L; var leftTurn = false
    fun posBuffer() = maxOf(buffer, (tickLate + 3_000_000).toLong()).coerceAtMost(tuning.posBufferMaxNs)
    fun at(s: Sample) = s.time + offset
    fun reset() { samples.clear(); ticks.clear(); offset = Long.MAX_VALUE; lastSeq = -1; phaseN = 0 }
    fun turnLeft(now: Long) = synchronized(this) { turnLeftAt = now; leftTurn = true }

    fun due(ms: Long): Long {
        phases[phaseN++ % phases.size] = Math.floorMod(ms, 50L).toInt(); val n = minOf(phaseN, phases.size)
        System.arraycopy(phases, 0, sortedPhases, 0, n); Arrays.sort(sortedPhases, 0, n)
        var start = sortedPhases[0]; var widest = -1
        for (i in 0 until n) { val g = if (i == 0) sortedPhases[0] + 50 - sortedPhases[n - 1] else sortedPhases[i] - sortedPhases[i - 1]; if (g > widest) { widest = g; start = sortedPhases[i] } }
        return ms - Math.floorMod(ms - start, 50L)
    }

    fun drawn(now: Long): Drawn? = synchronized(this) {
        val last = samples.lastOrNull() ?: return null; if (now - last.arrived > STALE_NS) return null
        val atTime = now - buffer; var a = samples.first(); var b = last
        for (s in samples) if (at(s) <= atTime) a = s else { b = s; break }
        var pos: Vec3; val yaw: Float; val pitch: Float
        if (a === b || at(b) == at(a)) { pos = b.pos; yaw = b.yaw; pitch = b.pitch } else {
            val k = ((minOf(atTime, at(b) + EXTRAPOLATE_NS) - at(a)).toDouble() / (at(b) - at(a))).coerceIn(0.0, if (timed) 1.0 else Double.MAX_VALUE)
            pos = a.pos.lerp(b.pos, k); yaw = a.yaw + Mth.wrapDegrees(b.yaw - a.yaw) * k.toFloat(); pitch = Mth.lerp(k.toFloat().coerceAtMost(1f), a.pitch, b.pitch)
        }
        var itemId = b.item; var sneak = b.flags and 2 != 0
        if (timed) {
            val atPos = now - posBuffer(); val p1 = ticks.lastOrNull() ?: return null; val p0 = ticks.lastOrNull { it.first < p1.first }
            val t1 = p1.first + offset; var lo: Pair<Long, Vec3>? = null; var hi = p1
            for (p in ticks) if (p.first + offset <= atPos) lo = p else { hi = p; break }
            pos = when {
                lo == null -> ticks.first().second
                atPos < t1 && hi !== lo -> lo.second.lerp(hi.second, ((atPos - lo.first - offset).toDouble() / (hi.first - lo.first)).coerceIn(0.0, 1.0))
                p0 == null -> p1.second
                else -> p0.second.lerp(p1.second, 1.0 + (minOf(atPos - t1, CARRY_NS)).coerceAtLeast(0L).toDouble() / (p1.first - p0.first))
            }
            itemId = item; sneak = sneaking
        }
        return Drawn(pos, yaw, pitch, itemId, swingAt, sneak, via, b.direct, ((if (timed) posBuffer() else buffer) / 1_000_000).toInt() + b.delayMs, buffer, timed)
    }

    fun heard(via: String?, source: Int, now: Long, direct: Boolean, timed: Boolean, raw: Long, pos: Vec3?, yaw: Float, pitch: Float, flags: Int, item: Int, delayMs: Int): Boolean = synchronized(this) {
        val fresh = samples.lastOrNull()?.let { now - it.arrived <= STALE_NS } == true
        if (this.source != source) { if (fresh) return false; this.source = source; reset() }
        if (this.timed != timed) {
            val left = leftTurn && now - turnLeftAt < SWITCH_NS
            if ((!timed && fresh && !left) || (timed && ((pos == null && fresh) || (leftTurn && now - turnLeftAt < LATE_NS)))) return false
            this.timed = timed; reset(); gap = if (timed) 16_000_000.0 else TICK_NS.toDouble(); if (!timed) buffer = maxOf(buffer, 70_000_000L)
        }
        this.via = via
        val s = if (lastSeq < 0) raw else lastSeq + ((raw - (lastSeq and 0xFFFF) + 0x8000) and 0xFFFF) - 0x8000
        if ((!timed && lastSeq >= 0 && s <= lastSeq) || (timed && lastSeq >= 0 && s < lastSeq - 1000)) return false
        val time = if (timed) s * 1_000_000L else s * TICK_NS; val off = now - time
        if (!fresh || (offset != Long.MAX_VALUE && abs(off - offset) > 1_000_000_000L)) reset()
        if (s > lastSeq) lastSeq = s
        val since = if (lastArrived == 0L) 0L else (now - lastArrived).coerceIn(0L, 1_000_000_000L)
        offset = if (offset == Long.MAX_VALUE) off else minOf(off, offset + since / 250)
        jitter = jitter * 0.9 + (off - offset).toDouble().coerceAtLeast(0.0) * 0.1
        val g = now - lastArrived; if (lastArrived != 0L && g < 80_000_000L) gap = gap * 0.9 + g * 0.1; lastArrived = now
        buffer = (buffer * 0.95 + (gap + 2 * jitter + 2_000_000).toLong().coerceIn(BUFFER_MIN_NS, BUFFER_MAX_NS) * 0.05).toLong()
        val sample = Sample(s, time, now, pos ?: Vec3.ZERO, yaw, pitch.coerceIn(-90f, 90f), flags, maxOf(item, 0), delayMs, direct)
        var i = samples.size; while (i > 0 && samples[i - 1].time > time) i--; samples.add(i, sample); while (samples.size > 32) samples.removeFirst()
        if (timed && pos != null) {
            val due = due(s); val key = (due + 50) * 1_000_000L; val lateNow = (now - offset - due * 1_000_000L).toDouble().coerceAtLeast(0.0)
            tickLate = if (lateNow > tickLate) tickLate + (lateNow - tickLate) * tuning.rise else tickLate * tuning.ease + lateNow * (1 - tuning.ease)
            var j = ticks.size; while (j > 0 && ticks[j - 1].first > key) j--
            if (j > 0 && ticks[j - 1].first == key && ticks[j - 1].second != pos && (j < 2 || ticks[j - 2].first < key - TICK_NS)) ticks[j - 1] = (key - TICK_NS) to ticks[j - 1].second
            if (j == 0 || ticks[j - 1].first != key) ticks.add(j, key to pos); while (ticks.size > 8) ticks.removeFirst()
            if (j >= ticks.size - 1) { if (item >= 0) this.item = item; sneaking = flags and 2 != 0 }
        }
        if (flags and 1 != 0) swingAt = now; arrivals++; return true
    }

    companion object {
        const val TICK_NS = 50_000_000L; const val BUFFER_MIN_NS = 6_000_000L; const val BUFFER_MAX_NS = 90_000_000L
        const val POS_BUFFER_MAX_NS = 120_000_000L; const val EXTRAPOLATE_NS = 100_000_000L; const val CARRY_NS = 60_000_000L
        const val STALE_NS = 300_000_000L; const val SWITCH_NS = 2_000_000_000L; const val LATE_NS = 300_000_000L
    }
}
