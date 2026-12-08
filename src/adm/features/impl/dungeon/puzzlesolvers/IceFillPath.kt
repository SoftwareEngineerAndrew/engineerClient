package com.adm.features.impl.dungeon.puzzlesolvers

// Fewest-turn path from start to end through every free cell (row-major, width w, h rows).
// Frontier DP over the w+1 plug slots: 0 none, 1/2 open/close of one strand, 3 strand ending at start or end.
// w=7 -> at most 2768 frontier states a cell, so cells x 2768 bounds the work whatever the board.
object IceFillPath {

    fun solve(w: Int, h: Int, free: Long, start: Int, end: Int): IntArray? {
        val fin = 1 shl (2 * (w + 1))
        val steps = ArrayList<HashMap<Int, Long>>(h * (w + 1))
        var cur = HashMap<Int, Long>().apply { put(0, 0L) }
        for (r in 0 until h) {
            for (c in 0 until w) {
                val idx = r * w + c
                val next = HashMap<Int, Long>()
                val req = free.has(idx)
                val dn = r + 1 < h && free.has(idx + w)
                val rt = c + 1 < w && free.has(idx + 1)
                val endpoint = idx == start || idx == end
                for ((st, v) in cur) {
                    val cost = (v ushr 32).toInt()
                    val l = get(st, c)
                    val u = get(st, c + 1)
                    val base = st and (15 shl (2 * c)).inv()
                    if (!req) {
                        if (l == 0 && u == 0) next.offer(base, cost, st)
                        continue
                    }
                    if (st and fin != 0) continue
                    if (endpoint) {
                        if (l == 0 && u == 0) {
                            if (dn) next.offer(put(base, c, 3), cost, st)
                            if (rt) next.offer(put(base, c + 1, 3), cost, st)
                        } else if (l == 0 || u == 0) {
                            val p = l or u
                            if (p == 3) { if (base == 0) next.offer(fin, cost, st) }
                            else next.offer(put(base, match(st, if (l != 0) c else c + 1, w), 3), cost, st)
                        }
                        continue
                    }
                    when {
                        l == 0 && u == 0 -> if (dn && rt) next.offer(put(put(base, c, 1), c + 1, 2), cost + 1, st)
                        l == 0 || u == 0 -> {
                            val p = l or u
                            if (dn) next.offer(put(base, c, p), cost + (if (l != 0) 1 else 0), st)
                            if (rt) next.offer(put(base, c + 1, p), cost + (if (l != 0) 0 else 1), st)
                        }
                        l == 1 && u == 2 -> {}
                        l == 2 && u == 1 -> next.offer(base, cost + 1, st)
                        l == 1 && u == 1 -> next.offer(put(base, match(st, c + 1, w), 1), cost + 1, st)
                        l == 2 && u == 2 -> next.offer(put(base, match(st, c, w), 2), cost + 1, st)
                        l == 3 && u == 3 -> if (base == 0) next.offer(fin, cost + 1, st)
                        l == 3 -> next.offer(put(base, match(st, c + 1, w), 3), cost + 1, st)
                        else -> next.offer(put(base, match(st, c, w), 3), cost + 1, st)
                    }
                }
                steps += next
                cur = next
            }
            val shifted = HashMap<Int, Long>()
            for ((st, v) in cur) if (get(st, w) == 0) shifted.offer((st and fin) or ((st shl 2) and (fin - 1)), (v ushr 32).toInt(), st)
            steps += shifted
            cur = shifted
        }
        if (fin !in cur) return null

        val n = w * h
        val links = IntArray(n * 2) { -1 }
        fun link(a: Int, b: Int) {
            links[if (links[a * 2] < 0) a * 2 else a * 2 + 1] = b
            links[if (links[b * 2] < 0) b * 2 else b * 2 + 1] = a
        }
        var st = fin
        for (k in steps.indices.reversed()) {
            val c = k % (w + 1)
            if (c < w) {
                val idx = (k / (w + 1)) * w + c
                if (get(st, c) != 0) link(idx, idx + w)
                if (get(st, c + 1) != 0) link(idx, idx + 1)
            }
            st = steps[k][st]!!.toInt()
        }
        val path = IntArray(java.lang.Long.bitCount(free))
        var prev = -1
        var at = start
        for (i in path.indices) {
            path[i] = at
            val a = links[at * 2]
            val b = links[at * 2 + 1]
            val to = if (a != prev) a else b
            prev = at
            at = to
        }
        return path
    }

    private fun Long.has(i: Int) = (this ushr i) and 1L != 0L

    private fun get(st: Int, i: Int) = (st ushr (2 * i)) and 3

    private fun put(st: Int, i: Int, v: Int) = (st and (3 shl (2 * i)).inv()) or (v shl (2 * i))

    private fun HashMap<Int, Long>.offer(st: Int, cost: Int, prev: Int) {
        val old = this[st]
        if (old == null || (old ushr 32).toInt() > cost) this[st] = (cost.toLong() shl 32) or prev.toLong()
    }

    private fun match(st: Int, i: Int, w: Int): Int {
        var d = 0
        if (get(st, i) == 1) {
            for (j in i..w) when (get(st, j)) { 1 -> d++; 2 -> if (--d == 0) return j }
        } else {
            for (j in i downTo 0) when (get(st, j)) { 2 -> d++; 1 -> if (--d == 0) return j }
        }
        return -1
    }
}
