package com.engineerclient.dungeonpack.pack.rooms

// = ADM WorldScan.getRoomCore (FORMAT-rooms 8.2): centre-column hash ADM looks up in rooms.json to name a room; headless check.
// Mirrors rooms pack tooling core_core (reproduced 245/272 ADM cores; other 27 unseen variants). Anything above roof in centre
// column or missing bedrock floor changes core -> ADM names another room / none.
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

    // Rotation-invariant: tile centre maps to tile centre.
    fun ofVolume(volume: RoomVolume, x: Int, z: Int): Int = ofStates { y -> if (volume.contains(x, y, z)) volume.stateAt(x, y, z) else null }
}
