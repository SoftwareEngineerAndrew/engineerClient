package com.engineerclient.dungeonpack.pack.rooms

// Mirrors ADM's WorldScan.getRoomCore so a pasted room can be checked headless. Anything added above a room's roof
// in the centre column, or a missing bedrock floor, changes the core and ADM names a different room.
object RoomCore {
    private const val AIR = "minecraft:air"

    fun hash(name: (Int) -> String?): Int {
        val sb = StringBuilder()
        var found = false
        var bedrock = 0
        var y = 140
        while (y >= 12) {
            val b = name(y)?.takeIf { it != AIR }
            if (!found) {
                if (b != null && b != "minecraft:gold_block") found = true else sb.append('0')
            }
            if (found) {
                if (b == null && bedrock >= 2 && y < 69) { repeat(y - 11) { sb.append('0') }; break }
                if (b == "minecraft:bedrock") bedrock++
                else {
                    bedrock = 0
                    if (b == "minecraft:oak_planks" || b == "minecraft:trapped_chest" || b == "minecraft:chest") { y--; continue }
                }
                sb.append("Block{").append(b ?: AIR).append('}')
            }
            y--
        }
        return sb.toString().hashCode()
    }

    fun ofStates(state: (Int) -> String?): Int = hash { y -> state(y)?.substringBefore('[') }

    // Rotation doesn't change it: a tile centre maps to a tile centre.
    fun ofVolume(volume: RoomVolume, x: Int, z: Int): Int = ofStates { y -> if (volume.contains(x, y, z)) volume.stateAt(x, y, z) else null }
}
