package com.engineerclient.cleargallery

import kotlin.math.roundToInt

data class HeatPoint(val x2: Int, val z2: Int) {
    val x get() = x2 / 2.0
    val z get() = z2 / 2.0
}

data class RoomHeat(val name: String, val ticks: Int, val visits: Int, val found: Int, val lastTwoTicks: Int?, val path: List<HeatPoint>)

// "last 2" counts back from your last secret in the room, not its total, so skipped slow secrets don't hold it open
class HeatRecorder {
    private class Room(val name: String) {
        var ticks = 0
        var visits = 0
        var seen = -1
        val finds = ArrayList<Int>()
        val sampleAt = ArrayList<Int>()
        val samples = ArrayList<HeatPoint>()
    }

    private val rooms = LinkedHashMap<String, Room>()
    private var current: String? = null

    fun tick(room: String?, found: Int?, x: Double, z: Double) {
        if (room != current) {
            current = room
            if (room != null) rooms.getOrPut(room) { Room(room) }.visits++
        }
        val r = rooms[room ?: return] ?: return
        if (found != null) {
            // the first count is what the room already had
            if (r.seen < 0) r.seen = found
            else if (found > r.seen) { repeat(found - r.seen) { r.finds += r.ticks }; r.seen = found }
        }
        if (r.ticks % SAMPLE == 0) {
            r.sampleAt += r.ticks
            r.samples += HeatPoint((x * 2).roundToInt(), (z * 2).roundToInt())
        }
        r.ticks++
    }

    fun result(): List<RoomHeat> = rooms.values.map { r ->
        val n = r.finds.size
        if (n < 3) RoomHeat(r.name, r.ticks, r.visits, maxOf(r.seen, 0), null, emptyList())
        else {
            val from = r.finds[n - 3]
            val to = r.finds[n - 1]
            val path = r.samples.filterIndexed { i, _ -> r.sampleAt[i] in from..to }
            RoomHeat(r.name, r.ticks, r.visits, maxOf(r.seen, 0), to - from, path)
        }
    }

    companion object {
        const val SAMPLE = 5
    }
}

object HeatScale {
    fun averages(clears: List<Clear>, except: Clear?): Map<String, Double> {
        val sum = HashMap<String, Double>()
        val n = HashMap<String, Int>()
        for (c in clears) {
            if (c === except || c.size != 1) continue
            for (h in c.heat) { sum[h.name] = (sum[h.name] ?: 0.0) + h.ticks; n[h.name] = (n[h.name] ?: 0) + 1 }
        }
        return sum.mapValues { (k, v) -> v / n.getValue(k) }
    }

    enum class Band { FAST, NORMAL, SLOW, NEW }

    fun band(ticks: Int, average: Double?): Band = when {
        average == null || average <= 0 -> Band.NEW
        ticks <= average * 0.85 -> Band.FAST
        ticks >= average * 1.15 -> Band.SLOW
        else -> Band.NORMAL
    }

    fun dwell(path: List<HeatPoint>): FloatArray {
        val out = FloatArray(path.size)
        var most = 1
        val r2 = (RADIUS * 2) * (RADIUS * 2)
        for (i in path.indices) {
            var c = 0
            for (j in path.indices) {
                val dx = path[i].x2 - path[j].x2; val dz = path[i].z2 - path[j].z2
                if (dx * dx + dz * dz <= r2) c++
            }
            out[i] = c.toFloat()
            if (c > most) most = c
        }
        for (i in out.indices) out[i] /= most
        return out
    }

    fun time(ticks: Int): String {
        val s = ticks / 20
        return if (s >= 60) "${s / 60}:${(s % 60).toString().padStart(2, '0')}" else "${s}s"
    }

    private const val RADIUS = 1.5
}
