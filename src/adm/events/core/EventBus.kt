package com.adm.events.core

import com.adm.events.MessageEvent
import com.adm.events.PacketEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.TickEvent
import com.adm.utils.logError
import io.github.aeterna.prof.AeternaProfiler
import net.minecraft.network.protocol.Packet
import net.minecraft.util.profiling.InactiveProfiler
import net.minecraft.util.profiling.Profiler
import java.util.concurrent.ConcurrentHashMap

// Per event class an immutable invoker holds the subscribed listeners whose gate is open (GateState), priority order.
// Rebuilt (copy-on-write, swapped whole: read on the network thread too) on subscribe/unsubscribe/register and on gate
// changes. Handlers are stored as given (no wrapper lambda); packet listeners as (packet, event) -> Unit.
object EventBus {

    private val listenerArrays = HashMap<Class<out Event>, Array<EventListener>>()
    @JvmField
    val activeSubscribers: MutableSet<Any> = ConcurrentHashMap.newKeySet()
    private val subscriberClasses = HashMap<Any, Class<*>>()
    // event classes with >= 1 gated listener: rebuilt on gate change
    private val gatedClasses = HashSet<Class<out Event>>()
    private var seq = 0

    // Read on network thread while toggles rebuild: swap whole, never mutate in place.
    @Volatile
    private var invokers: Map<Class<out Event>, Invoker> = emptyMap()

    init {
        GateState.onChange { _, _ -> rebuildGated() }
    }

    @Synchronized
    fun subscribe(subscriber: Any) {
        if (activeSubscribers.add(subscriber)) {
            subscriberClasses[subscriber] = subscriber.javaClass
            rebuildAffectedCaches(subscriber.javaClass)
        }
    }

    @Synchronized
    fun unsubscribe(subscriber: Any) {
        if (activeSubscribers.remove(subscriber))
            subscriberClasses.remove(subscriber)?.let { rebuildAffectedCaches(it) }
    }

    @JvmStatic
    fun <T : Event> post(event: T) {
        val inv = invokers[event.javaClass] ?: return
        if (!BusStats.enabled) { inv.invoke(event); return }
        val t0 = System.nanoTime()
        try { inv.invoke(event) } finally { BusStats.record(inv.statBucket, System.nanoTime() - t0) }
    }

    @JvmStatic
    fun hasListeners(eventClass: Class<out Event>): Boolean = invokers.containsKey(eventClass)

    // Would a packet event for this packet class reach a listener? The PacketInvoker's own per-class resolution, so
    // skipping the event when false is identical to posting it.
    @JvmStatic
    fun wantsPacket(eventClass: Class<out PacketEvent>, packetClass: Class<*>): Boolean {
        val inv = invokers[eventClass] ?: return false
        return inv !is PacketInvoker || inv.wants(packetClass)
    }

    fun <T : Event> registerListener(
        subscriberClass: Class<*>,
        eventClass: Class<T>,
        priority: Int,
        ignoreCancelled: Boolean,
        handler: (T) -> Unit
    ) = registerListener(subscriberClass, eventClass, priority, ignoreCancelled, 0L, null, handler)

    @Suppress("UNCHECKED_CAST")
    @Synchronized
    fun <T : Event> registerListener(
        subscriberClass: Class<*>,
        eventClass: Class<T>,
        priority: Int,
        ignoreCancelled: Boolean,
        gate: Long,
        chat: ChatKeys?,
        handler: (T) -> Unit
    ) = add(eventClass, listener(subscriberClass, eventClass, priority, ignoreCancelled, null, gate, chat, handler as (Any?) -> Unit, null))

    // Packet listeners: handler(packet, event), only for packetClass (and subclasses).
    @Suppress("UNCHECKED_CAST")
    @Synchronized
    fun <E : PacketEvent> registerListener(
        subscriberClass: Class<*>,
        eventClass: Class<E>,
        priority: Int,
        ignoreCancelled: Boolean,
        packetClass: Class<*>,
        gate: Long,
        handler: (Any?, Any?) -> Unit
    ) = add(eventClass, listener(subscriberClass, eventClass, priority, ignoreCancelled, packetClass, gate, null, null, handler))

