package com.engineerclient.clearbreakdown

class RelayedPresence(private val staleMs: Long = 10_000) {
    private class Seen(var roomKey: String, var atMs: Long)
    private val seen = HashMap<String, HashMap<String, Seen>>()

    fun update(from: String, player: String, roomKey: String?, nowMs: Long) {
        if (roomKey == null) { seen[player]?.remove(from); return }
        val map = seen.getOrPut(player, ::HashMap)
        map[from]?.let { it.roomKey = roomKey; it.atMs = nowMs } ?: run { map[from] = Seen(roomKey, nowMs) }
    }

    fun roomOf(player: String, nowMs: Long): String? =
        seen[player]?.values?.filter { nowMs - it.atMs <= staleMs }?.maxByOrNull { it.atMs }?.roomKey

    fun clear() = seen.clear()
}
