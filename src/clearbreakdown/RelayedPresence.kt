package com.engineerclient.clearbreakdown

// Where party clients (ADR Online) see players. Senders resend every few s; entries > staleMs dropped so a gone sender can't pin someone in a room.
class RelayedPresence(private val staleMs: Long = 10_000) {
    private class Seen(var roomKey: String, var atMs: Long)

    // player -> sender -> seen
    private val seen = HashMap<String, HashMap<String, Seen>>()

    // roomKey "" = no room, null = no longer seen.
    fun update(from: String, player: String, roomKey: String?, nowMs: Long) {
        if (roomKey == null) { seen[player]?.remove(from); return }
        val s = seen.getOrPut(player) { HashMap() }[from]
        if (s != null) { s.roomKey = roomKey; s.atMs = nowMs } else seen.getValue(player)[from] = Seen(roomKey, nowMs)
    }

    fun roomOf(player: String, nowMs: Long): String? {
        var best: Seen? = null
        for (s in seen[player]?.values ?: return null) if (nowMs - s.atMs <= staleMs && (best == null || s.atMs > best.atMs)) best = s
        return best?.roomKey
    }

    fun clear() = seen.clear()
}