    // binary compat: mods built against the (event) -> Unit packet-listener signature
    @Deprecated("use the gated overload", level = DeprecationLevel.HIDDEN)
    @Suppress("UNCHECKED_CAST")
    @Synchronized
    fun <T : Event> registerListener(
        subscriberClass: Class<*>,
        eventClass: Class<T>,
        priority: Int,
        ignoreCancelled: Boolean,
        packetClass: Class<*>?,
        handler: (T) -> Unit
    ) = if (packetClass == null) registerListener(subscriberClass, eventClass, priority, ignoreCancelled, handler)
        else add(eventClass, listener(subscriberClass, eventClass, priority, ignoreCancelled, packetClass, 0L, null, null) { _, e -> handler(e as T) })

    private fun listener(
        subscriberClass: Class<*>, eventClass: Class<out Event>, priority: Int, ignoreCancelled: Boolean, packetClass: Class<*>?,
        gate: Long, chat: ChatKeys?, h1: ((Any?) -> Unit)?, h2: ((Any?, Any?) -> Unit)?
    ): EventListener {
        require(gate and GateState.POSITIONAL == 0L || eventClass == TickEvent.End::class.java || eventClass == RenderExtractEvent::class.java) {
            "positional gate bits (F7 phases) are only refreshed for TickEvent.End and RenderExtractEvent, not ${eventClass.simpleName}"
        }
        require(chat == null || MessageEvent::class.java.isAssignableFrom(eventClass)) { "chat keys only on MessageEvent listeners, not ${eventClass.simpleName}" }
        val name = subscriberClass.simpleName.ifEmpty { subscriberClass.name }
        return EventListener(priority, ignoreCancelled, name, subscriberClass, packetClass, gate, chat, h1, h2, seq++)
    }

    private fun add(eventClass: Class<out Event>, listener: EventListener) {
        val existing = listenerArrays[eventClass] ?: emptyArray()
        // stable: equal priority keeps registration order
        listenerArrays[eventClass] = (existing + listener).sortedWith(compareByDescending<EventListener> { it.priority }.thenBy { it.seq }).toTypedArray()
        if (listener.gate != 0L) gatedClasses += eventClass
        val next = HashMap(invokers)
        rebuildInvoker(next, eventClass, listenerArrays[eventClass]!!, activeClasses())
        publish(next)
    }

    private fun rebuildAffectedCaches(changedClass: Class<*>) {
        val next = HashMap(invokers)
        val active = activeClasses()
        for ((eventClass, listeners) in listenerArrays) {
            if (listeners.any { it.subscriberClass == changedClass }) rebuildInvoker(next, eventClass, listeners, active)
        }
        publish(next)
    }

    @Synchronized
    private fun rebuildGated() {
        if (gatedClasses.isEmpty()) return
        val next = HashMap(invokers)
        val active = activeClasses()
        for (eventClass in gatedClasses) rebuildInvoker(next, eventClass, listenerArrays[eventClass] ?: continue, active)
        publish(next)
    }

    // Full rebuild (A/B toggles that change invoker shape, e.g. chat dispatch).
    @Synchronized
    fun rebuildAll() {
        val next = HashMap<Class<out Event>, Invoker>()
        val active = activeClasses()
        for ((eventClass, listeners) in listenerArrays) rebuildInvoker(next, eventClass, listeners, active)
        publish(next)
    }

    private val gatedCounts = HashMap<Class<out Event>, Int>()
    private val activeCounts = HashMap<Class<out Event>, Int>()

