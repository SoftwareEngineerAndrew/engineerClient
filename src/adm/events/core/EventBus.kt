package com.adm.events.core

import com.adm.AdmMod.mc; import com.adm.events.PacketEvent; import com.adm.events.TickEvent; import com.adm.utils.logError
import net.minecraft.network.protocol.Packet; import net.minecraft.util.profiling.InactiveProfiler; import net.minecraft.util.profiling.Profiler; import java.util.concurrent.ConcurrentHashMap

interface Event { fun postAndCatch(): Boolean { runCatching { EventBus.post(this) }.onFailure { logError(it, this) }; return false } }
abstract class CancellableEvent : Event {
    var isCancelled = false; private set; fun cancel() { isCancelled = true }
    override fun postAndCatch(): Boolean { runCatching { EventBus.post(this) }.onFailure { logError(it, this) }; return isCancelled }
}
object EventPriority { const val HIGHEST = 200; const val HIGH = 100; const val LOW = -100 }

object SubscribeWhile {
    private class Gate(val subscriber: Any, val off: (() -> Unit)?, val want: () -> Boolean, val on: (() -> Unit)? = null)
    private val gates = ArrayList<Gate>(); private val watchers = ArrayList<() -> Unit>()
    fun add(subscriber: Any, off: (() -> Unit)? = null, want: () -> Boolean) { Gate(subscriber, off, want).also { gates += it; update(it) } }
    fun watch(action: () -> Unit) { watchers += action; action() }
    fun add(subscriber: Any, on: () -> Unit, off: () -> Unit, want: () -> Boolean) { Gate(subscriber, off, want, on).also { gates += it; update(it) } }
    @JvmStatic fun changed() { for (i in watchers.indices) watchers[i](); for (i in gates.indices) update(gates[i]) }
    private fun update(gate: Gate) {
        val want = gate.want(); val on = gate.subscriber in EventBus.activeSubscribers
        if (want && !on) { EventBus.subscribe(gate.subscriber); gate.on?.invoke() } else if (!want && on) { EventBus.unsubscribe(gate.subscriber); gate.off?.invoke() }
    }
}

inline fun <T : Any> T.listen(noinline want: (() -> Boolean)? = null, noinline off: (() -> Unit)? = null, block: T.() -> Unit) {
    block(); if (want == null) EventBus.subscribe(this) else SubscribeWhile.add(this, off, want)
}

object EventBus {
    private val listenerArrays = HashMap<Class<out Event>, Array<ListenerEntry<out Event>>>()
    @JvmField val activeSubscribers: MutableSet<Any> = ConcurrentHashMap.newKeySet()
    private val subscriberClasses = HashMap<Any, Class<*>>()
    @Volatile private var invokers: Map<Class<out Event>, Invoker> = emptyMap(); @JvmField @Volatile var profiling = false

    @Synchronized fun subscribe(subscriber: Any) { if (activeSubscribers.add(subscriber)) { subscriberClasses[subscriber] = subscriber.javaClass; rebuildAffectedCaches(subscriber.javaClass) } }
    @Synchronized fun unsubscribe(subscriber: Any) { if (activeSubscribers.remove(subscriber)) subscriberClasses.remove(subscriber)?.let(::rebuildAffectedCaches) }
    @JvmStatic fun <T : Event> post(event: T) { invokers[event.javaClass]?.invoke(event) }
    @JvmStatic fun hasListeners(eventClass: Class<out Event>): Boolean = invokers.containsKey(eventClass)
    fun <T : Event> registerListener(subscriberClass: Class<*>, eventClass: Class<T>, priority: Int, ignoreCancelled: Boolean, handler: (T) -> Unit) = registerListener(subscriberClass, eventClass, priority, ignoreCancelled, null, handler)
    @Synchronized fun <T : Event> registerListener(subscriberClass: Class<*>, eventClass: Class<T>, priority: Int, ignoreCancelled: Boolean, packetClass: Class<*>?, handler: (T) -> Unit) {
        val entry = ListenerEntry(subscriberClass, EventListener(priority, ignoreCancelled, subscriberClass.simpleName.ifEmpty { subscriberClass.name }, subscriberClass, packetClass, handler))
        val newArray = ((listenerArrays[eventClass] ?: emptyArray()) + entry).sortedByDescending { it.listener.priority }.toTypedArray()
        listenerArrays[eventClass] = newArray; invokers = HashMap(invokers).also { rebuildInvoker(it, eventClass, newArray) }
    }
    private fun rebuildAffectedCaches(changedClass: Class<*>) { val next = HashMap(invokers); for ((ec, l) in listenerArrays) if (l.any { it.subscriber == changedClass }) rebuildInvoker(next, ec, l); invokers = next }
    private fun rebuildInvoker(into: HashMap<Class<out Event>, Invoker>, eventClass: Class<out Event>, allListeners: Array<ListenerEntry<*>>) {
        val activeClasses = subscriberClasses.values.toHashSet()
        @Suppress("UNCHECKED_CAST") val active = allListeners.filter { it.subscriber in activeClasses }.map { it.listener as EventListener<Event> }.toTypedArray()
        val name = "ADM: ${eventClass.simpleName}"; val isTick = TickEvent::class.java.isAssignableFrom(eventClass)
        when { active.isEmpty() -> into.remove(eventClass); PacketEvent::class.java.isAssignableFrom(eventClass) -> into[eventClass] = PacketInvoker(name, isTick, active); else -> into[eventClass] = InvokerFactory.build(name, isTick, active) }
    }

