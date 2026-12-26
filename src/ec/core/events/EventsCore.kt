package adm.ec.events.core

import adm.ec.AdmMod
import adm.ec.events.PacketEvent
import java.lang.reflect.Modifier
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
    private fun encodeExact(keys: Array<out String>): String = when (keys.size) {
        0 -> ""
        else -> "\u0001" + keys.joinToString("\u0000")
    }
    private fun encodeExact(keys: Collection<String>): String = when (keys.size) {
        0 -> ""
        else -> "\u0001" + keys.joinToString("\u0000")
    }
    private fun encodeContains(keys: Array<out String>): String = when (keys.size) {
        0 -> ""
        1 -> keys[0]
        else -> "\u0000" + keys.joinToString("\u0000")
    }
    private fun encodeContains(keys: Collection<String>): String = when (keys.size) {
        0 -> ""
        1 -> keys.first()
        else -> "\u0000" + keys.joinToString("\u0000")
    }
    fun exact(vararg keys: String): String = encodeExact(keys)
    fun exact(keys: Collection<String>): String = encodeExact(keys)
    fun contains(vararg keys: String): String = encodeContains(keys)
    fun contains(keys: Collection<String>): String = encodeContains(keys)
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

        private val openListeners = CopyOnWriteArrayList<(Long) -> Unit>()

        @JvmName("setEnabledFlag")
        fun setEnabled(on: Boolean) {
            if (enabled == on) return
            enabled = on
            EventBus.rebuild()
        }

        @JvmName("setPositionalLiveFlag")
        fun setPositionalLive(on: Boolean) {
            positionalLive = on
        }

        fun checkDrift() {
            driftChecks++
        }

        internal fun setMaskForTest(mask: Long) {
            applyMask(mask)
        }

        private fun applyMask(mask: Long) {
            val prev = computed
            if (mask == prev) return
            val opened = mask and prev.inv()
            computed = mask
            changes++
            truthChanges++
            EventBus.rebuild()
            if (opened != 0L) {
                for (fn in openListeners) {
                    runCatching { fn(opened) }
                }
            }
        }

        fun refresh() {
            val sim = runCatching { com.engineerclient.p3sim.P3Sim.inSim }.getOrDefault(false)
            val inDungeon = adm.line.Core.inDungeon || sim
            var mask = 0L
            if (inDungeon) {
                mask = mask or DUNGEON
                val inBoss = sim || adm.line.Run.reached("boss")
                mask = mask or if (inBoss) BOSS else CLEAR
                val floor = adm.line.Run.floor
                if (sim || floor == "F7" || floor == "M7") {
                    mask = mask or F7
                    val phase = adm.line.Run.phase
                    if (sim || phase == "terms" || phase == "goldor") mask = mask or F7_P3
                    if (phase == "dragons") mask = mask or F7_P5
                }
            }
            val areaOrd = adm.ec.skyblock.LocationUtils.currentArea.ordinal
            if (areaOrd in 0..55) {
                mask = mask or (1L shl (ISLAND_BASE + areaOrd))
            }
            applyMask(mask)
        }

        fun onOpened(fn: (Long) -> Unit) {
            openListeners += fn
        }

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
    val gate: Long = 0L,
    val packetClass: Class<*>? = null,
) {
    @Volatile var active: Boolean = true
}

object EventBus {
    private val EMPTY_ENTRIES = emptyArray<ListenerEntry>()
    private val allByType = HashMap<Class<*>, ArrayList<ListenerEntry>>()
    private val byOwner = HashMap<Any, ArrayList<ListenerEntry>>()

    @Volatile private var liveByType: Map<Class<*>, Array<ListenerEntry>> = emptyMap()
    @Volatile private var liveReceiveExact: Map<Class<*>, Array<ListenerEntry>> = emptyMap()
    @Volatile private var liveReceiveSuper: Array<ListenerEntry> = EMPTY_ENTRIES
    @Volatile private var liveSendExact: Map<Class<*>, Array<ListenerEntry>> = emptyMap()
    @Volatile private var liveSendSuper: Array<ListenerEntry> = EMPTY_ENTRIES

    private fun isExactPacketClass(pc: Class<*>): Boolean =
        !pc.isInterface && !Modifier.isAbstract(pc.modifiers) && pc !== Any::class.java