    private fun publish(next: HashMap<Class<out Event>, Invoker>) {
        invokers = next
        BusStats.rebuilds++
        BusStats.gatedOff = gatedCounts.values.sum()
        BusStats.activeListeners = activeCounts.values.sum()
        BusStats.gatedByClass = gatedCounts.filterValues { it > 0 }.mapKeys { it.key.simpleName.ifEmpty { it.key.name } }
    }

    // once per rebuild pass, shared by every invoker it rebuilds
    private fun activeClasses(): Set<Class<*>> = subscriberClasses.values.toHashSet()

    private fun rebuildInvoker(into: HashMap<Class<out Event>, Invoker>, eventClass: Class<out Event>, allListeners: Array<EventListener>, activeClasses: Set<Class<*>>) {
        val active = allListeners.filter { it.subscriberClass in activeClasses }.toTypedArray()
        val epoch = GateState.epoch
        // positional bits are checked live in dispatch: positional listeners stay in the run array
        val mask = if (GateState.positionalLive) GateState.mask or GateState.POSITIONAL else GateState.mask
        val runIdx = ArrayList<Int>()
        for (i in active.indices) if (active[i].passes(mask)) runIdx += i
        val run = Array(runIdx.size) { active[runIdx[it]] }
        activeCounts[eventClass] = active.size
        gatedCounts[eventClass] = active.size - run.size

        val profilerName = "ADM: ${eventClass.simpleName}"
        val bucket = when {
            TickEvent::class.java.isAssignableFrom(eventClass) -> AeternaProfiler.MODULE_BUCKET_TICK
            RenderExtractEvent::class.java.isAssignableFrom(eventClass) -> AeternaProfiler.MODULE_BUCKET_RENDER
            else -> AeternaProfiler.MODULE_BUCKET_EVENT
        }
        val shape = Shape(eventClass, active, run, runIdx.toIntArray(), epoch, bucket, profilerName)
        when {
            run.isEmpty() -> into.remove(eventClass)
            PacketEvent::class.java.isAssignableFrom(eventClass) -> into[eventClass] = PacketInvoker(shape)
            MessageEvent::class.java.isAssignableFrom(eventClass) -> into[eventClass] = ChatInvoker(shape)
            eventClass == TickEvent.End::class.java -> into[eventClass] = TickInvoker(shape)
            eventClass == RenderExtractEvent::class.java -> into[eventClass] = RenderInvoker(shape)
            else -> into[eventClass] = GenericInvoker(shape, BusStats.OTHER)
        }
    }

    class EventListener(
        @JvmField val priority: Int,
        ignoreCancelled: Boolean,
        @JvmField val subscriberName: String,
        @JvmField val subscriberClass: Class<*>,
        @JvmField val packetClass: Class<*>?,
        @JvmField val gate: Long,
        @JvmField val chat: ChatKeys?,
        @JvmField val handler: ((Any?) -> Unit)?,
        @JvmField val packetHandler: ((Any?, Any?) -> Unit)?,
        @JvmField val seq: Int,
    ) {
        @JvmField
        val checkCancelled = ignoreCancelled

        // AeternaProfiler module slot for this listener's subscriber, fetched once per profiling session.
        @JvmField var profSlot: LongArray? = null
        @JvmField var profEpoch: Int = -1

        // Report throwing listener <=1/min, else chat+log spam.
        @Volatile private var lastErrorAt = 0L
        @Volatile private var errorsSince = 0

        fun passes(mask: Long): Boolean = gate == 0L || (gate and mask) != 0L

        @JvmField val positional: Boolean = gate and GateState.POSITIONAL != 0L

        fun call(event: Event) {
            val h = handler
            if (h != null) h(event) else packetHandler!!((event as PacketEvent).packet, event)
        }

        fun failed(t: Throwable, event: Event) {
            val now = System.currentTimeMillis()
            if (lastErrorAt != 0L && now - lastErrorAt < 60_000) { errorsSince++; return }
            val more = if (errorsSince > 0) ", ${errorsSince} more since the last report" else ""
            lastErrorAt = now
            errorsSince = 0
            logError(t, "$subscriberName (${event.javaClass.simpleName})$more")
        }
    }

