package com.adm.features.impl.dungeon.map

import com.adm.features.impl.dungeon.map.tile.DoorRotation
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.utils.Colors
import com.adm.utils.IVec2

/**
 * Every write to the scanned door set (DungeonScan.doors) goes through here so [version] is bumped at the write, in the same
 * frame: a door added (map packet / world scan), removed (map says no door), its type changed in place (map recolour), or the
 * set cleared (world load). DoorHighlight keys its retained door layer (and its lock cache) on it. Was: a door COUNT compared
 * once per TickEvent.End, which showed new doors up to a tick late and missed same-count swaps and in-place type changes.
 * Writers: client thread (MapScan marshals map packets with mc.execute; DoorScan/WorldScan run on tick/frame).
 */
object DoorEdits {
    @JvmField @Volatile var version = 0
    // per-cause counters (Overlay Engine HUD / prof): how the version moved
    @JvmField var adds = 0L
    @JvmField var removes = 0L
    @JvmField var typeChanges = 0L
    @JvmField var clears = 0L

    private fun changed() { version++ }

    /** Adds [door] at [key] unless one is already there. True when it was added. */
    fun add(doors: MutableMap<IVec2, DungeonDoor>, key: IVec2, door: DungeonDoor): Boolean {
        if (doors.putIfAbsent(key, door) != null) return false
        adds++
        changed()
        return true
    }

    /** Removes the door at [key]. True when there was one. */
    fun remove(doors: MutableMap<IVec2, DungeonDoor>, key: IVec2): Boolean {
        if (doors.remove(key) == null) return false
        removes++
        changed()
        return true
    }

    /** The map shows a door of [type] at [key]: added if missing, else its type set (bumped only when it actually changed). */
    fun mark(doors: MutableMap<IVec2, DungeonDoor>, key: IVec2, col: Int, row: Int, rotation: DoorRotation, type: DoorType) {
        val door = doors[key] ?: run {
            val fresh = DungeonDoor(IVec2(col, row), rotation, type, Colors.WHITE)
            val raced = doors.putIfAbsent(key, fresh)
            if (raced == null) { adds++; changed(); return }
            raced
        }
        setType(door, type)
    }

    fun setType(door: DungeonDoor, type: DoorType) {
        if (door.type == type) return
        door.type = type
        typeChanges++
        changed()
    }

    fun clear(doors: MutableMap<IVec2, DungeonDoor>) {
        doors.clear()
        clears++
        changed()
    }
}
