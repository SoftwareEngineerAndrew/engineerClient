package com.engineerclient.splits

import com.engineerclient.dungeon.F7Boss.GOLDOR_START
import com.engineerclient.dungeon.F7Boss.STORM_CRUSHED
import com.engineerclient.dungeon.F7Boss.STORM_DEAD
import com.engineerclient.dungeon.F7Boss.STORM_ENRAGED
import com.engineerclient.dungeon.F7Boss.STORM_LIGHTNING
import com.engineerclient.dungeon.F7Boss.STORM_START
import com.engineerclient.storm.StormCrush
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

class StormDetail {
    class Moment(val tick: Int, val text: String)

    private val moments = mutableListOf<Moment>(); var start: Int? = null; private set
    private var happy: Int? = null; private var strikeShown = false; private var lightning: Int? = null
    private var enraged: Int? = null; private var leftSpot = false; private var reachedYellow = false
    private var crushes = 0; private var m7 = false; private var ended = false; private var dead = false
    private var crushAt: Int? = null; private var lastX = 0.0; private var lastZ = 0.0; private var hasLast = false
    private val stepStart = HashMap<StormCrush.Pillar, Int>(); private val reads = HashMap<StormCrush.Pillar, Int>()

    fun reset() {
        moments.clear(); start = null; happy = null; strikeShown = false; lightning = null; enraged = null
        leftSpot = false; reachedYellow = false; crushes = 0; ended = false; dead = false; crushAt = null; hasLast = false
        stepStart.clear(); reads.clear()
    }

    val active get() = start != null && !ended
    val checking get() = active && lightning != null && !dead
    fun phase(tick: Int) = start?.let { tick - it }
    fun moments() = moments.sortedBy { it.tick }

    fun onChat(msg: String, tick: Int, isM7: Boolean) {
        if (msg == STORM_START) { reset(); start = tick - 1; m7 = isM7; return }
        val t = phase(tick) ?: return; if (ended) return
        when (msg) {
            HAPPY -> if (happy == null) happy = tick
            in STORM_LIGHTNING -> if (lightning == null) { lightning = t; moments += Moment(t, "§eLightning line") }
            in STORM_CRUSHED -> onCrush(t)
            STORM_ENRAGED -> if (enraged == null) { enraged = t; moments += Moment(t, "§bBroke free §8(pinned ${secs(t - (crushAt ?: t))})") }
            STORM_DEAD -> { dead = true; moments += Moment(t, "§aDead") }
            GOLDOR_START -> ended = true
        }
    }

    private fun onCrush(t: Int) {
        crushes++; crushAt = t
        val pillar = if (hasLast) StormCrush.nearest(lastX, lastZ) else null
        val check = Math.floorDiv(t + 5, StormCrush.CHECK_PERIOD) * StormCrush.CHECK_PERIOD
        val earliest = when (crushes) { 1 -> lightning?.let { firstCheck(it + 109) }; 2 -> enraged?.let { firstCheck(it + if (m7) 84 else 87) }; else -> null }
        val timing = earliest?.let { e -> ((check - e) / StormCrush.CHECK_PERIOD).let { l -> when { l <= 0 -> " §a(first check)"; l == 1 -> " §e(1 check late)"; else -> " §c($l checks late)" } } }.orEmpty()
        moments += Moment(t, "§6Crushed${pillar?.let { " by ${it.colour}${it.name}" }.orEmpty()} §8t$check$timing")
    }

    fun onServerTick(tick: Int) {
        val t = phase(tick) ?: return; if (ended || strikeShown) return
        val strike = happy?.let { it - start!! + 33 }; val at = strike ?: 520
        if (t >= at) { strikeShown = true; moments += Moment(at, "§eGiga Lightning" + if (strike == null) " §8(~t520)" else "") }
    }

    fun onPosition(tick: Int, x: Double, y: Double, z: Double) {
        val t = phase(tick) ?: return; lastX = x; lastZ = z; hasLast = true; if (ended) return
        if (!leftSpot && lightning != null && hypot(x - 102.375, z - 52.375) > 0.5) { leftSpot = true; moments += Moment(t, "§bLeft his spot §8(${secs(t - lightning!!)} after the line)") }
        if (!reachedYellow && enraged != null && hypot(x - 46.0, z - 65.0) <= 2.4) { reachedYellow = true; moments += Moment(t, "§eReached Yellow") }
    }

    fun onPillarStep(pillar: StormCrush.Pillar, tick: Int) {
        val t = phase(tick) ?: return; if (ended || stepStart[pillar]?.let { tick - it < 18 } == true) return
        stepStart[pillar] = tick; val n = (reads[pillar] ?: 0) + 1; reads[pillar] = n
        moments += Moment(t, "${pillar.colour}${pillar.name} pad §7read $n")
    }

    fun onCheck(tick: Int, v: StormCrush.Verdict, armed: Boolean) {
        val t = phase(tick) ?: return; if (ended) return
        val side = "${if (v.inset >= 0) "§a" else "§c"}${fmt(abs(v.inset))}${if (v.inset >= 0) " in" else " out"}"
        val head = v.head?.let { "${if (it >= 0) "§a" else "§c"}head ${if (it >= 0) "+" else "-"}${fmt(abs(it))}" } ?: "§7no pillar"
        moments += Moment(t, "§8check ${v.pillar.colour}${v.pillar.name} $side §7· $head${if (armed) "" else " §8(not lowered)"}")
    }

    private fun firstCheck(t: Int) = Math.floorDiv(t + StormCrush.CHECK_PERIOD - 1, StormCrush.CHECK_PERIOD) * StormCrush.CHECK_PERIOD

    companion object {
        const val HAPPY = "[BOSS] Storm: I'd be happy to show you what that's like!"
        fun secs(ticks: Int): String = String.format(Locale.ROOT, "%.2fs", ticks / 20.0)
        private fun fmt(d: Double) = String.format(Locale.ROOT, "%.2f", d)
    }
}
