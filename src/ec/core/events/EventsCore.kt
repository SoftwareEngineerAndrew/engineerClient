package adm.ec.events.core

import adm.ec.AdmMod
import adm.ec.events.PacketEvent
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.LongAdder

interface Event {
    fun postAndCatch(): Boolean {
        EventBus.post(this)
        return this is CancellableEvent && this.isCancelled
    }
}

open class CancellableEvent : Event {
    @Volatile
    var isCancelled: Boolean = false
        private set

    fun cancel() {
        isCancelled = true
    }

    fun uncancel() {
        isCancelled = false
    }
}

object EventPriority {
    const val HIGHEST = 1000
    const val HIGH = 500
    const val NORMAL = 0
    const val LOW = -500
    const val LOWEST = -1000
}

object BusStats {
    const val TICK = 0
    const val RENDER = 1
    const val CHAT = 2
    const val PACKET = 3
    const val OTHER = 4

    val posted = AtomicLong(0L)
    val handled = AtomicLong(0L)
    val errors = AtomicLong(0L)

    @Volatile var enabled: Boolean = false
    @Volatile var activeListeners: Int = 0
    @Volatile var gatedOff: Int = 0
    @Volatile var slowPaths: Long = 0L
    @Volatile var rebuilds: Long = 0L
    @Volatile var positionalLiveSkips: Long = 0L

    val ns = LongArray(5)
    val dispatches = LongArray(5)
    val offNs = Array(5) { LongAdder() }
    val offDispatches = Array(5) { LongAdder() }
    val packetEventsSkipped = LongAdder()
    val gatedByClass = ConcurrentHashMap<String, Int>()

    fun reset() {
        posted.set(0L)
        handled.set(0L)
        errors.set(0L)
        ns.fill(0L)
        dispatches.fill(0L)
        offNs.forEach { it.reset() }
        offDispatches.forEach { it.reset() }
        packetEventsSkipped.reset()
        gatedByClass.clear()
        slowPaths = 0L
        rebuilds = 0L
        positionalLiveSkips = 0L
    }
}

object ChatKeys {
    @Volatile var dispatch: Boolean = true
    @Volatile var shadow: Boolean = false
    @Volatile var reuseScratch: Boolean = true
    @Volatile var lines: Long = 0L
    @Volatile var candidates: Long = 0L
    @Volatile var keyedListenerChecks: Long = 0L
    @Volatile var skipped: Long = 0L
    @Volatile var matchNs: Long = 0L
    @Volatile var shadowMismatches: Long = 0L
    @Volatile var scratchReused: Long = 0L
    @Volatile var scratchBusy: Long = 0L
    @Volatile var scratchOff: Long = 0L

    fun normalize(raw: String): String = raw.trim().lowercase()
    fun prefix(p: String): String = p
    fun exact(vararg keys: String): String = keys.firstOrNull().orEmpty()
    fun exact(keys: Collection<String>): String = keys.firstOrNull().orEmpty()
    fun contains(vararg keys: String): String = keys.firstOrNull().orEmpty()
    fun contains(keys: Collection<String>): String = keys.firstOrNull().orEmpty()
}

object EventReuse {
    @Volatile var enabled: Boolean = true
    @Volatile var reused: Long = 0L
    @Volatile var freshBusy: Long = 0L
    @Volatile var freshOff: Long = 0L
}

class GateState(private val predicate: () -> Boolean) {
    fun isOpen(): Boolean = predicate()

    companion object {
        const val ISLAND_BASE = 8
        const val DUNGEON: Long = 1L shl 0
        const val CLEAR: Long = 1L shl 1
        const val BOSS: Long = 1L shl 2
        const val F7: Long = 1L shl 3
        const val F7_P3: Long = 1L shl 4
        const val F7_P5: Long = 1L shl 5

        @Volatile var enabled: Boolean = true
        @Volatile var positionalLive: Boolean = true
        @Volatile var positionalOnlyRefresh: Boolean = true
        @Volatile var computed: Long = 0L
        @Volatile var changes: Long = 0L
        @Volatile var truthChanges: Long = 0L
        @Volatile var positionalOnlyChanges: Long = 0L
        @Volatile var positionalSkips: Long = 0L
        @Volatile var positionalRefreshesInRefresh: Long = 0L
        @Volatile var driftChecks: Long = 0L
        @Volatile var drifts: Long = 0L
        @Volatile var positionalDrifts: Long = 0L

        @JvmName("setEnabledFlag")
        fun setEnabled(on: Boolean) {
            enabled = on
        }

        @JvmName("setPositionalLiveFlag")
        fun setPositionalLive(on: Boolean) {
            positionalLive = on
        }

        fun checkDrift() {
            driftChecks++
        }

        fun refresh() {
            computed++
        }

        fun onOpened(fn: (Long) -> Unit) {}

        fun describe(mask: Long): String = "0x" + java.lang.Long.toHexString(mask)
    }
}

