package com.engineerclient.dungeonpack.pack

// Door-as-blocks, single source for layout module (writes closed doors at chunk gen) + doors/state module (-> barrier -> air). Pure.
// Rooms pack holds doorways (design `slots`: opening 3w x 4h, band y69..72, threshold y68, lintel y73, frame cols at tile
// offsets 13, 17); door pack (doors.DoorPack) holds surrounding units (6 styles x normal/key, entrance, blood).
// Hypixel-measured (FORMAT-layouts 6.1, FORMAT-runstate 4): body 3x4x3 = 36 blocks, x cx±1, z cz±1, y 69..72; wither coal,
// blood red terracotta, entrance infested stone; on use all 36 -> barrier in 1t, -> air 14t later (15 entrance).
// Plain door = no body. Lintel y73 = what ADM reads as "door here".
object DoorModel {
    const val BODY_Y_MIN = DungeonFrame.DOOR_Y_MIN
    const val BODY_Y_MAX = DungeonFrame.DOOR_Y_MAX
    // body 3 wide x 3 deep
    const val HALF = 1
    const val BODY_SIZE = 36
    const val FALLING_BLOCK = "minecraft:barrier"
    const val AIR = "minecraft:air"

    // Closed-door block; null = no body.
    fun bodyBlock(kind: DoorKind): String? = when (kind) {
        DoorKind.WITHER, DoorKind.FAIRY -> "minecraft:coal_block"
        DoorKind.BLOOD -> "minecraft:red_terracotta"
        DoorKind.ENTRANCE -> "minecraft:infested_chiseled_stone_bricks"
        else -> null
    }

    // Stable order: y, z, x.
    fun bodyCells(cx: Int, cz: Int): List<Pos> = buildList(BODY_SIZE) {
        for (y in BODY_Y_MIN..BODY_Y_MAX) for (z in cz - HALF..cz + HALF) for (x in cx - HALF..cx + HALF) add(Pos(x, y, z))
    }
}
