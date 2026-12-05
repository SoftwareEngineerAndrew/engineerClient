package com.devgineerclient.splits

// Pace/lag for splits HUD + F7 scorecard; headless. Pace target per split: Pace box > PB (SplitsLook.paceTarget) > dark green (SubSplitGrades fastest band).
// Pace = proven (finished splits as-is; running split = target ± its sub splits' gain/loss vs their share, running sub once past share) + targets for rest -> load-in = sum PBs. Both clocks (real, server ticks).
// Lag = real - ticks*50ms over tick-timed splits (all but terminals).
object SplitPace {

    data class Clocks(val ms: Long, val ticks: Long) {
        operator fun plus(o: Clocks) = Clocks(ms + o.ms, ticks + o.ticks)
    }

    val ORDER = listOf(
        SplitTracker.OPEN, SplitTracker.BLOOD, SplitTracker.PORTAL, SplitTracker.MAXOR, SplitTracker.STORM,
        SplitTracker.TERMS, SplitTracker.GOLDOR, SplitTracker.NECRON,
    )

    // real-time splits: lag not counted
    private val REAL_SPLITS = setOf(SplitTracker.TERMS)

    val SPLIT_IDS = mapOf(
        SplitTracker.OPEN to "split.open", SplitTracker.BLOOD to "split.blood", SplitTracker.PORTAL to "split.portal",
        SplitTracker.MAXOR to "split.maxor", SplitTracker.STORM to "split.storm", SplitTracker.TERMS to "split.terms",
        SplitTracker.GOLDOR to "split.goldor", SplitTracker.NECRON to "split.necron", SplitTracker.DRAGONS to "split.dragons",
    )

    val ALL = ORDER + SplitTracker.DRAGONS

    private val SUB_PREFIX = mapOf(
        SplitTracker.BLOOD to "watcher.", SplitTracker.MAXOR to "maxor.", SplitTracker.STORM to "storm.",
        SplitTracker.TERMS to "terms.", SplitTracker.GOLDOR to "goldor.", SplitTracker.NECRON to "necron.",
    )

    private val FIXED_SUBS = setOf("maxor.animation", "storm.opening", "storm.animation", "necron.intro", "necron.lock1")

    // dark green per split = Pace w/o target/PB; must match SubSplitGrades dark green limits. No end anim since Oct 2026 boss update: Necron runs to EXTRA STATS
    private val SPLIT_REFS: Map<String, Clocks> = mapOf(
        SplitTracker.OPEN to ticks(160),
        SplitTracker.BLOOD to ticks(920),
        SplitTracker.PORTAL to ticks(76),
        SplitTracker.MAXOR to ticks(272),
        SplitTracker.STORM to ticks(824),
        SplitTracker.TERMS to real(28_000),
        SplitTracker.GOLDOR to ticks(100),
        SplitTracker.NECRON to ticks(425),
    )

    // dark green per sub split as length (SubSplitTracker ids). Exceptions (band not a length): Maxor Lure graded on his first hit (127, after Crystals' 110);
    // Necron lock on ARGH! (270 into fight, after intro 82 + trip 11). Fillers = fixed length (SubSplitGrades)
    private val SUB_REFS: Map<String, Clocks> = mapOf(
        "watcher.dialogue" to ticks(261), "watcher.fight" to ticks(616),
        "maxor.crystals" to ticks(110), "maxor.lure" to ticks(17), "maxor.cooldown" to ticks(86), "maxor.kill" to ticks(1),
        "maxor.animation" to ticks(62),
        "storm.opening" to ticks(647), "storm.crush1" to ticks(13), "storm.pin" to ticks(1), "storm.flight" to ticks(86),
        "storm.crush2" to ticks(20), "storm.kill" to ticks(2), "storm.animation" to ticks(62),
        "terms.s1" to real(7_450), "terms.s2" to real(7_100), "terms.s3" to real(6_600), "terms.s4" to real(4_350),
        "goldor.leaps" to ticks(9), "goldor.kill" to ticks(80),
        "necron.intro" to ticks(82), "necron.trip1" to ticks(11), "necron.lock1" to ticks(176), "necron.kill" to ticks(155),
    )

    fun ref(label: String): Clocks? = SPLIT_REFS[label]
    fun subRef(id: String): Clocks? = SUB_REFS[id]

    private fun ticks(t: Long) = Clocks(t * 50, t)
    private fun real(ms: Long) = Clocks(ms, ms / 50)

    fun clocks(id: String, value: Long): Clocks =
        if (SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL) real(value) else ticks(value)

    data class Sub(val id: String, val split: Split)

    fun pace(splits: List<Split>, subs: (String) -> List<Sub>, now: Stamp, target: (String) -> Clocks? = { null }): Clocks {
        var total = Clocks(0, 0)
        for (label in ORDER) {
            val ref = target(label) ?: SPLIT_REFS[label] ?: continue
            val split = splits.firstOrNull { it.label == label }
            total += when {
                split == null -> ref
                split.stop != null -> length(split, now)
                else -> running(label, split, ref, subs(label), now)
            }
        }
        return total
    }

    // running split: target moved by sub splits' gain/loss vs share; >= time so far. Share: filler = own length; rest of target split by dark green ratio -> on slower PB's pace Pace holds still
    private fun running(label: String, split: Split, ref: Clocks, subs: List<Sub>, now: Stamp): Clocks {
        val prefix = SUB_PREFIX[label] ?: return atLeast(ref, length(split, now))
        val all = SUB_REFS.filterKeys { it.startsWith(prefix) }
        val fixed = all.filterKeys { it in FIXED_SUBS }.values.fold(Clocks(0, 0), Clocks::plus)
        val varying = all.filterKeys { it !in FIXED_SUBS }.values.fold(Clocks(0, 0), Clocks::plus)
        val kMs = if (varying.ms > 0) (ref.ms - fixed.ms).coerceAtLeast(0).toDouble() / varying.ms else 1.0
        val kTicks = if (varying.ticks > 0) (ref.ticks - fixed.ticks).coerceAtLeast(0).toDouble() / varying.ticks else 1.0
        var est = ref
        for (s in subs) {
            val subRef = SUB_REFS[s.id] ?: continue
            val share = if (s.id in FIXED_SUBS) subRef else Clocks(Math.round(subRef.ms * kMs), Math.round(subRef.ticks * kTicks))
            val len = length(s.split, now)
            val diff = Clocks(len.ms - share.ms, len.ticks - share.ticks)
            est += if (s.split.stop != null) diff else Clocks(maxOf(diff.ms, 0), maxOf(diff.ticks, 0))
        }
        return atLeast(est, length(split, now))
    }

    fun lag(splits: List<Split>, now: Stamp): Long =
        splits.filter { it.label !in REAL_SPLITS }.sumOf { length(it, now).let { c -> c.ms - c.ticks * 50 } }.coerceAtLeast(0)

    private fun length(s: Split, now: Stamp): Clocks {
        val stop = s.stop ?: now
        return Clocks(stop.realMs - s.start.realMs, (stop.tick - s.start.tick).toLong())
    }

    private fun atLeast(a: Clocks, b: Clocks) = Clocks(maxOf(a.ms, b.ms), maxOf(a.ticks, b.ticks))

    fun mss(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
    }
}
