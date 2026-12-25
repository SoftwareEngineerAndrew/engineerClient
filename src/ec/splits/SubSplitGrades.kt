package com.engineerclient.splits

// boss sub split grade colours: 6 bands (COLOURS: dark green..black) from recorded F7 runs, gold = PB, gray = never-varying filler step.
// each step graded on its mechanics' clock: server ticks, except terminal sections (players -> lag counts) on real time. no MC deps (headless tests)
object SubSplitGrades {

    enum class Clock { TICKS, REAL }

    // limits: 5 inclusive upper bounds (dark green..dark red) in t or ms, slower = black; null = filler.
    // floor: fastest recordings allow; faster = missed moment, never a best. fromStart: graded on t since split start (Maxor Lure: tick 1st hit lands, not after laser line).
    // lateAfter: filler that turns dark red once it ends > this t after split start (Necron locks when ARGH missed 1st grid tick)
    class Bands(val clock: Clock, val limits: LongArray?, val floor: Long, val fromStart: Boolean = false, val lateAfter: Long? = null)

    // set by SplitsLook: Color Based Off Time (ADM Splits); off = no grading, split's own colour
    @JvmStatic var byTime: () -> Boolean = { true }

    // Show PB (SplitsLook); off = best not gold, graded normally
    @JvmStatic var showBest: () -> Boolean = { false }

    val COLOURS = listOf("§2", "§a", "§e", "§c", "§4", "§0")
    const val BEST = "§6"
    const val FILLER = "§7"

    private fun ticks(floor: Long, vararg l: Long) = Bands(Clock.TICKS, l, floor)
    private fun real(floor: Long, vararg l: Long) = Bands(Clock.REAL, l, floor)
    private fun filler() = Bands(Clock.TICKS, null, 0)

    // grid step: on time up to onTime, then 1 colour down per step missed
    private fun stepped(clock: Clock, floor: Long, onTime: Long, step: Long, fromStart: Boolean = false) =
        Bands(clock, longArrayOf(onTime, onTime, onTime + step, onTime + 2 * step, onTime + 3 * step), floor, fromStart)

