package adm.line

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import java.util.UUID

// Lossless per-entity UUID capture for all non-player entities (mobs, stands, projectiles, displays, misc).
// Real teammates (Mates) and fake-player NPCs (Mobs player-kind) already emit their UUIDs directly.
// Deduplicates identical (id, uuid) re-spawns when entities leave and re-enter view distance, and buffers
// emissions until the end of the current tick so single-entity spawn burst bundling is untouched.
object EntUuids {
    private val seen = Int2ObjectOpenHashMap<UUID>(2048)
    private val pending = ArrayList<EntUuid>(32)

    fun reset() {
        seen.clear()
        pending.clear()
    }

    fun record(id: Int, uuid: UUID) {
        val prev = seen.get(id)
        if (prev != null && prev.mostSignificantBits == uuid.mostSignificantBits && prev.leastSignificantBits == uuid.leastSignificantBits) {
            return
        }
        seen.put(id, uuid)
        pending.add(EntUuid(id, uuid))
    }

    fun hasPending(): Boolean = pending.isNotEmpty()

    fun drain(emit: (EntUuid) -> Unit) {
        if (pending.isEmpty()) return
        val n = pending.size
        for (i in 0 until n) emit(pending[i])
        pending.clear()
    }
}
