package com.adm.events.core

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.LongAdder

// Event allocation policy: a poster builds its event only if a listener would receive it. Dispatch is by exact event
// class and EventBus.post returns at once for a class with no open listener, so skipping the build is exact.
// Usage: `if (PostGuard.wants(X::class.java)) X(...).postAndCatch()` (Java: PostGuard.wants(X.class)).
// A/B: Hook Engine > Skip Unheard Events (off = every poster builds + posts, old behaviour). Thread-safe: posters run on
// the client, render and network threads; skip counts per class are LongAdders (no allocation once the class was seen).
object PostGuard {
    @JvmField @Volatile var enabled = true

    // skip counters run only while Hook Engine HUD or the profiler reads them
    @JvmField @Volatile var counting = false

    private val seen: MutableSet<Class<*>> = ConcurrentHashMap.newKeySet()
    private val skips = object : ClassValue<LongAdder>() {
        override fun computeValue(type: Class<*>): LongAdder = LongAdder().also { seen += type }
    }
    private val total = LongAdder()

    @JvmStatic
    fun wants(eventClass: Class<out Event>): Boolean {
        if (EventBus.hasListeners(eventClass) || !enabled) return true
        if (counting) {
            skips.get(eventClass).increment()
            total.increment()
        }
        return false
    }

    inline fun <reified T : Event> wants(): Boolean = wants(T::class.java)

    // Hook Engine > Skip Unwanted Packet Events (off = an event per packet whenever any packet listener exists)
    @JvmField @Volatile var packetClassCheck = true

    // network hooks: a PacketEvent only if a listener wants this packet's class
    @JvmStatic
    fun wantsPacket(eventClass: Class<out com.adm.events.PacketEvent>, packet: Any): Boolean {
        if (!EventBus.hasListeners(eventClass)) return false
        if (!packetClassCheck || EventBus.wantsPacket(eventClass, packet.javaClass)) return true
        if (counting) BusStats.packetEventsSkipped.increment()
        return false
    }

    @JvmStatic fun skipped(): Long = total.sum()

    // simple class name -> skipped posts while counting (overlay/prof, 2 Hz)
    fun skippedByClass(): Map<String, Long> {
        val out = HashMap<String, Long>()
        for (c in seen) out[c.name.substringAfterLast('.')] = skips.get(c).sum()
        return out
    }
}