    // all = subscribed listeners (priority order); run = those whose gate was open at build (epoch); runIdx[i] = run[i]'s index in all.
    internal class Shape(
        @JvmField val eventClass: Class<out Event>,
        @JvmField val all: Array<EventListener>,
        @JvmField val run: Array<EventListener>,
        @JvmField val runIdx: IntArray,
        @JvmField val builtEpoch: Int,
        @JvmField val bucket: Int,
        @JvmField val profilerName: String,
    )

    abstract class Invoker internal constructor(@JvmField internal val shape: Shape, @JvmField val statBucket: Int) {
        abstract fun invoke(event: Event)
    }

    // Separate classes per hot event kind so the JIT profiles each dispatch loop on its own (the loop is inlined into each).
    private class TickInvoker(shape: Shape) : Invoker(shape, BusStats.TICK) {
        override fun invoke(event: Event) = dispatch(shape, event, null)
    }

    private class RenderInvoker(shape: Shape) : Invoker(shape, BusStats.RENDER) {
        override fun invoke(event: Event) = dispatch(shape, event, null)
    }

    private class GenericInvoker(shape: Shape, bucket: Int) : Invoker(shape, bucket) {
        override fun invoke(event: Event) = dispatch(shape, event, null)
    }

    private class PacketSubInvoker(shape: Shape) : Invoker(shape, BusStats.PACKET) {
        override fun invoke(event: Event) = dispatch(shape, event, null)
    }

    // Per packet class: own listeners + any-packet listeners, original order kept.
    private class PacketInvoker(shape: Shape) : Invoker(shape, BusStats.PACKET) {
        private val byClass = ConcurrentHashMap<Class<*>, Invoker?>()
        private val none = PacketSubInvoker(Shape(shape.eventClass, emptyArray(), emptyArray(), IntArray(0), shape.builtEpoch, shape.bucket, shape.profilerName))

        override fun invoke(event: Event) {
            val packetClass = (event as PacketEvent).packet.javaClass
            val sub = byClass[packetClass] ?: resolve(packetClass)
            if (sub !== none) sub.invoke(event)
        }

        fun wants(packetClass: Class<*>): Boolean = (byClass[packetClass] ?: resolve(packetClass)) !== none

        private fun resolve(packetClass: Class<*>): Invoker {
            fun ok(l: EventListener) = l.packetClass == null || l.packetClass.isAssignableFrom(packetClass)
            val s = shape
            val all = s.all.filter(::ok).toTypedArray()
            val runIdx = ArrayList<Int>()
            for (i in all.indices) if (all[i] in s.run) runIdx += i
            val invoker = if (all.isEmpty()) none
            else PacketSubInvoker(Shape(s.eventClass, all, Array(runIdx.size) { all[runIdx[it]] }, runIdx.toIntArray(), s.builtEpoch, s.bucket, s.profilerName))
            byClass[packetClass] = invoker
            return invoker
        }
    }

    // MessageEvent: keyed listeners only for lines matching their ChatKeys (ChatKeys.dispatch); others always.
    private class ChatInvoker(shape: Shape) : Invoker(shape, BusStats.CHAT) {
        // keyIdx[i] for all[i]: index into matcher keys, -1 = unkeyed
        private val keyIdx: IntArray
        private val matcher: ChatMatcher?
        // per-line candidate bits + filter, reused (client thread, not nested); a nested/off-thread line gets its own
        private val scratch: LongArray
        private val scratchFilter: Filter
        private var scratchInUse = false

        init {
            val keys = ArrayList<ChatKeys>()
            keyIdx = IntArray(shape.all.size) { i -> shape.all[i].chat?.let { keys += it; keys.size - 1 } ?: -1 }
            matcher = if (keys.isEmpty()) null else ChatMatcher(keys)
            scratch = LongArray(matcher?.words ?: 0)
            scratchFilter = Filter(keyIdx, scratch)
        }