    data class ListenerEntry<T : Event>(val subscriber: Class<*>, val listener: EventListener<T>)
    class EventListener<T : Event>(val priority: Int, ignoreCancelled: Boolean, val subscriberName: String, @JvmField val subscriberClass: Class<*>, @JvmField val packetClass: Class<*>?, val handler: (T) -> Unit) {
        @JvmField val checkCancelled = ignoreCancelled; @Volatile private var lastErrorAt = 0L; @Volatile private var errorsSince = 0
        fun invoke(event: T) { if (!checkCancelled || event !is CancellableEvent || !event.isCancelled) handler(event) }
        fun failed(t: Throwable, event: Event) {
            val now = System.currentTimeMillis(); if (lastErrorAt != 0L && now - lastErrorAt < 60_000) { errorsSince++; return }
            val more = if (errorsSince > 0) ", $errorsSince more since the last report" else ""; lastErrorAt = now; errorsSince = 0; logError(t, "$subscriberName (${event.javaClass.simpleName})$more")
        }
    }

    interface Invoker { fun invoke(event: Event) }; private object EmptyInvoker : Invoker { override fun invoke(event: Event) {} }
    private class PacketInvoker(private val profilerName: String, private val isTick: Boolean, private val listeners: Array<EventListener<Event>>) : Invoker {
        private val byClass = ConcurrentHashMap<Class<*>, Invoker>()
        override fun invoke(event: Event) { val pc = (event as PacketEvent).packet.javaClass; (byClass[pc] ?: resolve(pc)).invoke(event) }
        private fun resolve(packetClass: Class<*>): Invoker { val m = listeners.filter { it.packetClass == null || it.packetClass.isAssignableFrom(packetClass) }.toTypedArray(); return (if (m.isEmpty()) EmptyInvoker else InvokerFactory.build(profilerName, isTick, m)).also { byClass[packetClass] = it } }
    }
    private object InvokerFactory {
        fun build(profilerName: String, isTick: Boolean, listeners: Array<EventListener<Event>>) = object : Invoker {
            override fun invoke(event: Event) {
                val profiler = Profiler.get()
                val recordAeterna = io.github.aeterna.prof.AeternaProfiler.active && mc.isSameThread
                if (profiler === InactiveProfiler.INSTANCE) {
                    val cancellable = event as? CancellableEvent
                    for (i in listeners.indices) {
                        val l = listeners[i]
                        if (cancellable != null && l.checkCancelled && cancellable.isCancelled) continue
                        val t0 = if (recordAeterna) System.nanoTime() else 0L
                        try { l.handler(event) } catch (t: Throwable) { l.failed(t, event) } finally {
                            if (t0 != 0L) io.github.aeterna.prof.AeternaProfiler.recordModuleNs(l.subscriberClass, System.nanoTime() - t0, isTick)
                        }
                    }
                    return
                }
                profiler.push(profilerName); try { for (l in listeners) { profiler.push(l.subscriberName); try { l.invoke(event) } catch (t: Throwable) { l.failed(t, event) } finally { profiler.pop() } } } finally { profiler.pop() }
            }
        }
    }
}

inline fun <reified T : Event> Any.on(priority: Int = 0, ignoreCancelled: Boolean = false, noinline handler: T.() -> Unit) = EventBus.registerListener(this.javaClass, T::class.java, priority, ignoreCancelled) { it.handler() }
inline fun <reified P : Packet<*>> Any.onReceive(priority: Int = 0, ignoreCancelled: Boolean = false, noinline handler: P.(PacketEvent.Receive) -> Unit) = EventBus.registerListener(this.javaClass, PacketEvent.Receive::class.java, priority, ignoreCancelled, P::class.java) { (it.packet as P).handler(it) }
inline fun <reified P : Packet<*>> Any.onSend(priority: Int = 0, ignoreCancelled: Boolean = false, noinline handler: P.(PacketEvent.Send) -> Unit) = EventBus.registerListener(this.javaClass, PacketEvent.Send::class.java, priority, ignoreCancelled, P::class.java) { (it.packet as P).handler(it) }
