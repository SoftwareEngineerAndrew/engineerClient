package com.engineerclient.culling

import com.engineerclient.EngineerClient
import com.engineerclient.dungeonpack.pack.DungeonFrame

// Session totals of the doorway link reads (never reset): Culling HUD + /aeterna prof chunkBuild.cull.
object LinkStats {
    @JvmField var reads = 0L
    @JvmField var readsChanged = 0L
    @JvmField var invalidBlock = 0L
    @JvmField var invalidChunkLoad = 0L
    @JvmField var invalidChunkUnload = 0L
    @JvmField var shadowChecks = 0L
    @JvmField var shadowMismatches = 0L
    @JvmField var lastShadowMismatch = ""
}

// The 60 doorway links of one world, read from `columns`/`doors` (pure: a ClientLevel adapter in game, a block grid in tests).
// Event mode (default): a slot is read once and re-read only after an event touched its read cells: a block change at a cell
// Links.read reads (onBlockChanged) or its chunk (un)loading (onChunkChanged). Poll mode (A/B off): the old wall-clock windows
// (CullTunables.link*Ms). Shadow: in event mode, also read on the old schedule and count mismatches (events stay authoritative).
// Single thread (client/render thread).
class LinkTable(private val columns: Columns, private val doors: DoorBlocks) : LinkSource {
    private val link = arrayOfNulls<Link>(Links.COUNT)
    private val readAt = LongArray(Links.COUNT)
    private var dirty = ALL_SLOTS
    val broken = BooleanArray(Links.COUNT)
    // bumped on every invalidation and every read that changed a link: the solver's topology cache key
    var version = 0L; private set
    // wall clock (ms) of the current solve, poll mode + shadow only
    var now = 0L
    var eventMode = true
    var shadow = false
    private var shadowLogged = 0

    fun invalidateSlot(slot: Int) {
        readAt[slot] = 0L
        dirty = dirty or (1L shl slot)
        version++
    }

    fun invalidateAll() {
        for (i in 0 until Links.COUNT) readAt[i] = 0L
        dirty = ALL_SLOTS
        version++
    }

    fun isDirty(slot: Int): Boolean = (dirty and (1L shl slot)) != 0L

    override fun link(slot: Int): Link = get(slot)

    fun get(i: Int): Link {
        val known = link[i]
        if (eventMode) {
            if (known != null && (dirty and (1L shl i)) == 0L) {
                if (shadow && now - readAt[i] >= pollWindow(known, i)) shadowCheck(i, known)
                return known
            }
            dirty = dirty and (1L shl i).inv()
            return reread(i, known)
        }
        if (known != null && now - readAt[i] < pollWindow(known, i)) return known
        return reread(i, known)
    }

    private fun pollWindow(known: Link, i: Int): Long = when (known) {
        Link.UNKNOWN -> CullTunables.linkUnknownMs
        Link.GAP -> CullTunables.linkGapMs + CullTunables.linkStaggerMs * i
        else -> CullTunables.linkOpenMs + CullTunables.linkStaggerMs * i
    }

    private fun reread(i: Int, known: Link?): Link {
        val fresh = Links.read(i, columns, doors)
        LinkStats.reads++
        if (fresh != known) {
            LinkStats.readsChanged++
            version++
        }
        link[i] = fresh
        readAt[i] = now
        return fresh
    }

    private fun shadowCheck(i: Int, known: Link) {
        readAt[i] = now
        LinkStats.shadowChecks++
        val fresh = Links.read(i, columns, doors)
        if (fresh == known) return
        LinkStats.shadowMismatches++
        val line = "slot=$i cached=$known fresh=$fresh chunk=${slotChunkX(i)},${slotChunkZ(i)}"
        LinkStats.lastShadowMismatch = line
        if (shadowLogged < CullTunables.shadowLogBudget) {
            shadowLogged++
            EngineerClient.logger.warn("[CULL][LINK_SHADOW] {} (event invalidation missed a change)", line)
        }
    }