    private fun passesGate(entry: ListenerEntry, gateMask: Long): Boolean =
        !GateState.enabled || entry.gate == 0L || (gateMask and entry.gate) == entry.gate

    @Synchronized
    fun rebuild() {
        val gateMask = GateState.computed
        val nextByType = HashMap<Class<*>, Array<ListenerEntry>>(allByType.size)
        val recvExact = HashMap<Class<*>, MutableList<ListenerEntry>>()
        val recvSuper = ArrayList<ListenerEntry>()
        val sendExact = HashMap<Class<*>, MutableList<ListenerEntry>>()
        val sendSuper = ArrayList<ListenerEntry>()

        for ((type, list) in allByType) {
            if (type === PacketEvent.Receive::class.java) {
                for (e in list) {
                    if (!e.active || !passesGate(e, gateMask)) continue
                    val pc = e.packetClass
                    if (pc != null && isExactPacketClass(pc)) {
                        recvExact.computeIfAbsent(pc) { ArrayList() }.add(e)
                    } else {
                        recvSuper.add(e)
                    }
                }
            } else if (type === PacketEvent.Send::class.java) {
                for (e in list) {
                    if (!e.active || !passesGate(e, gateMask)) continue
                    val pc = e.packetClass
                    if (pc != null && isExactPacketClass(pc)) {
                        sendExact.computeIfAbsent(pc) { ArrayList() }.add(e)
                    } else {
                        sendSuper.add(e)
                    }
                }
            } else {
                val active = list.filter { it.active && passesGate(it, gateMask) }
                if (active.isNotEmpty()) {
                    nextByType[type] = active.sortedByDescending { it.priority }.toTypedArray()
                }
            }
        }

        val recvExactArr = HashMap<Class<*>, Array<ListenerEntry>>(recvExact.size)
        for ((k, v) in recvExact) recvExactArr[k] = v.sortedByDescending { it.priority }.toTypedArray()
        val sendExactArr = HashMap<Class<*>, Array<ListenerEntry>>(sendExact.size)
        for ((k, v) in sendExact) sendExactArr[k] = v.sortedByDescending { it.priority }.toTypedArray()

        liveByType = nextByType
        liveReceiveExact = recvExactArr
        liveReceiveSuper = if (recvSuper.isEmpty()) EMPTY_ENTRIES else recvSuper.sortedByDescending { it.priority }.toTypedArray()
        liveSendExact = sendExactArr
        liveSendSuper = if (sendSuper.isEmpty()) EMPTY_ENTRIES else sendSuper.sortedByDescending { it.priority }.toTypedArray()
        BusStats.rebuilds++
    }

    @Synchronized
    fun subscribe(owner: Any, entry: ListenerEntry) {
        allByType.computeIfAbsent(entry.type) { ArrayList() }.add(entry)
        byOwner.computeIfAbsent(owner) { ArrayList() }.add(entry)
        rebuild()
    }

    val activeSubscribers: Set<Any>
        @Synchronized get() = byOwner.entries.filter { (_, list) -> list.any { it.active } }.mapTo(HashSet()) { it.key }

    fun subscribe(owner: Any) = subscribeOwner(owner)

    fun unsubscribe(owner: Any) = unsubscribeOwner(owner)

    @Synchronized
    fun subscribeOwner(owner: Any) {
        val owned = byOwner[owner] ?: return
        var changed = false
        for (e in owned) {
            if (!e.active) {
                e.active = true
                changed = true
            }
        }
        if (changed) rebuild()
    }

    @Synchronized
    fun unsubscribeOwner(owner: Any) {
        val owned = byOwner[owner] ?: return
        var changed = false
        for (e in owned) {
            if (e.active) {
                e.active = false
                changed = true
            }
        }
        if (changed) rebuild()
    }

    @Synchronized
    fun removeOwner(owner: Any) {
        val owned = byOwner.remove(owner) ?: return
        for (entry in owned) {
            val list = allByType[entry.type]
            if (list != null) {
                list.remove(entry)
                if (list.isEmpty()) allByType.remove(entry.type)
            }
        }
        rebuild()
    }

    fun <T : Event> postAndCatch(event: T): Boolean {
        post(event)
        return event is CancellableEvent && event.isCancelled
    }

