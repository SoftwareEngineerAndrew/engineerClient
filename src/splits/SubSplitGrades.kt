package com.engineerclient.splits

object SubSplitGrades {
    enum class Clock { TICKS, REAL }
    class Bands(val clock: Clock, val limits: LongArray?, val floor: Long, val fromStart: Boolean = false, val lateAfter: Long? = null)

    @JvmStatic var byTime: () -> Boolean = { true }
    @JvmStatic var showBest: () -> Boolean = { false }
    val COLOURS = listOf("§2", "§a", "§e", "§c", "§4", "§0")
    const val BEST = "§6"; const val FILLER = "§7"

    private fun t(floor: Long, vararg l: Long) = Bands(Clock.TICKS, l, floor)
    private fun r(floor: Long, vararg l: Long) = Bands(Clock.REAL, l, floor)
    private fun filler(late: Long? = null) = Bands(Clock.TICKS, null, 0, lateAfter = late)
    private fun grid(floor: Long, onTime: Long, step: Long, fromStart: Boolean = false) =
        Bands(Clock.TICKS, longArrayOf(onTime, onTime, onTime + step, onTime + 2 * step, onTime + 3 * step), floor, fromStart)

    val BANDS: Map<String, Bands> = mapOf(
        "watcher.dialogue" to t(229, 255, 294, 307, 324, 355), "watcher.wait" to t(45, 63, 78, 114, 155, 200),
        "watcher.camp" to t(485, 520, 560, 600, 640, 670), "watcher.clear" to t(0, 2, 6, 10, 16, 25),
        "maxor.crystals" to grid(107, 110, 10), "maxor.lure" to grid(124, 128, 10, true), "maxor.cooldown" to grid(83, 85, 10),
        "maxor.kill" to t(0, 1, 3, 5, 7, 17), "maxor.animation" to filler(), "storm.opening" to filler(), "storm.crush1" to grid(10, 13, 20),
        "storm.pin" to t(0, 1, 2, 3, 6, 14), "storm.flight" to t(78, 86, 90, 93, 99, 168), "storm.crush2" to grid(0, 20, 20),
        "storm.kill" to t(1, 2, 3, 5, 18, 24), "storm.animation" to filler(),
        "terms.s1" to r(8100, 8700, 9500, 11000, 13200, 17200), "terms.s2" to r(6700, 7700, 9400, 12600, 16100, 21800),
        "terms.s3" to r(6650, 7800, 11400, 13000, 16700, 18800), "terms.s4" to r(4450, 5000, 7600, 8800, 12600, 25100),
        "goldor.leaps" to t(7, 9, 15, 21, 29, 43), "goldor.kill" to t(77, 85, 96, 108, 124, 134),
        "necron.intro" to filler(), "necron.trip1" to t(11, 12, 14, 16, 18, 26), "necron.lock1" to filler(275), "necron.kill" to grid(140, 155, 20),
        "split.open" to t(100, 160, 280, 380, 500, 640), "split.blood" to t(907, 920, 1000, 1100, 1200, 1400),
        "split.portal" to t(40, 76, 88, 100, 120, 160), "split.enter" to t(1100, 1240, 1400, 1560, 1700, 1900),
        "split.maxor" to t(263, 272, 280, 300, 340, 400), "split.storm" to t(820, 824, 840, 870, 960, 1080),
        "split.terms" to r(25000, 28000, 31000, 37000, 41000, 48000), "split.goldor" to t(96, 100, 126, 140, 160, 180), "split.necron" to t(409, 425, 436, 447, 490, 540),
    )
    val BANDS_M7: Map<String, Bands> = mapOf(
        "necron.kill" to t(99, 106, 128, 150, 172, 192), "necron.relics" to t(89, 101, 111, 121, 150, 212),
        "split.necron" to t(457, 482, 510, 533, 570, 633), "split.dragons" to t(523, 533, 547, 566, 591, 623),
    )
    private val DEV_BANDS: Map<String, Bands> = mapOf(
        "watcher.dialogue" to t(230, 261, 290, 303, 322, 344), "watcher.fight" to t(559, 616, 674, 712, 752, 804),
        "maxor.lure" to Bands(Clock.TICKS, longArrayOf(127, 131, 141, 151, 161), 124, fromStart = true), "maxor.cooldown" to grid(74, 86, 10),
        "maxor.kill" to t(0, 1, 3, 4, 7, 12), "storm.pin" to t(0, 1, 2, 5, 16, 27), "storm.flight" to t(78, 86, 90, 94, 102, 161),
        "storm.kill" to t(0, 2, 3, 6, 12, 23), "terms.s1" to r(6950, 7450, 8600, 9800, 13550, 17200), "terms.s2" to r(5100, 7100, 9100, 11700, 14600, 19000),
        "terms.s3" to r(5300, 6600, 8750, 10750, 13350, 16900), "terms.s4" to r(3650, 4350, 6650, 8000, 10100, 14450),
        "goldor.kill" to t(73, 80, 94, 109, 130, 148), "necron.trip1" to t(9, 11, 13, 16, 19, 26), "necron.kill" to grid(139, 155, 20),
    )
    private val DEV_BANDS_M7: Map<String, Bands> = mapOf(
        "storm.pin" to t(4, 5, 8, 9, 13, 16), "storm.flight" to t(78, 83, 87, 90, 92, 102), "storm.kill" to t(4, 5, 7, 10, 17, 26),
        "terms.s1" to r(7600, 8150, 8450, 8950, 9900, 12150), "terms.s2" to r(5700, 6500, 8400, 9950, 11800, 14900),
        "terms.s3" to r(6500, 6950, 8450, 10200, 12350, 14350), "terms.s4" to r(4200, 5050, 6600, 8000, 9400, 10750),
        "goldor.kill" to t(118, 123, 134, 139, 147, 157), "necron.trip1" to t(18, 19, 24, 26, 32, 41),
        "split.storm" to t(822, 826, 829, 832, 857, 887), "split.goldor" to t(134, 144, 153, 157, 166, 180),
    )

