package com.engineerclient.secretping

class BoomEcho {
    private class Boom(val x: Int, val y: Int, val z: Int, val tick: Int)
    private val booms = ArrayList<Boom>()
    private var last: Int? = null

    @Synchronized fun click(x: Int, y: Int, z: Int, tick: Int): Boolean {
        last?.let { if (tick - it < GATE_TICKS) return false }
        last = tick
        booms.removeAll { tick - it.tick >= KEPT_TICKS }
        booms += Boom(x, y, z, tick); return true
    }

    @Synchronized fun heard(x: Int, y: Int, z: Int): Boolean =
        booms.indexOfFirst { it.x == x && it.y == y && it.z == z }.let { if (it >= 0) { booms.removeAt(it); true } else false }

    @Synchronized fun clear() { booms.clear(); last = null }

    companion object { const val GATE_TICKS = 8; const val KEPT_TICKS = 60 }
}
