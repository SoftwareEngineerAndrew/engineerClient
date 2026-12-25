package com.engineerclient.pov

// PoseShare's party (teammates excl. you that have an entity id, team order, at most MAX): names + "name:entityId"
// entries. Checked every tick, rebuilt only when a name or id changed; otherwise the same list instances come back, so
// the caller's "changed since sent" test is an identity compare and no strings/lists are made per tick. One thread.
class PartyMemo {
    companion object {
        // unchanged from the old partyNow() `.take(6)` (kind 2 frames index into the party)
        const val MAX = 6
    }

    var names: List<String> = emptyList(); private set
    var entries: List<String> = emptyList(); private set
    private var ids = IntArray(0)
    var rebuilds = 0L; private set
    var reuses = 0L; private set

    fun <T> update(team: List<T>, name: (T) -> String, me: String, eids: Map<String, Int>): List<String> {
        var n = 0
        var same = true
        for (j in team.indices) {
            if (n == MAX) break
            val nm = name(team[j])
            if (nm == me) continue
            val id = eids[nm] ?: continue
            if (n >= names.size || names[n] != nm || ids[n] != id) { same = false; break }
            n++
        }
        if (same && n == names.size) { reuses++; return entries }
        rebuilds++
        val newNames = ArrayList<String>(MAX)
        val newEntries = ArrayList<String>(MAX)
        val newIds = IntArray(MAX)
        for (j in team.indices) {
            if (newNames.size == MAX) break
            val nm = name(team[j])
            if (nm == me) continue
            val id = eids[nm] ?: continue
            newIds[newNames.size] = id
            newNames += nm
            newEntries += "$nm:$id"
        }
        names = newNames; entries = newEntries; ids = newIds
        return newEntries
    }

    fun reset() {
        names = emptyList(); entries = emptyList(); ids = IntArray(0)
    }
}
