package com.engineerclient.mimic

import kotlin.math.pow

// Locked chests are tried in random order, each the Mimic's with chance 1/2; if all fail it takes
// one of the plain chests outside the trap room.
object MimicOdds {
    class Part(val key: Any, val locked: Double, val plain: Double)

    fun perSite(n: Double, m: Double): Pair<Double, Double> {
        if (n <= 0.0) return 0.0 to (if (m > 0.0) 1.0 / m else 0.0)
        val fail = 2.0.pow(-n)
        return (1 - fail) / n to (if (m > 0.0) fail / m else 0.0)
    }

    fun odds(parts: List<Part>, n: Double, m: Double): Map<Any, Double> {
        val (wl, wp) = perSite(n, m)
        val mass = parts.associate { it.key to it.locked * wl + it.plain * wp }
        val total = mass.values.sum()
        if (total <= 0.0) return emptyMap()
        return mass.mapValues { it.value / total }
    }

    fun notFound(n: Double, m: Double, ruledL: Double, ruledP: Double): Double {
        val (wl, wp) = perSite(n, m)
        return (1 - ruledL * wl - ruledP * wp).coerceIn(0.0, 1.0)
    }
}