object PostGuard {
    @PublishedApi
    internal val active = ThreadLocal.withInitial { false }

    @Volatile var enabled: Boolean = true
    @Volatile var counting: Boolean = false
    @Volatile var packetClassCheck: Boolean = true
    private val skippedCount = LongAdder()
    private val skippedMap = ConcurrentHashMap<String, Long>()

    inline fun <T> run(block: () -> T): T {
        val prev = active.get()
        active.set(true)
        try {
            return block()
        } finally {
            active.set(prev)
        }
    }

    fun isPosting(): Boolean = active.get()
    fun skipped(): Long = skippedCount.sum()
    fun skippedByClass(): Map<String, Long> = skippedMap
    @JvmStatic fun wants(clazz: Class<*>): Boolean = EventBus.hasListeners(clazz)
    inline fun <reified T : Event> wants(): Boolean = EventBus.hasListeners(T::class.java)
}

class ListenerEntry(
    val owner: Any,
    val type: Class<*>,
    val priority: Int,
    val ignoreCancelled: Boolean,
    val handler: (Any) -> Unit,
    val filter: ((Any) -> Boolean)? = null,
) {
    @Volatile var active: Boolean = true
}

object EventBus {
    private val byType = ConcurrentHashMap<Class<*>, CopyOnWriteArrayList<ListenerEntry>>()
    private val byOwner = ConcurrentHashMap<Any, CopyOnWriteArrayList<ListenerEntry>>()

    fun subscribe(owner: Any, entry: ListenerEntry) {
        val list = byType.computeIfAbsent(entry.type) { CopyOnWriteArrayList() }
        list.add(entry)
        list.sortByDescending { it.priority }
        byOwner.computeIfAbsent(owner) { CopyOnWriteArrayList() }.add(entry)
    }

    val activeSubscribers: Set<Any> get() = byOwner.keys

    fun subscribe(owner: Any) = subscribeOwner(owner)

    fun unsubscribe(owner: Any) = unsubscribeOwner(owner)

    fun subscribeOwner(owner: Any) {
        byOwner[owner]?.forEach { it.active = true }
    }

    fun unsubscribeOwner(owner: Any) {
        byOwner[owner]?.forEach { it.active = false }
    }

    fun removeOwner(owner: Any) {
        val owned = byOwner.remove(owner) ?: return
        for (entry in owned) {
            byType[entry.type]?.remove(entry)
        }
    }

    fun <T : Event> postAndCatch(event: T): Boolean {
        post(event)
        return event is CancellableEvent && event.isCancelled
    }

    fun <T : Event> post(event: T): T {
        BusStats.posted.incrementAndGet()
        val list = byType[event.javaClass] ?: return event
        val cancellable = event as? CancellableEvent
        for (i in list.indices) {
            val entry = list.getOrNull(i) ?: continue
            if (!entry.active) continue
            if (cancellable != null && cancellable.isCancelled && !entry.ignoreCancelled) continue
            if (entry.filter != null && !entry.filter.invoke(event)) continue
            try {
                entry.handler(event)
                BusStats.handled.incrementAndGet()
            } catch (t: Throwable) {
                BusStats.errors.incrementAndGet()
                AdmMod.logger.error("Event handler failed for {} owned by {}", event.javaClass.simpleName, entry.owner, t)
            }
        }
        return event
    }

    fun hasListeners(type: Class<*>): Boolean = byType[type]?.any { it.active } == true

    fun clear() {
        byType.clear()
        byOwner.clear()
    }
}

object SubscribeWhile {
    private class Rule(
        val owner: Any,
        val onChange: () -> Unit,
        val condition: () -> Boolean,
        var lastState: Boolean,
    )

    private val rules = CopyOnWriteArrayList<Rule>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun add(owner: Any, condition: () -> Boolean) = add(owner, {}, condition)