    // key = SubSplitTracker step id. fixed hard-coded, same for everyone. from recorded F7 runs since Hypixel 5 Oct 2026 boss update, timed as
    // SubSplitTracker/SplitTracker do; ranges = recorded min-max. continuous: floor = fastest, then p5/p25/p50/p75/p90.
    // check-grid steps: stepped() by checks missed (percentiles would split identical outcomes); on-time incl 1-2t jitter = dark green
    val BANDS: Map<String, Bands> = mapOf(
        // 1st line -> "handle this": 229-516
        "watcher.dialogue" to ticks(229, 255, 294, 307, 324, 355),
        // "handle this" -> Watcher seen moving: 45-692 (in view); long tail = already moving when seen, so dark red at 200 not p90 455
        "watcher.wait" to ticks(45, 63, 78, 114, 155, 200),
        // pre-boss-update bands: camp now 12-14 named mobs not 19, so 19th player entity ending Camp is often another room's mob, before "handle this".
        // last named mob -> "proven yourself": 0-337 (p5 1, p25 6, p50 10, p75 20, p90 49)
        "watcher.camp" to ticks(485, 520, 560, 600, 640, 670),
        "watcher.clear" to ticks(0, 2, 6, 10, 16, 25),

        // 10t checks: both crystals on s0+81 check -> "charging up" at 107-110 (~half of runs; 107-559 all), then 118-120, 129-130, 138...
        "maxor.crystals" to stepped(Clock.TICKS, 107, 110, 10),
        // 1st hit tick from his 1st line: 124-128 on time (124-752 all)
        "maxor.lure" to stepped(Clock.TICKS, 124, 128, 10, fromStart = true),
        // crystals back, placed, recharged: 83-85 on time (83-580 all), then +10t check (91-105 next cluster)
        "maxor.cooldown" to stepped(Clock.TICKS, 83, 85, 10),
        // 2nd hit -> beacon: 0-655
        "maxor.kill" to ticks(0, 1, 3, 5, 7, 17),
        // almost always 61-63
        "maxor.animation" to filler(),

        // almost always 646-648
        "storm.opening" to filler(),
        // 20t crush checks: 1st at 10-13 (10-412 all)
        "storm.crush1" to stepped(Clock.TICKS, 10, 13, 20),
        // crush -> enraged: 0-32
        "storm.pin" to ticks(0, 1, 2, 3, 6, 14),
        // enraged -> reaches Yellow: 78-478 if flew whole way; crushed near Yellow (0-24) is under floor, never a best
        "storm.flight" to ticks(78, 86, 90, 93, 99, 168),
        // 1st check after reaching Yellow <=20t away: 0-20 (0-371 all)
        "storm.crush2" to stepped(Clock.TICKS, 0, 20, 20),
        // 2nd crush -> death line: 1-41
        "storm.kill" to ticks(1, 2, 3, 5, 18, 24),
        // almost always 60-63
        "storm.animation" to filler(),

        // real time. S1 8.10-37.95 s, S2 6.75-38.75, S3 6.70-26.30, S4 4.45-27.20
        "terms.s1" to real(8100, 8700, 9500, 11000, 13200, 17200),
        "terms.s2" to real(6700, 7700, 9400, 12600, 16100, 21800),
        "terms.s3" to real(6650, 7800, 11400, 13000, 16700, 18800),
        "terms.s4" to real(4450, 5000, 7600, 8800, 12600, 25100),

        // core opening -> all inside: 0-80 (0 is under floor)
        "goldor.leaps" to ticks(7, 9, 15, 21, 29, 43),
        // all in -> Necron 1st line (incl his death's fixed ticks): 77-258
        "goldor.kill" to ticks(77, 85, 96, 108, 124, 134),

        // Necron fight: intro -> sidestep 81-84t; trip back 11-37
        "necron.intro" to filler(),
        "necron.trip1" to ticks(11, 12, 14, 16, 18, 26),
        // ARGH! at 269-273t into fight every run; back at 152-178 before it
        "necron.lock1" to Bands(Clock.TICKS, null, 0, lateAfter = 275),
        // ARGH! -> run end (EXTRA STATS; no end animation): 140-155 on time; dies on 20t check: 161-169 one check late, 271-384 second trip
        "necron.kill" to stepped(Clock.TICKS, 140, 155, 20),

        // run's own splits (ADM's), F7, all but terms in ticks. Open: Mort line -> blood door, 8/14/19/25/32 s; 5 s floor only blocks missed-moment bests
        "split.open" to ticks(100, 160, 280, 380, 500, 640),
        // Blood (camp): Watcher 1st line -> "proven yourself", 907-1370
        // limits below hand-picked, not percentiles
        "split.blood" to ticks(907, 920, 1000, 1100, 1200, 1400),
        // Portal: "proven yourself" -> Maxor line (mostly warp): usually 4.10|4.60 s; 3.1-4.0 if opened early; >9 s (~1/4 runs) if someone late
        "split.portal" to ticks(40, 76, 88, 100, 120, 160),
        // Enter: ADM Boss Entry, Mort -> Maxor line (Open+Blood+Portal): 59.15-162.65 s, median 71.35
        "split.enter" to ticks(1100, 1240, 1400, 1560, 1700, 1900),
        // Maxor 263-1498, Storm 820-1624; perfect ~263-277, ~820-829
        "split.maxor" to ticks(263, 272, 280, 300, 340, 400),
        "split.storm" to ticks(820, 824, 840, 870, 960, 1080),
        // Goldor line -> "The Core entrance is opening!": 34.00-91.80 s; floor below fastest so a new record can still be a best
        "split.terms" to real(25000, 28000, 31000, 37000, 41000, 48000),
        // core opening -> Necron line: 96-269
        "split.goldor" to ticks(96, 100, 126, 140, 160, 180),
        // Necron 1st line -> run end (EXTRA STATS): 409-425 on time, 430-440 one 20t check late, 541-714 later
        "split.necron" to ticks(409, 425, 436, 447, 490, 540),
    )

