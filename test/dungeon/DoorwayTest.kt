package com.engineerclient.dungeon

import com.adm.features.impl.dungeon.map.DoorScan
import com.adm.features.impl.dungeon.map.tile.DoorRotation
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.utils.Colors
import com.adm.utils.IVec2
import kotlin.test.Test
import kotlin.test.assertEquals

class DoorwayTest {
    @Test fun everyBlockOfEveryDoorwayAndNoOther() {
        val expected = HashMap<Pair<Int, Int>, Int>()
        for (row in 0..5) for (col in 0..5) for (rotation in DoorRotation.entries) {
            val below = rotation == DoorRotation.Vertical
            if (if (below) row == 5 else col == 5) continue
            val door = DungeonDoor(IVec2(col, row), rotation, DoorType.Normal, Colors.WHITE)
            for (x in -1..1) for (z in -1..1)
                expected[door.worldX + x to door.worldZ + z] = door.originTileIndex * 2 + if (below) 1 else 0
        }
        for (x in -240..30) for (z in -240..30) assertEquals(expected[x to z] ?: -1, DoorScan.doorway(x, z), "$x $z")
    }
}