    @JvmStatic
    fun wantsReceivePacket(packet: net.minecraft.network.protocol.Packet<*>): Boolean {
        if (liveReceiveExact.containsKey(packet.javaClass) || liveReceiveSuper.isNotEmpty()) return true
        if (packet is net.minecraft.network.protocol.game.ClientboundBundlePacket) {
            for (sub in packet.subPackets()) {
                if (wantsReceivePacket(sub)) return true
            }
        }
        return false
    }

    @JvmStatic
    fun wantsSendPacket(packet: net.minecraft.network.protocol.Packet<*>): Boolean =
        liveSendExact.containsKey(packet.javaClass) || liveSendSuper.isNotEmpty()

    private fun dispatchMerged(
        event: CancellableEvent,
        exact: Array<ListenerEntry>?,
        supers: Array<ListenerEntry>,
    ): Boolean {
        val stats = BusStats.enabled
        if (stats) BusStats.posted.incrementAndGet()
        if (exact == null || exact.isEmpty()) {
            for (i in supers.indices) {
                val entry = supers[i]
                if (!entry.active) continue
                if (event.isCancelled && !entry.ignoreCancelled) continue
                val f = entry.filter
                if (f != null && !f(event)) continue
                invokeEntry(entry, event, stats)
            }
            return event.isCancelled
        }
        if (supers.isEmpty()) {
            for (i in exact.indices) {
                val entry = exact[i]
                if (!entry.active) continue
                if (event.isCancelled && !entry.ignoreCancelled) continue
                val f = entry.filter
                if (f != null && !f(event)) continue
                invokeEntry(entry, event, stats)
            }
            return event.isCancelled
        }
        // Merge-iterate both pre-sorted arrays in descending priority order without allocating.
        var ei = 0
        var si = 0
        while (ei < exact.size || si < supers.size) {
            val pickExact = when {
                si >= supers.size -> true
                ei >= exact.size -> false
                else -> exact[ei].priority >= supers[si].priority
            }
            val entry = if (pickExact) exact[ei++] else supers[si++]
            if (!entry.active) continue
            if (event.isCancelled && !entry.ignoreCancelled) continue
            val f = entry.filter
            if (f != null && !f(event)) continue
            invokeEntry(entry, event, stats)
        }
        return event.isCancelled
    }

    private fun invokeEntry(entry: ListenerEntry, event: Event, stats: Boolean) {
        try {
            entry.handler(event)
            if (stats) BusStats.handled.incrementAndGet()
        } catch (t: Throwable) {
            BusStats.errors.incrementAndGet()
            AdmMod.logger.error("Event handler failed for {} owned by {}", event.javaClass.simpleName, entry.owner, t)
        }
    }

    @JvmStatic
    fun postPacketReceive(packet: net.minecraft.network.protocol.Packet<*>): Boolean {
        val exact = liveReceiveExact[packet.javaClass]
        val supers = liveReceiveSuper
        var cancelled = false
        if ((exact != null && exact.isNotEmpty()) || supers.isNotEmpty()) {
            cancelled = dispatchMerged(PacketEvent.Receive(packet), exact, supers)
        } else if (BusStats.enabled) {
            BusStats.packetEventsSkipped.increment()
        }
        if (!cancelled && packet is net.minecraft.network.protocol.game.ClientboundBundlePacket) {
            for (sub in packet.subPackets()) {
                postPacketReceive(sub)
            }
        }
        return cancelled
    }

    @JvmStatic
    fun postPacketSend(packet: net.minecraft.network.protocol.Packet<*>): Boolean {
        val exact = liveSendExact[packet.javaClass]
        val supers = liveSendSuper
        if ((exact == null || exact.isEmpty()) && supers.isEmpty()) {
            if (BusStats.enabled) BusStats.packetEventsSkipped.increment()
            return false
        }
        return dispatchMerged(PacketEvent.Send(packet), exact, supers)
    }

    fun <T : Event> post(event: T): T {
        if (event is PacketEvent.Receive) {
            dispatchMerged(event, liveReceiveExact[event.packet.javaClass], liveReceiveSuper)
            return event
        }
        if (event is PacketEvent.Send) {
            dispatchMerged(event, liveSendExact[event.packet.javaClass], liveSendSuper)
            return event
        }
        val stats = BusStats.enabled
        if (stats) BusStats.posted.incrementAndGet()
        val arr = liveByType[event.javaClass] ?: return event
        val cancellable = event as? CancellableEvent
        for (i in arr.indices) {
            val entry = arr[i]
            if (!entry.active) continue
            if (cancellable != null && cancellable.isCancelled && !entry.ignoreCancelled) continue
            val f = entry.filter
            if (f != null && !f(event)) continue
            invokeEntry(entry, event, stats)
        }
        return event
    }

