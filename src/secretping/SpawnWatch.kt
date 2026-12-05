package com.engineerclient.secretping

// Secret spawning on approach (within reach of block corner) or with its room (reach null). Pending from in-range until placed or timeout.
class SpawnWatch(private val x: Int, private val y: Int, private val z: Int, private val reach: Int?) {
    private enum class State { WAITING, COMING, LATE }

    private var state = State.WAITING
    private var since = 0

    val coming get() = state == State.COMING

    // px/py/pz = feet.
    fun step(px: Double, py: Double, pz: Double, inRoom: Boolean, tick: Int) {
        val near = if (reach == null) inRoom else {
            val dx = px - x; val dy = py - y; val dz = pz - z
            dx * dx + dy * dy + dz * dz < reach * reach
        }
        when (state) {
            State.WAITING -> if (near) { state = State.COMING; since = tick }
            State.COMING -> if (tick - since >= LATE_TICKS) state = State.LATE
            State.LATE -> if (!near) state = State.WAITING
        }
    }

    companion object {
        // Server checks every 5t; leaves 1.25 s for ping+lag.
        const val LATE_TICKS = 30
    }
}
