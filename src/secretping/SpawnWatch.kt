package com.engineerclient.secretping

class SpawnWatch(private val x: Int, private val y: Int, private val z: Int, private val reach: Int?) {
    private enum class State { WAITING, COMING, LATE }
    private var state = State.WAITING
    private var since = 0
    val coming get() = state == State.COMING

    fun step(px: Double, py: Double, pz: Double, inRoom: Boolean, tick: Int) {
        val near = if (reach == null) inRoom else (px - x).let { dx -> (py - y).let { dy -> (pz - z).let { dz -> dx * dx + dy * dy + dz * dz < reach * reach } } }
        when (state) {
            State.WAITING -> if (near) { state = State.COMING; since = tick }
            State.COMING -> if (tick - since >= LATE_TICKS) state = State.LATE
            State.LATE -> if (!near) state = State.WAITING
        }
    }

    companion object { const val LATE_TICKS = 30 }
}
