package com.devgineerclient.splits

// Boss sub-split grade colours: 6 bands §2 §a §e §c §4 §0 (slower=black), §6 PB, §7 filler (never varies). MC-free -> headless tests.
// Clock = server ticks, except terminal sections (player-driven, lag counts) = real ms.
object SubSplitGrades {

    enum class Clock { TICKS, REAL }

    // limits: 5 inclusive upper bounds (§2..§4), null = filler. floor: faster = missed moment, never a best. fromStart: graded on t since split start (Maxor Lure = tick of first hit). lateAfter: filler -> §4 once it ends this late (Necron locks when ARGH missed first grid tick).
    class Bands(val clock: Clock, val limits: LongArray?, val floor: Long, val fromStart: Boolean = false, val lateAfter: Long? = null)

    // Odin Splits "Color Based Off Time"/"Show PB", read by [PaceTargets]: byTime off = no grading (split's own colour); showBest off = no gold.
    @JvmStatic var byTime: () -> Boolean = { true }

    @JvmStatic var showBest: () -> Boolean = { false }

    val COLOURS = listOf("§2", "§a", "§e", "§c", "§4", "§0")
    const val BEST = "§6"
    const val FILLER = "§7"

    private fun ticks(floor: Long, vararg l: Long) = Bands(Clock.TICKS, l, floor)
    private fun real(floor: Long, vararg l: Long) = Bands(Clock.REAL, l, floor)
    private fun filler() = Bands(Clock.TICKS, null, 0)

    private fun stepped(clock: Clock, floor: Long, onTime: Long, step: Long, fromStart: Boolean = false) =
        Bands(clock, longArrayOf(onTime, onTime, onTime + step, onTime + 2 * step, onTime + 3 * step), floor, fromStart)

