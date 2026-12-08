package com.engineerclient.splits

object SplitPace {
    data class Clocks(val ms: Long, val ticks: Long)
    data class Sub(val id: String, val split: Split)

    val ORDER = listOf(SplitTracker.OPEN, SplitTracker.BLOOD, SplitTracker.PORTAL, SplitTracker.MAXOR, SplitTracker.STORM, SplitTracker.TERMS, SplitTracker.GOLDOR, SplitTracker.NECRON)
    val ALL = ORDER + SplitTracker.DRAGONS
    val SPLIT_IDS = mapOf(
        SplitTracker.OPEN to "split.open", SplitTracker.BLOOD to "split.blood", SplitTracker.PORTAL to "split.portal", SplitTracker.MAXOR to "split.maxor",
        SplitTracker.STORM to "split.storm", SplitTracker.TERMS to "split.terms", SplitTracker.GOLDOR to "split.goldor", SplitTracker.NECRON to "split.necron", SplitTracker.DRAGONS to "split.dragons",
    )
    private val SUB_PREFIX = mapOf(SplitTracker.BLOOD to "watcher.", SplitTracker.MAXOR to "maxor.", SplitTracker.STORM to "storm.", SplitTracker.TERMS to "terms.", SplitTracker.GOLDOR to "goldor.", SplitTracker.NECRON to "necron.")
    private val FIXED_LEN = mapOf("maxor.animation" to 62L, "storm.opening" to 647L, "storm.animation" to 62L, "necron.intro" to 82L, "necron.lock1" to 176L)

    private fun ticks(t: Long) = Clocks(t * 50, t)
    private fun real(ms: Long) = Clocks(ms, ms / 50)
    fun clocks(id: String, value: Long) = if (SubSplitGrades.clock(id) == SubSplitGrades.Clock.REAL) real(value) else ticks(value)
    fun ref(label: String) = SPLIT_IDS[label]?.let { subRef(it) }

    fun subRef(id: String, dev: Boolean = false): Clocks? {
        FIXED_LEN[id]?.let { return ticks(it) }
        val b = SubSplitGrades.bands(id, "F7", dev) ?: return null
        val len = (b.limits?.get(0) ?: return null).let { if (id == "maxor.lure") it - 110 else it }
        return if (b.clock == SubSplitGrades.Clock.REAL) real(len) else ticks(len)
    }

    fun pace(splits: List<Split>, subs: (String) -> List<Sub>, now: Stamp, target: (String) -> Clocks? = { null }, dev: Boolean = false): Clocks {
        var ms = 0L; var ticks = 0L
        for (label in ORDER) {
            val ref = target(label) ?: ref(label) ?: continue
            val s = splits.firstOrNull { it.label == label }
            when {
                s == null -> { ms += ref.ms; ticks += ref.ticks }
                s.stop != null -> { ms += s.stop.realMs - s.start.realMs; ticks += s.stop.tick - s.start.tick }
                else -> { val r = running(label, s, ref, subs(label), now, dev); ms += r.ms; ticks += r.ticks }
            }
        }
        return Clocks(ms, ticks)
    }

    private fun running(label: String, split: Split, ref: Clocks, subs: List<Sub>, now: Stamp, dev: Boolean): Clocks {
        val lenMs = now.realMs - split.start.realMs; val lenTicks = (now.tick - split.start.tick).toLong()
        val prefix = SUB_PREFIX[label] ?: return Clocks(maxOf(ref.ms, lenMs), maxOf(ref.ticks, lenTicks))
        var fixedMs = 0L; var fixedTicks = 0L; var varMs = 0L; var varTicks = 0L
        for (id in SubSplitGrades.BANDS.keys) if (id.startsWith(prefix) && !(dev && (id == "watcher.wait" || id == "watcher.camp" || id == "watcher.clear"))) {
            subRef(id, dev)?.let { r -> if (id in FIXED_LEN) { fixedMs += r.ms; fixedTicks += r.ticks } else { varMs += r.ms; varTicks += r.ticks } }
        }
        if (dev && label == SplitTracker.BLOOD) subRef("watcher.fight", true)?.let { varMs += it.ms; varTicks += it.ticks }
        val kMs = if (varMs > 0) (ref.ms - fixedMs).coerceAtLeast(0).toDouble() / varMs else 1.0
        val kTicks = if (varTicks > 0) (ref.ticks - fixedTicks).coerceAtLeast(0).toDouble() / varTicks else 1.0
        var estMs = ref.ms; var estTicks = ref.ticks
        for (s in subs) {
            val subRef = subRef(s.id, dev) ?: continue
            val shareMs = if (s.id in FIXED_LEN) subRef.ms else Math.round(subRef.ms * kMs)
            val shareTicks = if (s.id in FIXED_LEN) subRef.ticks else Math.round(subRef.ticks * kTicks)
            val stop = s.split.stop ?: now
            val dMs = (stop.realMs - s.split.start.realMs) - shareMs; val dTicks = (stop.tick - s.split.start.tick) - shareTicks
            if (s.split.stop != null) { estMs += dMs; estTicks += dTicks } else { estMs += maxOf(dMs, 0); estTicks += maxOf(dTicks, 0) }
        }
        return Clocks(maxOf(estMs, lenMs), maxOf(estTicks, lenTicks))
    }

    fun lag(splits: List<Split>, now: Stamp): Long {
        var sum = 0L
        for (s in splits) if (s.label != SplitTracker.TERMS) (s.stop ?: now).let { sum += (it.realMs - s.start.realMs) - (it.tick - s.start.tick) * 50L }
        return sum.coerceAtLeast(0)
    }

    fun mss(ms: Long) = (ms.coerceAtLeast(0) / 1000).let { "${it / 60}:${(it % 60).toString().padStart(2, '0')}" }
}
