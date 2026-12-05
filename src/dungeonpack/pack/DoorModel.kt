package com.engineerclient.dungeonpack.pack


// Measured on Hypixel: the body is 3 x 4 x 3 (36 blocks) around the slot centre, y 69..72; on use all 36 become
// barrier in one tick and air 14 ticks later (15 for the entrance). The lintel at y 73 is what ADM reads as a door.
object DoorModel {
    const val BODY_Y_MIN = DungeonFrame.DOOR_Y_MIN
    const val BODY_Y_MAX = DungeonFrame.DOOR_Y_MAX
    const val HALF = 1
    const val BODY_SIZE = 36
    const val FALLING_BLOCK = "minecraft:barrier"
    const val AIR = "minecraft:air"

    fun bodyBlock(kind: DoorKind): String? = when (kind) {
        DoorKind.WITHER, DoorKind.FAIRY -> "minecraft:coal_block"
        DoorKind.BLOOD -> "minecraft:red_terracotta"
        DoorKind.ENTRANCE -> "minecraft:infested_chiseled_stone_bricks"
        else -> null
    }

    // Stable order: y, then z, then x.
    fun bodyCells(cx: Int, cz: Int): List<Pos> = buildList(BODY_SIZE) {
        for (y in BODY_Y_MIN..BODY_Y_MAX) for (z in cz - HALF..cz + HALF) for (x in cx - HALF..cx + HALF) add(Pos(x, y, z))
    }
}
