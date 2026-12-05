package com.engineerclient.poi

import java.util.EnumMap

// A wrong highlight sends you leaping to someone who isn't there, worse than none, so this only
// answers when every current reading agrees and has for [settleMs]. One thread (the game's).
class PoiPresence(
    private val shareFreshMs: Long = SHARE_FRESH_MS,
    private val sightFreshMs: Long = SIGHT_FRESH_MS,
    private val settleMs: Long = SETTLE_MS,
) {
    enum class Source(val label: String) { SHARED("shared"), SEEN("seen"), POSE("pose") }

    class Where(val poi: Int, val since: Long, val sureFrom: Long, val sources: Set<Source>)

    private class Reading(val poi: Int, val since: Long, val at: Long)

    private class Entry {
        val readings = EnumMap<Source, Reading>(Source::class.java)
        var seq = -1
    }

    private val book = HashMap<String, Entry>()

    private fun freshFor(s: Source) = if (s == Source.SHARED) shareFreshMs else sightFreshMs

    // After a gap it starts again, as nothing says they stayed; so does a frame whose own time on it
    // is clearly later than the one kept (they stepped off and back on between frames).
    private fun put(e: Entry, s: Source, poi: Int, since: Long, now: Long, ownTime: Boolean = false) {
        val was = e.readings[s]
        val keep = was != null && was.poi == poi && now - was.at <= freshFor(s) && (!ownTime || since - was.since < SHARE_JITTER_MS)
        e.readings[s] = Reading(poi, if (keep) minOf(was.since, since) else since, now)
    }

    // One older than the newest current frame came out of order and is dropped.
    fun shared(name: String, seq: Int, poi: Int, heldMs: Long, now: Long): Boolean {
        val e = book.getOrPut(name) { Entry() }
        val last = e.readings[Source.SHARED]
        if (e.seq >= 0 && last != null && now - last.at <= shareFreshMs && !PoiWire.after(seq, e.seq)) return false
        e.seq = seq
        // Their time on it tops out at 25.5 s: past that it says nothing about when they got there.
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
        // Frames come every 250 ms: this is one lost, plus the link's jitter.
        const val SHARE_FRESH_MS = 700L
        // Taken every tick: a couple missed and they're no longer current.
        const val SIGHT_FRESH_MS = 150L
        const val SETTLE_MS = 250L
        // Tenths rounded down plus link jitter.
        private const val SHARE_JITTER_MS = 200L
    }
}
