package com.adm.utils

// Round trips in ms.
class PingSamples {
    private val log = IntArray(KEPT)
    private var count = 0

    @Volatile var newest = 0
        private set
    @Volatile var average = 0
        private set
    @Volatile var lowest = 0
        private set

    val lowestTicks get() = (lowest + 49) / 50

    // Other mods' pings land here too, timed on other clocks (nanoTime, the date): those aren't round trips.
    fun add(now: Long, sent: Long) {
        val ms = now - sent
        if (ms !in 0..MAX_MS) return
        newest = ms.toInt()
        log[count++ % KEPT] = newest
        val averaged = minOf(count, AVERAGED)
        average = (1..averaged).sumOf { log[(count - it) % KEPT] } / averaged
        lowest = (1..minOf(count, KEPT)).minOf { log[(count - it) % KEPT] }
    }

    private companion object {
        // One sample per tick.
        const val KEPT = 40
        const val AVERAGED = 20
        const val MAX_MS = 10_000L
    }
}
