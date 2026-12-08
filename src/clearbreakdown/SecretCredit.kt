package com.engineerclient.clearbreakdown

import kotlin.math.abs

data class RoomSecrets(val room: String, val count: Int, val estimate: Boolean)
data class PlayerSecrets(val total: Int?, val rooms: List<RoomSecrets>, val unknown: Int)

class SecretCredit(private val mergeMs: Long = 1000, private val exactMs: Long = 3000) {
    private class Group(val roomKey: String, val roomName: String, var candidates: Set<String>, var exact: Boolean, val atMs: Long, var units: Int, val gap: Boolean = false)
    private class Credit(val group: Int, val player: String, val count: Int, val estimate: Boolean)

    private val groups = ArrayList<Group>()
    private val byKey = HashMap<String, Group>()
    private val lastSeen = HashMap<String, Int>()
    private val directSince = HashMap<String, Int>()
    private val visited = HashMap<String, HashSet<String>>()
    private var present: Map<String, String?> = emptyMap()

    fun tick(presence: Map<String, String?>) {
        present = presence
        for ((p, r) in presence) if (r != null) visited.getOrPut(r, ::HashSet) += p
    }

    fun sighting(key: String, roomKey: String, roomName: String, candidates: Set<String>, exact: Boolean, atMs: Long) {
        byKey[key]?.let { k ->
            if (exact && !k.exact && abs(atMs - k.atMs) <= exactMs) { k.candidates = candidates; k.exact = true }
            else if (!exact && !k.exact && abs(atMs - k.atMs) <= mergeMs) k.candidates = k.candidates + candidates
            return
        }
        val gap = groups.lastOrNull { it.gap && it.roomKey == roomKey && atMs - it.atMs in 0..3000L && it.units > 0 }
        if (gap != null) gap.units-- else directSince[roomKey] = (directSince[roomKey] ?: 0) + 1
        Group(roomKey, roomName, candidates, exact, atMs, 1).also { groups += it; byKey[key] = it }
    }

    fun observe(roomKey: String, roomName: String, found: Int, atMs: Long = System.currentTimeMillis()) {
        val last = lastSeen[roomKey] ?: 0; if (found <= last) return
        val gap = found - last - (directSince[roomKey] ?: 0)
        if (gap > 0) groups += Group(roomKey, roomName, visited[roomKey].orEmpty().toSet(), false, atMs, gap, gap = true)
        lastSeen[roomKey] = found; directSince[roomKey] = 0
        visited[roomKey] = present.filterValues { it == roomKey }.keys.toHashSet()
    }

    fun resolve(apiTotals: Map<String, Int?>): Map<String, PlayerSecrets> {
        val left = apiTotals.mapValuesTo(HashMap()) { (_, t) -> t ?: Int.MAX_VALUE }
        val credits = ArrayList<Credit>(); val remaining = IntArray(groups.size)
        val cands = groups.map { g -> g.candidates.filter { it in left }.sorted() }
        fun give(i: Int, p: String, n: Int, est: Boolean) { if (n > 0) { credits += Credit(i, p, n, est); left[p] = (left.getValue(p) - n).coerceAtLeast(0) } }

        for ((i, g) in groups.withIndex()) if (g.units > 0) {
            if (cands[i].size == 1) give(i, cands[i][0], g.units, false) else if (cands[i].size > 1) remaining[i] = g.units
        }
        var changed = true
        while (changed) {
            changed = false
            for (i in groups.indices) while (remaining[i] > 0) {
                val el = cands[i].filter { left.getValue(it) > 0 }; if (el.size > 1) break
                if (el.size == 1) give(i, el[0], 1, false); remaining[i]--; changed = true
            }
        }
        for (i in groups.indices) {
            val n = remaining[i]; if (n <= 0) continue
            val el = cands[i].filter { left.getValue(it) > 0 }; if (el.isEmpty()) continue
            val unlim = el.any { left.getValue(it) == Int.MAX_VALUE }
            val w = el.map { if (unlim) 1.0 else left.getValue(it).toDouble() }; val sum = w.sum()
            val exact = w.map { n * it / sum }; val shares = exact.map { it.toInt() }.toIntArray()
            val byRem = el.indices.sortedWith(compareByDescending<Int> { exact[it] - shares[it] }.thenBy { it })
            for (k in 0 until n - shares.sum()) shares[byRem[k % el.size]]++
            for ((k, p) in el.withIndex()) give(i, p, shares[k].coerceAtMost(left.getValue(p)), true)
        }
        return apiTotals.mapValues { (p, total) ->
            val rooms = LinkedHashMap<String, RoomSecrets>()
            for (c in credits.filter { it.player == p }.sortedBy { it.group }) {
                val name = groups[c.group].roomName; val had = rooms[name]
                rooms[name] = RoomSecrets(name, (had?.count ?: 0) + c.count, (had?.estimate ?: false) || c.estimate)
            }
            val placed = rooms.values.sumOf { it.count }
            PlayerSecrets(total, rooms.values.toList(), if (total != null) (total - placed).coerceAtLeast(0) else 0)
        }
    }

    fun reset() { groups.clear(); byKey.clear(); lastSeen.clear(); directSince.clear(); visited.clear(); present = emptyMap() }
}