    // Keys = SubSplitTracker step ids. Hard-coded, same for everyone. F7: 500 runs since boss update (Oct 2026), timed as SubSplitTracker/SplitTracker; multi-POV run counted once, uncleared runs count steps reached.
    // Continuous: floor = fastest seen, limits ~p5/p25/p50/p75/p90. Check-grid steps: on-time (incl. 1-2t jitter) = §2, then 1 colour per missed check ([stepped]); percentiles would split identical outcomes.
    val BANDS: Map<String, Bands> = mapOf(
        // First line to "handle this": 230-689.
        "watcher.dialogue" to ticks(230, 261, 290, 303, 322, 344),
        // "handle this" to "proven yourself": the camp, his mobs coming out and dying, 559-2530.
        "watcher.fight" to ticks(559, 616, 674, 712, 752, 804),

        // 10t checks: both crystals on s0+81 check -> "charging up" at 107-110 (~half of runs), then 115-120, 127-131, 138...
        "maxor.crystals" to stepped(Clock.TICKS, 107, 110, 10),
        // First hit tick from his first line: 124-127 on time, 129-131 next, then +10t (139-141, 149-151, 159-161).
        "maxor.lure" to Bands(Clock.TICKS, longArrayOf(127, 131, 141, 151, 161), 124, fromStart = true),
        // Crystals back, placed, charged: 74-86 on time, then +10t checks (89-91, 99-101, 110...).
        "maxor.cooldown" to stepped(Clock.TICKS, 74, 86, 10),
        // Second hit to the beacon: 0-655.
        "maxor.kill" to ticks(0, 1, 3, 4, 7, 12),
        // 60-63 almost always.
        "maxor.animation" to filler(),

        // 646-649 almost always.
        "storm.opening" to filler(),
        // 20-tick crush checks: 10-13 is the first one.
        "storm.crush1" to stepped(Clock.TICKS, 10, 13, 20),
        // Crush to enraged: 0-319.
        "storm.pin" to ticks(0, 1, 2, 5, 16, 27),
        // Enraged -> reaching Yellow: 78-2123 flying whole way; crushed near Yellow (0-24) under floor, never best.
        "storm.flight" to ticks(78, 86, 90, 94, 102, 161),
        // The first check after he reaches Yellow is up to 20 ticks away.
        "storm.crush2" to stepped(Clock.TICKS, 0, 20, 20),
        // Second crush to his death line: 0-763.
        "storm.kill" to ticks(0, 2, 3, 6, 12, 23),
        // 59-63 almost always.
        "storm.animation" to filler(),

        // Real ms. S1 6.95s up, S2 5.10, S3 5.30, S4 3.65. S1 §4 hand-picked: p90 (36s) = runs waiting on someone.
        "terms.s1" to real(6950, 7450, 8600, 9800, 13550, 17200),
        "terms.s2" to real(5100, 7100, 9100, 11700, 14600, 19000),
        "terms.s3" to real(5300, 6600, 8750, 10750, 13350, 16900),
        "terms.s4" to real(3650, 4350, 6650, 8000, 10100, 14450),

        // The core opening to everyone in it: 0-80 (a 0 is under the floor).
        "goldor.leaps" to ticks(7, 9, 15, 21, 29, 43),
        // Everyone in to Necron's first line (his death's fixed ticks included): 73-258.
        "goldor.kill" to ticks(73, 80, 94, 109, 130, 148),

        // Necron's fight: intro to the sidestep 81-84 ticks; the trip back 9-216.
        "necron.intro" to filler(),
        "necron.trip1" to ticks(9, 11, 13, 16, 19, 26),
        // ARGH! is said 269-273 ticks into the fight.
        "necron.lock1" to Bands(Clock.TICKS, null, 0, lateAfter = 275),
        // ARGH! -> run end (EXTRA STATS; F7 no end animation). Dies on 20t check: 139-155 on time, 161-174 +1 check, 182-193 +2.
        "necron.kill" to stepped(Clock.TICKS, 139, 155, 20),

        // Run splits (Odin's), F7, ticks except terminals. Open: Mort line -> blood door; hand-picked 8/14/19/25/32s; 5s floor only blocks missed-moment bests.
        "split.open" to ticks(100, 160, 280, 380, 500, 640),
        // Blood (camp): the Watcher's first line to "proven yourself", 907-1370.
        // Hand-picked from here down, not percentiles.
        "split.blood" to ticks(907, 920, 1000, 1100, 1200, 1400),
        // Portal: "proven yourself" -> Maxor line, mostly warp: usually 4.10/4.60s, 3.1-4.0 if opened early, >9s if someone late.
        "split.portal" to ticks(40, 76, 88, 100, 120, 160),
        // Enter: Odin's Boss Entry, Mort to Maxor's line (Open + Blood + Portal): ~60-160 s, median ~71.
        "split.enter" to ticks(1100, 1240, 1400, 1560, 1700, 1900),
        // Maxor 263-1498, Storm 820-1624: a perfect fight is ~263-277 and ~820-829.
        "split.maxor" to ticks(263, 272, 280, 300, 340, 400),
        "split.storm" to ticks(820, 824, 840, 870, 960, 1080),
        // Goldor line -> "The Core entrance is opening!": ~34-92s; floor below fastest seen so a new record can be best.
        "split.terms" to real(25000, 28000, 31000, 37000, 41000, 48000),
        // The core opening to Necron's line: 96-269.
        "split.goldor" to ticks(96, 100, 126, 140, 160, 180),
        // Necron first line -> run end (EXTRA STATS): 409-425 on time, 430-440 +1 20t check, 541-714 later.
        "split.necron" to ticks(409, 425, 436, 447, 490, 540),
    )

