package com.adm.events.core

// Subscriber on EventBus only while want(); re-evaluated on every changed() (any module/setting toggle).
object SubscribeWhile {
    private class Gate(val subscriber: Any, val off: (() -> Unit)?, val want: () -> Boolean, val on: (() -> Unit)? = null)

    private val gates = ArrayList<Gate>()
    private val watchers = ArrayList<() -> Unit>()

    fun add(subscriber: Any, off: (() -> Unit)? = null, want: () -> Boolean) {
        val gate = Gate(subscriber, off, want)
        gates += gate
        update(gate)
    }

    // Runs now + on every changed(); for recomputing flags read per frame.
    fun watch(action: () -> Unit) {
        watchers += action
        action()
    }

    fun add(subscriber: Any, on: () -> Unit, off: () -> Unit, want: () -> Boolean) {
        val gate = Gate(subscriber, off, want, on)
        gates += gate
        update(gate)
    }

    @JvmStatic
    fun changed() {
        io.github.aeterna.gui.HudVersions.settingsChanged()
        for (i in watchers.indices) watchers[i]()
        for (i in gates.indices) update(gates[i])
    }

    private fun update(gate: Gate) {
        val want = gate.want()
        val on = gate.subscriber in EventBus.activeSubscribers
        if (want && !on) {
            EventBus.subscribe(gate.subscriber)
            gate.on?.invoke()
        }
        else if (!want && on) {
            EventBus.unsubscribe(gate.subscriber)
            gate.off?.invoke()
        }
    }
}
