package com.engineerclient.poi

import java.util.EnumMap

class PoiPresence(
    private val shareFreshMs: Long = SHARE_FRESH_MS,
    private val sightFreshMs: Long = SIGHT_FRESH_MS,
    private val settleMs: Long = SETTLE_MS,
) {
    enum class Source(val label: String) { SHARED("shared"), SEEN("seen"), POSE("pose") }
    class Where(val poi: Int, val since: Long, val sureFrom: Long, val sources: Set<Source>)
    private class Reading(val poi: Int, val since: Long, val at: Long)
    private class Entry { val readings = EnumMap<Source, Reading>(Source::class.java); var seq = -1 }

    private val book = HashMap<String, Entry>()
    private fun freshFor(s: Source) = if (s == Source.SHARED) shareFreshMs else sightFreshMs

    private fun put(e: Entry, s: Source, poi: Int, since: Long, now: Long, ownTime: Boolean = false) {
        val was = e.readings[s]
        val keep = was != null && was.poi == poi && now - was.at <= freshFor(s) && (!ownTime || since - was.since < SHARE_JITTER_MS)
        e.readings[s] = Reading(poi, if (keep) minOf(was.since, since) else since, now)
    }

    fun shared(name: String, seq: Int, poi: Int, heldMs: Long, now: Long): Boolean {
        val e = book.getOrPut(name) { Entry() }
        val last = e.readings[Source.SHARED]
        if (e.seq >= 0 && last != null && now - last.at <= shareFreshMs && !PoiWire.after(seq, e.seq)) return false
        e.seq = seq
        put(e, Source.SHARED, poi, now - heldMs, now, ownTime = heldMs < PoiWire.MAX_HELD_MS)
        return true
    }

    fun seen(name: String, poi: Int, now: Long, source: Source) {
        require(source != Source.SHARED)
        put(book.getOrPut(name) { Entry() }, source, poi, now, now)
    }

    fun forget(name: String) { book.remove(name) }
    fun clear() = book.clear()
    fun current(name: String, now: Long): Map<Source, Int> =
        book[name]?.readings?.filter { (s, r) -> now - r.at <= freshFor(s) }?.mapValues { it.value.poi } ?: emptyMap()

    fun sureAt(name: String, now: Long): Where? {
        val cur = book[name]?.readings?.filter { (s, r) -> now - r.at <= freshFor(s) } ?: return null
        val poi = cur.values.firstOrNull()?.poi ?: return null
        if (poi == 0 || cur.values.any { it.poi != poi }) return null
        val sureFrom = cur.values.maxOf { it.since } + settleMs
        if (now < sureFrom) return null
        return Where(poi, cur.values.minOf { it.since }, sureFrom, cur.keys.toSet())
    }

    companion object {
        const val SHARE_FRESH_MS = 700L
        const val SIGHT_FRESH_MS = 150L
        const val SETTLE_MS = 250L
        private const val SHARE_JITTER_MS = 200L
    }
}