    // M7's own, from 753 cleared M7 runs since boss update (1 per run however many party members recorded); other M7 steps gold/gray only
    val BANDS_M7: Map<String, Bands> = mapOf(
        // ARGH! -> TNT burst he dies in, on 20t check: 99-104, 118-127, 139-149, 159-170, 180-190 (p25 121, med 141, p75 162); band per check
        "necron.kill" to Bands(Clock.TICKS, longArrayOf(106, 128, 150, 172, 192), 99),
        // his death -> Wither King 1st line (all relics placed + 64-69t he takes to say so): 89 up, p5 101, p25 111, med 121, p75 150, p90 212
        "necron.relics" to ticks(89, 101, 111, 121, 150, 212),
        // Necron 1st line -> Wither King's: 457-1504, p5 482, p25 510, med 533, p75 570, p90 633
        "split.necron" to ticks(457, 482, 510, 533, 570, 633),
        // Wither King 1st line -> run end: 523 up, p5 533, p25 547, med 566, p75 591, p90 623
        "split.dragons" to ticks(523, 533, 547, 566, 591, 623),
    )

    fun bands(id: String, floor: String?): Bands? = when (floor) {
        "F7" -> BANDS[id]
        "M7" -> BANDS_M7[id]
        else -> null
    }

    private fun anyBands(id: String, floor: String?) = bands(id, floor) ?: BANDS[id] ?: BANDS_M7[id]

    // ADM split names (colour stripped) -> ids
    val MAIN_SPLITS = mapOf(
        "Blood Open" to "split.open", "Blood Clear" to "split.blood", "Portal Entry" to "split.portal", "Boss Entry" to "split.enter", "Maxor" to "split.maxor", "Storm" to "split.storm",
        "Terminals" to "split.terms", "Goldor" to "split.goldor", "Necron" to "split.necron",
        // M7 Dragons (ADM's last floor-7 split; F7 never starts it)
        "Cleared" to "split.dragons",
    )

    fun value(id: String, realMs: Long, ticks: Long, fromStartTicks: Long = ticks): Long {
        val b = BANDS[id] ?: return ticks
        return when {
            b.clock == Clock.REAL -> realMs
            b.fromStart || b.lateAfter != null -> fromStartTicks
            else -> ticks
        }
    }

    fun clock(id: String): Clock = BANDS[id]?.clock ?: Clock.TICKS

    // finished value <= best = gold (ties count: it's the run that set it). no bands on floor (off F7; M7 except BANDS_M7): only gold + filler gray, else fallback
    fun colour(id: String, value: Long, finished: Boolean, best: Long?, floor: String?, fallback: String): String {
        if (!byTime()) return fallback
        val banded = bands(id, floor) != null
        val b = anyBands(id, floor) ?: return fallback
        b.lateAfter?.let { return if (finished && value > it) COLOURS[4] else FILLER }
        val limits = b.limits ?: return FILLER
        if (showBest() && finished && best != null && value <= best && value >= b.floor) return BEST
        if (!banded) return fallback
        val i = limits.indexOfFirst { value <= it }
        return COLOURS[if (i < 0) COLOURS.lastIndex else i]
    }

    fun canBeBest(id: String, value: Long, floor: String? = "F7"): Boolean {
        val b = anyBands(id, floor) ?: return false
        return b.limits != null && value >= b.floor
    }

    // config format: "id=value" pairs, comma-separated
    fun parseBests(text: String): MutableMap<String, Long> = HashMap(bestsView(text))

    // parsed once per text instance (splits HUD asks every frame); read-only
    fun bestsView(text: String): Map<String, Long> {
        lastBests?.let { (t, m) -> if (t === text) return m }
        val m = text.split(',').mapNotNull { e ->
            val (k, v) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            v.trim().toLongOrNull()?.let { k.trim() to it }
        }.toMap(HashMap())
        lastBests = text to m
        return m
    }
    @Volatile private var lastBests: Pair<String, Map<String, Long>>? = null

    fun formatBests(bests: Map<String, Long>): String = bests.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
}
