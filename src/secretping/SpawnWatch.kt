package com.engineerclient.secretping

/**
 * One secret that comes when you get near it ([reach] blocks from its block's corner), or with its room (no reach).
 * It is on its way from the moment you're in range until the server places it or takes too long to.
 */
class SpawnWatch(private val x: Int, private val y: Int, private val z: Int, private val reach: Int?) {
    private enum class State { WAITING, COMING, LATE }

    private var state = State.WAITING
    private var since = 0

    val coming get() = state == State.COMING

    /** [px], [py], [pz] are your feet. */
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
        /** The server looks every 5 ticks, so this leaves a second and a quarter for ping and lag. */
        const val LATE_TICKS = 30
    }
}
