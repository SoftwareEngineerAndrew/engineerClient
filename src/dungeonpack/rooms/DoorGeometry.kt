package com.engineerclient.dungeonpack.rooms

import com.engineerclient.dungeonpack.pack.DoorModel
import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.dungeonpack.pack.DoorKind

// One of 60 door slots (FORMAT-layouts §2): 'E' joins (tx,tz)-(tx+1,tz), 'S' joins (tx,tz)-(tx,tz+1).
data class Slot(val axis: Char, val tx: Int, val tz: Int)

// Block written over pasted rooms: canonical state turned quarterTurns CW (0 = already world frame); head texture = textures.minecraft.net/texture/<hash>.
class Edit(val x: Int, val y: Int, val z: Int, val state: String, val quarterTurns: Int = 0, val texture: String? = null)

data class Block(val state: String, val quarterTurns: Int = 0)

// Pure (MC-free) for headless tests. Opening centred on tile side (FORMAT-rooms §7.3): 3 wide (offsets 14-16), 4 tall (y69-72); frame cols at 13,17, lintel y73, threshold y68.
// 1-block gap column between tiles (min+31) in no room volume; door body (DoorModel) = that column + both rooms' edge planes. Sides named by WORLD compass (N=-z, E=+x).
object DoorGeometry {

    private const val SIDES = "NESW"

    // CW from above: N->E->S->W.
    fun turn(side: Char, quarterTurns: Int): Char {
        val i = SIDES.indexOf(side)
        require(i >= 0) { "side must be N, E, S or W, not '$side'" }
        return SIDES[(i + quarterTurns).mod(4)]
    }

    fun slotOf(tx: Int, tz: Int, side: Char): Slot? {
        val s = when (side) {
            'E' -> Slot('E', tx, tz)
            'W' -> Slot('E', tx - 1, tz)
            'S' -> Slot('S', tx, tz)
            'N' -> Slot('S', tx, tz - 1)
            else -> throw IllegalArgumentException("side must be N, E, S or W, not '$side'")
        }
        return s.takeIf { DungeonFrame.isSlot(it.axis, it.tx, it.tz) }
    }

    // 36 blocks around slot centre; empty if kind has no body.
    fun bodyEdits(slot: Slot, kind: DoorKind): List<Edit> {
        val block = DoorModel.bodyBlock(kind) ?: return emptyList()
        val (cx, cz) = DungeonFrame.doorSpot(slot.axis, slot.tx, slot.tz)
        return DoorModel.bodyCells(cx, cz).map { Edit(it.x, it.y, it.z, block) }
    }
}
