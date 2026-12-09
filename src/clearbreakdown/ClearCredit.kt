package com.engineerclient.clearbreakdown

enum class Mark { WHITE, GREEN, RED, OTHER }

data class Clear(val room: String, val solo: Boolean)

// Helper = > helpTicks in room (summed over visits) while uncleared, or present at checkmark. Credit at first WHITE/GREEN, once, to all helpers; solo = one helper.
// RED credits nobody + drops time so far: ADM never signals a reset puzzle is normal again (stays red until white/green).
class ClearCredit(private val helpTicks: Int = 40) {
    // mutable count: boxed Int per player per tick otherwise
    private class Count { var n = 0 }
    private val ticks = HashMap<String, HashMap<String, Count>>()
    private val credited = HashSet<String>()
    private val order = ArrayList<Pair<String, Set<String>>>()
    private var present: Map<String, String?> = emptyMap()

    // Per client tick: name -> room key (absent/null = none or dead).
    fun tick(presence: Map<String, String?>) {
        present = presence
        for ((player, room) in presence) {
            if (room == null || room in credited) continue
            val inRoom = ticks.getOrPut(room) { HashMap() }
            inRoom.getOrPut(player) { Count() }.n++
        }
    }

    // Only for room types that count as clears.
    fun onCheckmark(roomKey: String, roomName: String, mark: Mark) {
        if (roomKey in credited) return
        when (mark) {
            Mark.RED -> ticks.remove(roomKey)
            Mark.WHITE, Mark.GREEN -> {
                val helpers = LinkedHashSet<String>()
                ticks[roomKey]?.forEach { (player, c) -> if (c.n > helpTicks) helpers += player }
                present.forEach { (player, room) -> if (room == roomKey) helpers += player }
                credited += roomKey
                ticks.remove(roomKey)
                if (helpers.isNotEmpty()) order += roomName to helpers
            }
            Mark.OTHER -> {}
        }
    }

    fun clears(): Map<String, List<Clear>> {
        val out = LinkedHashMap<String, MutableList<Clear>>()
        for ((room, helpers) in order) for (p in helpers) out.getOrPut(p) { ArrayList() } += Clear(room, helpers.size == 1)
        return out
    }

    fun reset() {
        ticks.clear(); credited.clear(); order.clear(); present = emptyMap()
    }
}