    // Cut from 55 M7 runs; every other step uses F7's bands.
    val BANDS_M7: Map<String, Bands> = mapOf(
        // Crush to enraged: 4-54.
        "storm.pin" to ticks(4, 5, 8, 9, 13, 16),
        // Enraged to reaching Yellow: 83-126 when he flies the whole way.
        "storm.flight" to ticks(78, 83, 87, 90, 92, 102),
        // Second crush to his death line: 4-62.
        "storm.kill" to ticks(4, 5, 7, 10, 17, 26),
        // Real time. S1 7.60 s up, S2 5.70, S3 6.50, S4 4.20.
        "terms.s1" to real(7600, 8150, 8450, 8950, 9900, 12150),
        "terms.s2" to real(5700, 6500, 8400, 9950, 11800, 14900),
        "terms.s3" to real(6500, 6950, 8450, 10200, 12350, 14350),
        "terms.s4" to real(4200, 5050, 6600, 8000, 9400, 10750),
        // Everyone in to Necron's first line: 118-187.
        "goldor.kill" to ticks(118, 123, 134, 139, 147, 157),
        // The trip back to mid: 18-213.
        "necron.trip1" to ticks(18, 19, 24, 26, 32, 41),
        // ARGH! -> TNT burst death, 20t checks: 99-104, 118-127, 139-149, 159-170, 180-190 (753 M7 runs: p25 121, median 141, p75 162). Band per check.
        "necron.kill" to Bands(Clock.TICKS, longArrayOf(106, 128, 150, 172, 192), 99),
        // Death -> Wither King first line (all relics + his 64-69t speech), 753 runs: 89 up, p5 101, p25 111, med 121, p75 150, p90 212.
        "necron.relics" to ticks(89, 101, 111, 121, 150, 212),
        // Storm 822-969, the core opening to Necron's line 134-210.
        "split.storm" to ticks(822, 826, 829, 832, 857, 887),
        "split.goldor" to ticks(134, 144, 153, 157, 166, 180),
        // Necron first line -> Wither King's (753 runs): 457 up, p5 482, p25 510, med 533, p75 570, p90 633.
        "split.necron" to ticks(457, 482, 510, 533, 570, 633),
        // The Wither King's first line to the run's end: 523 up, p5 533, p25 547, median 566, p75 591, p90 623.
        "split.dragons" to ticks(523, 533, 547, 566, 591, 623),
    )

    fun bands(id: String, floor: String?): Bands? = when (floor) {
        "M7" -> BANDS_M7[id] ?: BANDS[id]
        "F7" -> BANDS[id]
        else -> null
    }

    // Odin split names (§ stripped) -> ids.
    val MAIN_SPLITS = mapOf(
        "Blood Open" to "split.open", "Blood Clear" to "split.blood", "Portal Entry" to "split.portal", "Boss Entry" to "split.enter", "Maxor" to "split.maxor", "Storm" to "split.storm",
        "Terminals" to "split.terms", "Goldor" to "split.goldor", "Necron" to "split.necron",
        // M7 Dragons = Odin's last floor 7 split; F7 never starts it.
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

    // Finished value <= best -> gold (tie = the run that set it). Off F7/M7 only gold, filler gray, else fallback.
    fun colour(id: String, value: Long, finished: Boolean, best: Long?, floor: String?, fallback: String): String {
        if (!byTime()) return fallback
        val banded = floor == "F7" || floor == "M7"
        val b = bands(id, floor) ?: BANDS[id] ?: BANDS_M7[id] ?: return fallback
        b.lateAfter?.let { return if (finished && value > it) COLOURS[4] else FILLER }
        val limits = b.limits ?: return FILLER
        if (showBest() && finished && best != null && value <= best && value >= b.floor) return BEST
        if (!banded) return fallback
        val i = limits.indexOfFirst { value <= it }
        return COLOURS[if (i < 0) COLOURS.lastIndex else i]
    }

    fun canBeBest(id: String, value: Long, floor: String? = "F7"): Boolean {
        val b = bands(id, floor) ?: BANDS[id] ?: BANDS_M7[id] ?: return false
        return b.limits != null && value >= b.floor
    }

    // Config format: id=value,id=value.
    fun parseBests(text: String): MutableMap<String, Long> =
        text.split(',').mapNotNull { e ->
            val (k, v) = e.split('=').takeIf { it.size == 2 } ?: return@mapNotNull null
            v.trim().toLongOrNull()?.let { k.trim() to it }
        }.toMap(HashMap())

    fun formatBests(bests: Map<String, Long>): String = bests.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
}
