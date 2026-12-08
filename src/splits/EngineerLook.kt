package com.engineerclient.splits

import java.util.Locale

object EngineerLook {
    data class Row(val name: String, val ms: Long, val ticks: Long, val current: Boolean)
    enum class Place { FLOOR7, DUNGEON, OTHER }
    data class Options(val bossEntry: Boolean, val show0: Boolean, val showTicks: Boolean, val enterAfterEntry: Boolean = false, val showPace: Boolean = true, val showLag: Boolean = true)
    data class Line(val label: String, val colour: String, val time: String, val ticks: String?, val graded: Boolean = false)

    val TARGET_SPLITS = listOf("Blood Open", "Blood Clear", "Portal Entry", "Maxor", "Storm", "Terminals", "Goldor", "Necron", "Cleared")
    fun targetLabels(master: Boolean) = listOf("Open", "Blood", "Portal", "Maxor", "Storm", "Terms", "Goldor", "Necron") + if (master) listOf("Dragons") else emptyList()

    private val DUNGEON_NAMES = mapOf("Blood Open" to "§aOpen", "Blood Clear" to "§cBlood", "Portal Entry" to "§dPortal", "Boss Entry" to "§9Enter")
    private val FLOOR7_NAMES = mapOf("Maxor" to "§5Maxor", "Storm" to "§bStorm", "Terminals" to "§6Terms", "Goldor" to "§eGoldor", "Necron" to "§cNecron")
    private const val PACE = "§3Pace"; private const val BOSS_ENTRY = "§9Boss Entry"; private const val LAG = "§8Lag"
    private val CODES = Regex("§."); private fun strip(s: String) = s.replace(CODES, "").trim()

    fun label(coreName: String, place: Place, master: Boolean): String {
        val name = strip(coreName)
        if (place != Place.OTHER) DUNGEON_NAMES[name]?.let { return it }
        if (place == Place.FLOOR7) { FLOOR7_NAMES[name]?.let { return it }; if (name == "Cleared" && master) return "§dDragons" }
        return if (coreName.startsWith("§")) coreName else "§f$coreName"
    }

    fun colourOf(label: String) = if (label.length >= 2 && label[0] == '§') label.take(2) else "§f"

    fun lines(rows: List<Row>, opts: Options, place: Place, master: Boolean, targets: List<Double?>?,
              grade: ((String, Long, Long, Boolean) -> String?)? = null, pace: Pair<Long, Long>? = null, lagMs: Long? = null): List<Line> {
        if (rows.isEmpty()) return emptyList()
        val segs = segments(rows, place, master); val out = ArrayList<Line>(segs.size + 3)
        val cur = segs.indexOfFirst { it.current }; val started = cur >= 0 || rows.any { it.ms > 0 }
        if (opts.showLag && lagMs != null && started) out += Line(LAG, when { lagMs < 1000 -> "§7"; lagMs <= 3000 -> "§e"; else -> "§c" }, SplitFormat.seconds(lagMs), null, graded = true)
        if (opts.showPace && (started || opts.show0 || targets != null)) {
            var ms = 0L; var ticks = 0L
            for (i in segs.indices) {
                val s = segs[i]; val t = targets?.let { TARGET_SPLITS.indexOf(strip(s.name)).takeIf { k -> k >= 0 }?.let { k -> it.getOrNull(k) } }
                val tMs = if (t == null) 0L else Math.round(t * 1000); val tT = if (t == null) 0L else Math.round(t * 20)
                when { !started || (cur >= 0 && i > cur) -> { ms += tMs; ticks += tT }; i == cur -> { ms += maxOf(s.ms, tMs); ticks += maxOf(s.ticks, tT) }; else -> { ms += s.ms; ticks += s.ticks } }
            }
            out += if (pace != null) Line(PACE, "§3", SplitPace.mss(pace.first), SplitPace.mss(pace.second * 50)) else line(PACE, ms, ticks, opts, SplitFormat::minutes)
        }
        for (i in segs.indices) {
            val s = segs[i]
            if (s.ms != 0L || opts.show0) {
                val l = line(label(s.name, place, master), s.ms, s.ticks, opts, SplitFormat::seconds)
                out += grade?.invoke(s.name, s.ms, s.ticks, (cur < 0 || i < cur) && s.ms != 0L)?.let { l.copy(colour = it, graded = true) } ?: l
            }
            val entered = cur > 2 || (cur == -1 && started)
            if (opts.bossEntry && i == 2 && rows.size > 3 && (entered || !opts.enterAfterEntry)) {
                val ms = segs[0].ms + segs[1].ms + segs[2].ms; val ticks = segs[0].ticks + segs[1].ticks + segs[2].ticks
                if (ms != 0L || opts.show0) {
                    val l = line(label(BOSS_ENTRY, place, master), ms, ticks, opts, SplitFormat::minutes)
                    out += grade?.invoke(BOSS_ENTRY, ms, ticks, entered && ms != 0L)?.let { l.copy(colour = it, graded = true) } ?: l
                }
            }
        }
        return out
    }

    fun allLabels(rows: List<Row>, opts: Options, place: Place, master: Boolean) =
        listOfNotNull(PACE.takeIf { opts.showPace }, LAG.takeIf { opts.showLag }) + segments(rows, place, master).map { label(it.name, place, master) } +
            if (opts.bossEntry && rows.size > 3) listOf(label(BOSS_ENTRY, place, master)) else emptyList()

    private fun segments(rows: List<Row>, place: Place, master: Boolean) = rows.dropLast(1).filterNot { place == Place.FLOOR7 && !master && strip(it.name) == "Cleared" }
    private fun line(label: String, ms: Long, ticks: Long, opts: Options, fmt: (Long) -> String) = Line(label, colourOf(label), fmt(ms), if (opts.showTicks) fmt(ticks * 50L) else null)

    private val MINUTES = Regex("""^(\d+)\s*[:m]\s*(\d+(?:\.\d+)?)?\s*s?$"""); private val SECONDS = Regex("""^(\d+(?:\.\d+)?)\s*s?$""")
    fun parseSeconds(text: String): Double? {
        val t = text.trim().lowercase(Locale.ROOT); if (t.isEmpty()) return null
        SECONDS.matchEntire(t)?.let { return it.groupValues[1].toDouble() }
        MINUTES.matchEntire(t)?.let { m -> if (t.contains(':') && m.groupValues[2].isEmpty()) return null; return m.groupValues[1].toDouble() * 60 + m.groupValues[2].ifEmpty { "0" }.toDouble() }
        return null
    }
    fun formatSeconds(s: Double) = String.format(Locale.ROOT, "%.2f", s).trimEnd('0').trimEnd('.')
}
