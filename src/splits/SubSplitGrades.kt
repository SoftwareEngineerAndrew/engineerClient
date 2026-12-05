package com.engineerclient.splits

// Six bands cut from recorded F7 runs. Steps are graded on server ticks, except terminal sections (players, so lag counts) on real time.
object SubSplitGrades {

    enum class Clock { TICKS, REAL }

    // floor: the fastest the recordings allow; faster is a missed moment, never a best.
    // fromStart: graded from the split's start (Maxor's Lure is about the tick his first hit lands).
    class Bands(val clock: Clock, val limits: LongArray?, val floor: Long, val fromStart: Boolean = false, val lateAfter: Long? = null)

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

    // Cut from recorded F7 runs since Hypixel's 5 Oct 2026 boss update: floor, then p5/p25/p50/p75/p90.
    // Steps locked to a check grid are graded by checks missed, since percentiles would split identical outcomes.
    val BANDS: Map<String, Bands> = mapOf(
        // First line to "handle this": 229-516.
        "watcher.dialogue" to ticks(229, 255, 294, 307, 324, 355),
        // 45-692 with him in view; the long tail is him coming into view already moving, so dark red stops at 200, not p90 455.
        "watcher.wait" to ticks(45, 63, 78, 114, 155, 200),
        // Camp's bands predate the boss update: the camp now has 12-14 named mobs, not 19, so the 19th entity is often another room's mob.
        // Last named mob to "proven yourself" was 0-337.
        "watcher.camp" to ticks(485, 520, 560, 600, 640, 670),
        "watcher.clear" to ticks(0, 2, 6, 10, 16, 25),

        // 10-tick checks: both crystals placed on the s0+81 check make "charging up" at 107-110
        // (about half of runs; 107-559 in all), then 118-120, 129-130, 138...
        "maxor.crystals" to stepped(Clock.TICKS, 107, 110, 10),
        // The first hit's tick (from his first line): 124-128 on time (124-752 in all).
        "maxor.lure" to stepped(Clock.TICKS, 124, 128, 10, fromStart = true),
        // Crystals back, placed and charged again: 83-85 on time (83-580 in all), then a 10-tick
        // check later (91-105 the next cluster).
        "maxor.cooldown" to stepped(Clock.TICKS, 83, 85, 10),
        // Second hit to the beacon: 0-655.
        "maxor.kill" to ticks(0, 1, 3, 5, 7, 17),
        // Almost always 61-63.
        "maxor.animation" to filler(),

        // Almost always 646-648.
        "storm.opening" to filler(),
        // 20-tick crush checks: 10-13 is the first one (10-412 in all).
        "storm.crush1" to stepped(Clock.TICKS, 10, 13, 20),
        // Crush to enraged: 0-32.
        "storm.pin" to ticks(0, 1, 2, 3, 6, 14),
        // Enraged to reaching Yellow: 78-478 when he flew the whole way. Runs where he was crushed
        // near Yellow (0-24) are under the floor, so never a best.
        "storm.flight" to ticks(78, 86, 90, 93, 99, 168),
        // The first check after he reaches Yellow is up to 20 ticks away: 0-20 (0-371 in all).
        "storm.crush2" to stepped(Clock.TICKS, 0, 20, 20),
        // Second crush to his death line: 1-41.
        "storm.kill" to ticks(1, 2, 3, 5, 18, 24),
        // Almost always 60-63.
        "storm.animation" to filler(),

        // Real time. S1 8.10-37.95 s, S2 6.75-38.75 s, S3 6.70-26.30 s, S4 4.45-27.20 s.
        "terms.s1" to real(8100, 8700, 9500, 11000, 13200, 17200),
        "terms.s2" to real(6700, 7700, 9400, 12600, 16100, 21800),
        "terms.s3" to real(6650, 7800, 11400, 13000, 16700, 18800),
        "terms.s4" to real(4450, 5000, 7600, 8800, 12600, 25100),

        // The core opening to everyone in it: 0-80 (a 0 is under the floor).
        "goldor.leaps" to ticks(7, 9, 15, 21, 29, 43),
        // Everyone in to Necron's first line (his death's fixed ticks included): 77-258.
        "goldor.kill" to ticks(77, 85, 96, 108, 124, 134),

        // Necron's fight: intro to the sidestep 81-84 ticks; the trip back 11-37.
        "necron.intro" to filler(),
        "necron.trip1" to ticks(11, 12, 14, 16, 18, 26),
        // ARGH! is said 269-273 ticks into the fight in every run, back at 152-178 before it.
        "necron.lock1" to Bands(Clock.TICKS, null, 0, lateAfter = 275),
        // ARGH! to the run's end (EXTRA STATS; there is no end animation): 140-155 on time - he dies
        // on a 20-tick check, so 161-169 is one check late, 271-384 a second trip.
        "necron.kill" to stepped(Clock.TICKS, 140, 155, 20),

        // The run's own splits (ADM's); Open is 8/14/19/25/32 s and the 5 s floor only keeps a missed moment from being a best.
        "split.open" to ticks(100, 160, 280, 380, 500, 640),
        // Blood (camp): the Watcher's first line to "proven yourself", 907-1370.
        // The limits from here down are hand-picked, not percentiles.
        "split.blood" to ticks(907, 920, 1000, 1100, 1200, 1400),
        // Portal: "proven yourself" to Maxor's line, mostly the warp: usually 4.10 or 4.60 s, 3.1-4.0
        // when it opened early, over 9 s (about a quarter of runs) when someone was late.
        "split.portal" to ticks(40, 76, 88, 100, 120, 160),
        // Enter: ADM's Boss Entry, Mort to Maxor's line (Open + Blood + Portal): 59.15-162.65 s, median 71.35.
        "split.enter" to ticks(1100, 1240, 1400, 1560, 1700, 1900),
        // Maxor 263-1498, Storm 820-1624: a perfect fight is ~263-277 and ~820-829.
        "split.maxor" to ticks(263, 272, 280, 300, 340, 400),
        "split.storm" to ticks(820, 824, 840, 870, 960, 1080),
        // Goldor's line to "The Core entrance is opening!": 34.00-91.80 s. The floor is below
        // the fastest recorded so a faster run than any yet can still set a best.
        "split.terms" to real(25000, 28000, 31000, 37000, 41000, 48000),
        // The core opening to Necron's line: 96-269.
        "split.goldor" to ticks(96, 100, 126, 140, 160, 180),
        // Necron's first line to the run's end (EXTRA STATS): 409-425 on time, 430-440 one 20-tick
        // check late, 541-714 later.
        "split.necron" to ticks(409, 425, 436, 447, 490, 540),
    )