    fun add(owner: Any, onChange: (() -> Unit)?, onOff: (() -> Unit)?, condition: () -> Boolean) {
        val initial = runCatching(condition).getOrDefault(false)
        val combined: () -> Unit = {
            onChange?.invoke()
            val cur = rules.firstOrNull { it.owner === owner }?.lastState ?: false
            if (!cur) onOff?.invoke()
        }
        rules += Rule(owner, combined, condition, initial)
        if (initial) EventBus.subscribeOwner(owner) else EventBus.unsubscribeOwner(owner)
    }

    fun add(owner: Any, onChange: () -> Unit = {}, condition: () -> Boolean) {
        val initial = runCatching(condition).getOrDefault(false)
        rules += Rule(owner, onChange, condition, initial)
        if (initial) EventBus.subscribeOwner(owner) else EventBus.unsubscribeOwner(owner)
    }

    fun onChanged(fn: () -> Unit) {
        listeners += fn
    }

    fun watch(fn: () -> Unit) = onChanged(fn)

    fun changed() {
        for (rule in rules) {
            val now = runCatching(rule.condition).getOrDefault(false)
            if (now != rule.lastState) {
                rule.lastState = now
                if (now) EventBus.subscribeOwner(rule.owner) else EventBus.unsubscribeOwner(rule.owner)
                runCatching { rule.onChange() }
            }
        }
        for (fn in listeners) runCatching(fn)
    }
}

// --- Ergonomic DSL helpers matching the legacy API shape ---

inline fun <reified T : Event> Any.on(
    priority: Int = EventPriority.NORMAL,
    ignoreCancelled: Boolean = false,
    chat: String? = null,
    gate: Long = 0L,
    noinline handler: T.() -> Unit,
) {
    @Suppress("UNCHECKED_CAST")
    val entry = ListenerEntry(
        owner = this,
        type = T::class.java,
        priority = priority,
        ignoreCancelled = ignoreCancelled,
        filter = if (chat != null) { ev ->
            val msg = when (ev) {
                is adm.ec.events.MessageEvent -> ev.text
                else -> ev.toString()
            }
            msg.startsWith(chat) || msg.contains(chat)
        } else null,
        handler = { handler(it as T) },
    )
    EventBus.subscribe(this, entry)
}

fun Any.listen(
    condition: () -> Boolean,
    onChange: () -> Unit = {},
    register: () -> Unit,
) {
    register()
    SubscribeWhile.add(this, onChange, condition)
}

inline fun <reified T : Event> listen(
    owner: Any = EventBus,
    priority: Int = EventPriority.NORMAL,
    ignoreCancelled: Boolean = false,
    noinline handler: T.() -> Unit,
) {
    @Suppress("UNCHECKED_CAST")
    val entry = ListenerEntry(
        owner = owner,
        type = T::class.java,
        priority = priority,
        ignoreCancelled = ignoreCancelled,
        handler = { handler(it as T) },
    )
    EventBus.subscribe(owner, entry)
}

inline fun <reified P : Any> Any.onReceive(
    priority: Int = EventPriority.NORMAL,
    ignoreCancelled: Boolean = false,
    gate: Long = 0L,
    noinline handler: P.(PacketEvent.Receive) -> Unit,
) {
    val pktClass = P::class.java
    val entry = ListenerEntry(
        owner = this,
        type = PacketEvent.Receive::class.java,
        priority = priority,
        ignoreCancelled = ignoreCancelled,
        filter = { (it as PacketEvent.Receive).packet.let { p -> pktClass.isInstance(p) } },
        handler = {
            @Suppress("UNCHECKED_CAST")
            val ev = it as PacketEvent.Receive
            handler(ev.packet as P, ev)
        },
    )
    EventBus.subscribe(this, entry)
}

inline fun <reified P : Any> Any.onSend(
    priority: Int = EventPriority.NORMAL,
    ignoreCancelled: Boolean = false,
    gate: Long = 0L,
    noinline handler: P.(PacketEvent.Send) -> Unit,
) {
    val pktClass = P::class.java
    val entry = ListenerEntry(
        owner = this,
        type = PacketEvent.Send::class.java,
        priority = priority,
        ignoreCancelled = ignoreCancelled,
        filter = { (it as PacketEvent.Send).packet.let { p -> pktClass.isInstance(p) } },
        handler = {
            @Suppress("UNCHECKED_CAST")
            val ev = it as PacketEvent.Send
            handler(ev.packet as P, ev)
        },
    )
    EventBus.subscribe(this, entry)
}