    // Block change at (x, y, z) (ClientLevel.sendBlockUpdated): door opening cells invalidate their slot (both modes, as before);
    // a solid -> non-solid change elsewhere on a door-across column marks the slot's wall broken; in event mode any change in
    // the gap column at a column Links.read scans at every height (MIDDLE / BESIDE) invalidates the slot too.
    // Returns true when something the solve reads changed (caller re-solves).
    fun onBlockChanged(x: Int, y: Int, z: Int, oldSolid: Boolean, newSolid: Boolean): Boolean {
        if (!DungeonFrame.inDoorBand(x) || !DungeonFrame.inDoorBand(z)) return false
        val ox = Math.floorMod(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        val oz = Math.floorMod(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        val inDoorY = y in DungeonFrame.DOOR_Y_MIN..DungeonFrame.DOOR_Y_MAX
        var changed = false
        if (DungeonFrame.isDoorAcross(ox)) {
            val tx = Math.floorDiv(x - DungeonFrame.ORIGIN - 15, DungeonFrame.PITCH)
            val tz = Math.floorDiv(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
            val slot = Links.index('E', tx, tz)
            if (slot >= 0 && slotBlockChanged(slot, ox, oz, inDoorY, oldSolid, newSolid)) changed = true
        }
        if (DungeonFrame.isDoorAcross(oz)) {
            val tx = Math.floorDiv(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
            val tz = Math.floorDiv(z - DungeonFrame.ORIGIN - 15, DungeonFrame.PITCH)
            val slot = Links.index('S', tx, tz)
            if (slot >= 0 && slotBlockChanged(slot, oz, ox, inDoorY, oldSolid, newSolid)) changed = true
        }
        return changed
    }

    private fun slotBlockChanged(slot: Int, across: Int, along: Int, inDoorY: Boolean, oldSolid: Boolean, newSolid: Boolean): Boolean {
        if (along in DungeonFrame.DOOR_ALONG_MIN..DungeonFrame.DOOR_ALONG_MAX && inDoorY) {
            invalidateSlot(slot)
            LinkStats.invalidBlock++
            return true
        }
        var changed = false
        if (oldSolid && !newSolid) {
            broken[slot] = true
            changed = true
        }
        if (eventMode && across == DungeonFrame.TILE_SIZE && readsColumnAnyY(along)) {
            invalidateSlot(slot)
            LinkStats.invalidBlock++
            changed = true
        }
        return changed
    }

    // Chunk (cx, cz) loaded or unloaded (Fabric ClientChunkEvents): its slots are re-read on the next solve (an unloaded
    // chunk then reads UNKNOWN, as the poll did). Returns true when a slot was hit.
    fun onChunkChanged(cx: Int, cz: Int, loaded: Boolean): Boolean {
        var hit = false
        for (i in 0 until Links.COUNT) {
            if (SLOT_CHUNK_X[i] == cx && SLOT_CHUNK_Z[i] == cz) {
                invalidateSlot(i)
                hit = true
            }
        }
        if (hit) {
            if (loaded) LinkStats.invalidChunkLoad++ else LinkStats.invalidChunkUnload++
        }
        return hit
    }

    companion object {
        const val ALL_SLOTS = (1L shl Links.COUNT) - 1L

        // Chunk holding each slot's read cells: gap column, along 8..23 (one chunk: tileMin + 8 is chunk-aligned).
        private val SLOT_CHUNK_X = IntArray(Links.COUNT)
        private val SLOT_CHUNK_Z = IntArray(Links.COUNT)

        init {
            val eCount = (DungeonFrame.TILES - 1) * DungeonFrame.TILES
            for (i in 0 until Links.COUNT) {
                val e = i < eCount
                val axis = if (e) 'E' else 'S'
                val tx = if (e) i % (DungeonFrame.TILES - 1) else (i - eCount) % DungeonFrame.TILES
                val tz = if (e) i / (DungeonFrame.TILES - 1) else (i - eCount) / DungeonFrame.TILES
                SLOT_CHUNK_X[i] = Links.cellX(axis, tx, Links.MIDDLE) shr 4
                SLOT_CHUNK_Z[i] = Links.cellZ(axis, tz, Links.MIDDLE) shr 4
            }
        }

        @JvmStatic fun slotChunkX(slot: Int): Int = SLOT_CHUNK_X[slot]
        @JvmStatic fun slotChunkZ(slot: Int): Int = SLOT_CHUNK_Z[slot]

        // Along-wall offsets Links.read scans at every height: the MIDDLE column and the BESIDE columns.
        @JvmStatic
        fun readsColumnAnyY(along: Int): Boolean {
            if (along == Links.MIDDLE) return true
            for (b in Links.BESIDE) if (b == along) return true
            return false
        }
    }
}