        override fun invoke(event: Event) {
            val m = matcher
            ChatKeys.lines++
            if (m == null || !ChatKeys.dispatch) { dispatch(shape, event, null); return }
            val reuse = ChatKeys.reuseScratch && !scratchInUse && BusStats.isMain()
            if (!reuse) { if (ChatKeys.reuseScratch) ChatKeys.scratchBusy++ else ChatKeys.scratchOff++; keyed(event, m, LongArray(m.words), null); return }
            ChatKeys.scratchReused++
            scratchInUse = true
            try {
                java.util.Arrays.fill(scratch, 0L)
                keyed(event, m, scratch, scratchFilter)
            } finally {
                scratchInUse = false
            }
        }

        // filter: the reused one over cand, or null = build one (fresh cand)
        private fun keyed(event: Event, m: ChatMatcher, cand: LongArray, filter: Filter?) {
            val line = (event as MessageEvent).message
            val t0 = System.nanoTime()
            m.match(line, cand)
            ChatKeys.matchNs += System.nanoTime() - t0
            var keyed = 0; var hit = 0
            for (k in keyIdx) if (k >= 0) { keyed++; if (cand[k ushr 6] and (1L shl (k and 63)) != 0L) hit++ }
            ChatKeys.keyedListenerChecks += keyed
            ChatKeys.candidates += hit
            ChatKeys.skipped += keyed - hit
            if (ChatKeys.shadow) {
                // old path: everyone runs; keys checked against each listener's verify()
                for (i in shape.all.indices) {
                    val k = keyIdx[i]
                    if (k < 0 || cand[k ushr 6] and (1L shl (k and 63)) != 0L) continue
                    val v = shape.all[i].chat?.verify ?: continue
                    if (try { v(line) } catch (_: Throwable) { false }) {
                        ChatKeys.shadowMismatches++
                        if (ChatKeys.shadowMismatches <= 50) {
                            ChatKeys.lastMismatch = "${shape.all[i].subscriberName}: $line"
                            org.slf4j.LoggerFactory.getLogger("engineerclient").warn("[TickWave][ChatShadow] keys missed listener={} line={}", shape.all[i].subscriberName, line)
                        }
                    }
                }
                dispatch(shape, event, null)
                return
            }
            dispatch(shape, event, filter ?: Filter(keyIdx, cand))
        }
    }

    internal class Filter(@JvmField val keyIdx: IntArray, @JvmField val cand: LongArray) {
        // allIndex: index into shape.all
        fun skips(allIndex: Int): Boolean {
            val k = keyIdx[allIndex]
            return k >= 0 && cand[k ushr 6] and (1L shl (k and 63)) == 0L
        }
    }
}

// Dispatch loop, inlined into each invoker class. Exact vs. live gate checks: runs `run` (gates open at build); if the gate
// epoch moves (a handler changed a gate input, or this invoker is stale) the rest of `all` is walked checking gates live.
@Suppress("NOTHING_TO_INLINE")
private inline fun dispatch(s: EventBus.Shape, event: Event, filter: EventBus.Filter?) {
    val profiler = if (BusStats.mainThread != null) Profiler.get() else InactiveProfiler.INSTANCE
    if (profiler !== InactiveProfiler.INSTANCE) { profiled(s, event, filter, profiler); return }
    val ep = GateState.epoch
    if (ep != s.builtEpoch) { slowFrom(s, event, 0, filter); return }
    val cancellable = event as? CancellableEvent
    val run = s.run
    val timing = AeternaProfiler.active && BusStats.isMain()
    var t = if (timing) System.nanoTime() else 0L
    for (i in run.indices) {
        val l = run[i]
        if (l.positional && !l.passes(GateState.mask)) { BusStats.positionalLiveSkips++; continue }
        if (filter != null && filter.skips(s.runIdx[i])) continue
        if (cancellable != null && l.checkCancelled && cancellable.isCancelled) continue
        try {
            l.call(event)
        } catch (th: Throwable) {
            l.failed(th, event)
        }
        if (timing) { val n = System.nanoTime(); recordProf(l, n - t, s.bucket); t = n }
        if (GateState.epoch != ep) { slowFrom(s, event, s.runIdx[i] + 1, filter); return }
    }
}

