package com.engineerclient.dungeonpack.rooms

import com.engineerclient.dungeonpack.pack.DoorModel
import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.dungeonpack.pack.DoorKind

// 'E' joins (tx,tz) and (tx+1,tz), 'S' joins (tx,tz) and (tx,tz+1).
data class Slot(val axis: Char, val tx: Int, val tz: Int)

// A player head carries its texture hash (textures.minecraft.net/texture/<hash>).
class Edit(val x: Int, val y: Int, val z: Int, val state: String, val quarterTurns: Int = 0, val texture: String? = null)

data class Block(val state: String, val quarterTurns: Int = 0)

// Openings are three cells wide (offsets 14-16) and four tall (y 69-72); the 1-block gap column between tiles
// (min + 31) belongs to no room. Sides are named by WORLD compass side.
object DoorGeometry {

    private const val SIDES = "NESW"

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

    fun bodyEdits(slot: Slot, kind: DoorKind): List<Edit> {
        val block = DoorModel.bodyBlock(kind) ?: return emptyList()
        val (cx, cz) = DungeonFrame.doorSpot(slot.axis, slot.tx, slot.tz)
        return DoorModel.bodyCells(cx, cz).map { Edit(it.x, it.y, it.z, block) }
    }
}