    fun hasListeners(type: Class<*>): Boolean = when (type) {
        PacketEvent.Receive::class.java -> liveReceiveExact.isNotEmpty() || liveReceiveSuper.isNotEmpty()
        PacketEvent.Send::class.java -> liveSendExact.isNotEmpty() || liveSendSuper.isNotEmpty()
        else -> liveByType.containsKey(type)
    }

    @Synchronized
    fun clear() {
        allByType.clear()
        byOwner.clear()
        rebuild()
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

    private fun syncOwner(owner: Any) {
        val anyActive = rules.any { it.owner === owner && it.lastState }
        if (anyActive) EventBus.subscribeOwner(owner) else EventBus.unsubscribeOwner(owner)
    }

    fun add(owner: Any, onChange: (() -> Unit)?, onOff: (() -> Unit)?, condition: () -> Boolean) {
        val initial = runCatching(condition).getOrDefault(false)
        lateinit var rule: Rule
        val combined: () -> Unit = {
            onChange?.invoke()
            if (!rule.lastState) onOff?.invoke()
        }
        rule = Rule(owner, combined, condition, initial)
        rules += rule
        syncOwner(owner)
    }

    fun add(owner: Any, onChange: () -> Unit = {}, condition: () -> Boolean) {
        val initial = runCatching(condition).getOrDefault(false)
        rules += Rule(owner, onChange, condition, initial)
        syncOwner(owner)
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
                syncOwner(rule.owner)
                runCatching { rule.onChange() }
            }
        }
        for (fn in listeners) runCatching(fn)
        runCatching { io.github.aeterna.gui.HudVersions.settingsChanged() }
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
        filter = if (!chat.isNullOrEmpty()) {
            when (chat[0]) {
                '\u0001' -> {
                    val keys = chat.substring(1).split('\u0000').filter { it.isNotEmpty() }
                    if (keys.isEmpty()) null else { ev ->
                        val msg = if (ev is adm.ec.events.MessageEvent) ev.text else ev.toString()
                        keys.any { k -> msg == k }
                    }
                }
                '\u0000' -> {
                    val keys = chat.substring(1).split('\u0000').filter { it.isNotEmpty() }
                    if (keys.isEmpty()) null else { ev ->
                        val msg = if (ev is adm.ec.events.MessageEvent) ev.text else ev.toString()
                        keys.any { k -> msg.contains(k) }
                    }
                }
                else -> { ev ->
                    val msg = if (ev is adm.ec.events.MessageEvent) ev.text else ev.toString()
                    msg.startsWith(chat) || msg.contains(chat)
                }
            }
        } else null,
        handler = { handler(it as T) },
        gate = gate,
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
    val isExact = !pktClass.isInterface && !Modifier.isAbstract(pktClass.modifiers) && pktClass !== Any::class.java
    val entry = ListenerEntry(
        owner = this,
        type = PacketEvent.Receive::class.java,
        priority = priority,
        ignoreCancelled = ignoreCancelled,
        filter = if (isExact) null else { ev -> pktClass.isInstance((ev as PacketEvent.Receive).packet) },
        handler = {
            @Suppress("UNCHECKED_CAST")
            val ev = it as PacketEvent.Receive
            handler(ev.packet as P, ev)
        },
        gate = gate,
        packetClass = pktClass,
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
    val isExact = !pktClass.isInterface && !Modifier.isAbstract(pktClass.modifiers) && pktClass !== Any::class.java
    val entry = ListenerEntry(
        owner = this,
        type = PacketEvent.Send::class.java,
        priority = priority,
        ignoreCancelled = ignoreCancelled,
        filter = if (isExact) null else { ev -> pktClass.isInstance((ev as PacketEvent.Send).packet) },
        handler = {
            @Suppress("UNCHECKED_CAST")
            val ev = it as PacketEvent.Send
            handler(ev.packet as P, ev)
        },
        gate = gate,
        packetClass = pktClass,
    )
    EventBus.subscribe(this, entry)
}
