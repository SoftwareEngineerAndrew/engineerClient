package com.engineerclient.terminals

import kotlin.math.hypot
import kotlin.math.ln

// Fastest click order over all of a window's targets. Cost per move = Fitts ID log2(1 + D/W), D in slots, W = 1 slot:
// each click takes a + b*ID, so only the ID sum depends on order. Exact (Held-Karp) up to EXACT_MAX, else nearest neighbour + 2-opt.
object ClickRoute {
    // 2^16 * 16 states, ~4M steps: a few ms once per terminal
    const val EXACT_MAX = 16
    private const val SLOTS = 54

    private val cost = Array(SLOTS) { a ->
        FloatArray(SLOTS) { b -> (ln(1.0 + hypot((a % 9 - b % 9).toDouble(), (a / 9 - b / 9).toDouble())) / ln(2.0)).toFloat() }
    }

    fun cost(a: Int, b: Int) = cost[a][b]

    // from < 0: free start. from among targets: route starts there.
    fun plan(targets: List<Int>, from: Int): List<Int> {
        val nodes = targets.distinct().filter { it != from }
        val head = if (from >= 0 && from in targets) listOf(from) else emptyList()
        val order = when {
            nodes.size <= 1 -> nodes
            nodes.size <= EXACT_MAX -> exact(nodes, from)
            else -> twoOpt(nearest(nodes, from), from)
        }
        return head + order
    }

    fun length(route: List<Int>, from: Int): Float {
        var sum = 0f
        var at = from
        for (s in route) { if (at >= 0) sum += cost[at][s]; at = s }
        return sum
    }

    private var best = FloatArray(0)
    private var prev = ByteArray(0)

    @Synchronized
    private fun exact(nodes: List<Int>, from: Int): List<Int> {
        val n = nodes.size
        val states = (1 shl n) * n
        if (best.size < states) { best = FloatArray(states); prev = ByteArray(states) }
        best.fill(Float.MAX_VALUE, 0, states)
        for (i in 0 until n) {
            best[(1 shl i) * n + i] = if (from >= 0) cost[from][nodes[i]] else 0f
            prev[(1 shl i) * n + i] = -1
        }
        val full = (1 shl n) - 1
        for (mask in 1..full) {
            val rest = full and mask.inv()
            var lasts = mask
            while (lasts != 0) {
                val last = Integer.numberOfTrailingZeros(lasts)
                lasts = lasts and (lasts - 1)
                val d = best[mask * n + last]
                if (d == Float.MAX_VALUE) continue
                val row = cost[nodes[last]]
                var nexts = rest
                while (nexts != 0) {
                    val next = Integer.numberOfTrailingZeros(nexts)
                    nexts = nexts and (nexts - 1)
                    val at = (mask or (1 shl next)) * n + next
                    val nd = d + row[nodes[next]]
                    if (nd < best[at]) { best[at] = nd; prev[at] = last.toByte() }
                }
            }
        }
        var last = 0
        for (i in 1 until n) if (best[full * n + i] < best[full * n + last]) last = i
        val out = IntArray(n)
        var mask = full
        for (k in n - 1 downTo 0) {
            out[k] = nodes[last]
            val p = prev[mask * n + last].toInt()
            mask = mask and (1 shl last).inv()
            last = p
        }
        return out.asList()
    }

    private fun nearest(nodes: List<Int>, from: Int): IntArray {
        val left = nodes.toMutableList()
        val out = IntArray(nodes.size)
        var at = if (from >= 0) from else left.minBy { s -> left.sumOf { cost[s][it].toDouble() } }
        for (k in out.indices) {
            val next = left.minBy { cost[at][it] }
            left.remove(next)
            out[k] = next
            at = next
        }
        return out
    }

    private fun twoOpt(p: IntArray, from: Int): List<Int> {
        fun edge(a: Int, b: Int) = if (a < 0 || b < 0) 0f else cost[a][b]
        val n = p.size
        var improved = true
        while (improved) {
            improved = false
            for (i in 0 until n - 1) for (j in i + 1 until n) {
                val before = if (i == 0) from else p[i - 1]
                val after = if (j == n - 1) -1 else p[j + 1]
                val gain = edge(before, p[i]) + edge(p[j], after) - edge(before, p[j]) - edge(p[i], after)
                if (gain > 1e-4f) { p.reverse(i, j + 1); improved = true }
            }
        }
        return p.asList()
    }
}
