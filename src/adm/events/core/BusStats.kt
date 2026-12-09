package com.adm.events.core

import java.util.concurrent.atomic.LongAdder

// Event bus instrumentation (TickEngine overlay + /aeterna prof "tickWave"). Totals are monotonic; readers diff windows.
// Nested posts (an event posted from a handler) are counted inside their parent too.
object BusStats {
    const val TICK = 0
    const val RENDER = 1
    const val PACKET = 2
    const val CHAT = 3
    const val OTHER = 4
    const val COUNT = 5
    val NAMES = arrayOf("tick", "render", "packet", "chat", "other")

    // Client thread (set by EventDispatcher init); null in headless tests.
    @JvmField @Volatile var mainThread: Thread? = null

    // Per-dispatch timing on/off (TickEngine overlay or profiler); off = no nanoTime calls.
    @JvmField @Volatile var enabled = false

    // client-thread dispatches
    @JvmField val ns = LongArray(COUNT)
    @JvmField val dispatches = LongArray(COUNT)
    // other threads (netty)
    @JvmField val offNs = Array(COUNT) { LongAdder() }
    @JvmField val offDispatches = Array(COUNT) { LongAdder() }

    // Rebuild bookkeeping
    @JvmField @Volatile var rebuilds = 0L
    // Active (subscribed) listeners left out by their gate, summed over all event classes, after the last rebuild.
    @JvmField @Volatile var gatedOff = 0
    @JvmField @Volatile var activeListeners = 0
    // event class simple name -> gated off count (last rebuild); for prof JSON
    @Volatile var gatedByClass: Map<String, Int> = emptyMap()
    // dispatches that finished on the live-check slow path (gate epoch changed mid-dispatch or stale invoker)
    @JvmField @Volatile var slowPaths = 0L
    // positional listeners skipped by their live phase check (client thread)
    @JvmField var positionalLiveSkips = 0L
    // packet events not built: no listener for that packet class
    @JvmField val packetEventsSkipped = LongAdder()

    @JvmStatic fun isMain(): Boolean = Thread.currentThread() === mainThread

    @JvmStatic fun record(bucket: Int, dt: Long) {
        if (isMain()) { ns[bucket] += dt; dispatches[bucket]++ }
        else { offNs[bucket].add(dt); offDispatches[bucket].increment() }
    }
}