private fun recordProf(l: EventBus.EventListener, ns: Long, bucket: Int) {
    val epoch = AeternaProfiler.sessionEpoch()
    var slot = l.profSlot
    if (l.profEpoch != epoch || slot == null) {
        slot = AeternaProfiler.moduleSlot(l.subscriberClass)
        l.profSlot = slot
        l.profEpoch = epoch
    }
    AeternaProfiler.addModuleNs(slot, ns, bucket)
    if (bucket == AeternaProfiler.MODULE_BUCKET_TICK) AeternaProfiler.noteTickNs(l.subscriberClass, ns)
}

private fun slowFrom(s: EventBus.Shape, event: Event, from: Int, filter: EventBus.Filter?) {
    BusStats.slowPaths++
    val cancellable = event as? CancellableEvent
    val all = s.all
    val timing = AeternaProfiler.active && BusStats.isMain()
    var t = if (timing) System.nanoTime() else 0L
    for (i in from until all.size) {
        val l = all[i]
        if (!l.passes(GateState.mask)) continue
        if (filter != null && filter.skips(i)) continue
        if (cancellable != null && l.checkCancelled && cancellable.isCancelled) continue
        try {
            l.call(event)
        } catch (th: Throwable) {
            l.failed(th, event)
        }
        if (timing) { val n = System.nanoTime(); recordProf(l, n - t, s.bucket); t = n }
    }
}

private fun profiled(s: EventBus.Shape, event: Event, filter: EventBus.Filter?, profiler: net.minecraft.util.profiling.ProfilerFiller) {
    val cancellable = event as? CancellableEvent
    profiler.push(s.profilerName)
    try {
        val all = s.all
        for (i in all.indices) {
            val l = all[i]
            if (!l.passes(GateState.mask)) continue
            if (filter != null && filter.skips(i)) continue
            if (cancellable != null && l.checkCancelled && cancellable.isCancelled) continue
            profiler.push(l.subscriberName)
            try {
                l.call(event)
            } catch (t: Throwable) {
                l.failed(t, event)
            } finally {
                profiler.pop()
            }
        }
    } finally {
        profiler.pop()
    }
}

// gate: GateState bits; the listener is off the bus while all are off (contract: its guard implies the gate). chat: see ChatKeys.
inline fun <reified T : Event> Any.on(
    priority: Int = 0,
    ignoreCancelled: Boolean = false,
    gate: Long = 0L,
    chat: ChatKeys? = null,
    noinline handler: T.() -> Unit
) = EventBus.registerListener(this.javaClass, T::class.java, priority, ignoreCancelled, gate, chat, handler)

@Suppress("UNCHECKED_CAST")
inline fun <reified P : Packet<*>> Any.onReceive(
    priority: Int = 0,
    ignoreCancelled: Boolean = false,
    gate: Long = 0L,
    noinline handler: P.(PacketEvent.Receive) -> Unit
) = EventBus.registerListener(this.javaClass, PacketEvent.Receive::class.java, priority, ignoreCancelled, P::class.java, gate, handler as (Any?, Any?) -> Unit)

@Suppress("UNCHECKED_CAST")
inline fun <reified P : Packet<*>> Any.onSend(
    priority: Int = 0,
    ignoreCancelled: Boolean = false,
    gate: Long = 0L,
    noinline handler: P.(PacketEvent.Send) -> Unit
) = EventBus.registerListener(this.javaClass, PacketEvent.Send::class.java, priority, ignoreCancelled, P::class.java, gate, handler as (Any?, Any?) -> Unit)
