package com.engineerclient.clearbreakdown

// Senders resend every few seconds; stale entries are dropped so a player who left doesn't pin someone in a room.
class RelayedPresence(private val staleMs: Long = 10_000) {
    private class Seen(var roomKey: String, var atMs: Long)

    // player -> sender -> what that sender sees
    private val seen = HashMap<String, HashMap<String, Seen>>()

    // "" for no room, null when [from] no longer sees them.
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