    fun bands(id: String, floor: String?, dev: Boolean = false) = when (floor) {
        "F7" -> if (dev) DEV_BANDS[id] ?: BANDS[id] else BANDS[id]
        "M7" -> if (dev) DEV_BANDS_M7[id] ?: BANDS_M7[id] ?: DEV_BANDS[id] ?: BANDS[id] else BANDS_M7[id]
        else -> null
    }
    private fun anyBands(id: String, floor: String?, dev: Boolean) =
        bands(id, floor, dev) ?: (if (dev) DEV_BANDS[id] else null) ?: BANDS[id] ?: (if (dev) DEV_BANDS_M7[id] else null) ?: BANDS_M7[id]

    val MAIN_SPLITS = mapOf(
        "Blood Open" to "split.open", "Blood Clear" to "split.blood", "Portal Entry" to "split.portal", "Boss Entry" to "split.enter",
        "Maxor" to "split.maxor", "Storm" to "split.storm", "Terminals" to "split.terms", "Goldor" to "split.goldor", "Necron" to "split.necron", "Cleared" to "split.dragons",
    )

    fun value(id: String, realMs: Long, ticks: Long, fromStartTicks: Long = ticks, dev: Boolean = false): Long {
        val b = (if (dev) DEV_BANDS[id] else null) ?: BANDS[id] ?: return ticks
        return if (b.clock == Clock.REAL) realMs else if (b.fromStart || b.lateAfter != null) fromStartTicks else ticks
    }
    fun clock(id: String) = (DEV_BANDS[id] ?: BANDS[id])?.clock ?: Clock.TICKS

    fun colour(id: String, value: Long, finished: Boolean, best: Long?, floor: String?, fallback: String, dev: Boolean = false): String {
        if (!byTime()) return fallback
        val banded = if (dev) (floor == "F7" || floor == "M7") else bands(id, floor) != null
        val b = anyBands(id, floor, dev) ?: return fallback
        b.lateAfter?.let { return if (finished && value > it) COLOURS[4] else FILLER }
        val limits = b.limits ?: return FILLER
        if (showBest() && finished && best != null && value <= best && value >= b.floor) return BEST
        if (!banded) return fallback
        return COLOURS[limits.indexOfFirst { value <= it }.let { if (it < 0) COLOURS.lastIndex else it }]
    }

    fun canBeBest(id: String, value: Long, floor: String? = "F7", dev: Boolean = false) = anyBands(id, floor, dev)?.let { it.limits != null && value >= it.floor } == true
    fun parseBests(text: String) = HashMap(bestsView(text))
    fun bestsView(text: String): Map<String, Long> {
        lastBests?.let { (t, m) -> if (t == text) return m }
        val m = HashMap<String, Long>()
        if (text.isNotEmpty()) for (e in text.split(',')) { val eq = e.indexOf('='); if (eq > 0) e.substring(eq + 1).trim().toLongOrNull()?.let { m[e.substring(0, eq).trim()] = it } }
        return m.also { lastBests = text to it }
    }
    @Volatile private var lastBests: Pair<String, Map<String, Long>>? = null
    fun formatBests(bests: Map<String, Long>) = bests.entries.sortedBy { it.key }.joinToString(",") { "${it.key}=${it.value}" }
}