    // M7's own, from 753 cleared M7 runs since the boss update; every other step there is gold and gray only.
    val BANDS_M7: Map<String, Bands> = mapOf(
        // ARGH! to the TNT burst he dies in, on a 20-tick check: 99-104, then 118-127, 139-149,
        // 159-170, 180-190 (p25 121, median 141, p75 162). A band per check.
        "necron.kill" to Bands(Clock.TICKS, longArrayOf(106, 128, 150, 172, 192), 99),
        // His death to the Wither King's first line (every relic placed, plus the 64-69 ticks he takes
        // to say so): 89 up, p5 101, p25 111, median 121, p75 150, p90 212.
        "necron.relics" to ticks(89, 101, 111, 121, 150, 212),
        // Necron's first line to the Wither King's: 457-1504, p5 482, p25 510, median 533, p75 570, p90 633.
        "split.necron" to ticks(457, 482, 510, 533, 570, 633),
        // The Wither King's first line to the run's end: 523 up, p5 533, p25 547, median 566, p75 591, p90 623.
        "split.dragons" to ticks(523, 533, 547, 566, 591, 623),
    )

    fun bands(id: String, floor: String?): Bands? = when (floor) {
        "F7" -> BANDS[id]
        "M7" -> BANDS_M7[id]
        else -> null
    }

    private fun anyBands(id: String, floor: String?) = bands(id, floor) ?: BANDS[id] ?: BANDS_M7[id]

    val MAIN_SPLITS = mapOf(
        "Blood Open" to "split.open", "Blood Clear" to "split.blood", "Portal Entry" to "split.portal", "Boss Entry" to "split.enter", "Maxor" to "split.maxor", "Storm" to "split.storm",
        "Terminals" to "split.terms", "Goldor" to "split.goldor", "Necron" to "split.necron",
        // M7's Dragons (ADM's last floor 7 split; F7 never starts it).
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

    // A best ties count as gold: it is the run that set it.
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

    fun parseBests(text: String): MutableMap<String, Long> = HashMap(bestsView(text))

    // Parsed once per text: the splits HUD asks every frame.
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
