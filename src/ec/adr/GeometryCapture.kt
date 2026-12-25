package com.engineerclient.adr

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.InfestedBlock
import net.minecraft.world.level.chunk.status.ChunkStatus

// Rooms/boss identical every run (server room library) -> only 2 blocks per door spot sent; viewer builds rest. Then block updates only.
class GeometryCapture(private val emit: (String) -> Unit) {

    // Mid of each inner tile edge, box DOOR_ALONG either side x DOOR_ACROSS into each room; centre column read. spot: x0, z0, w, d.
    private val doorSpots = ArrayList<IntArray>().apply {
        val across = 2 * DOOR_ACROSS + 1; val along = 2 * DOOR_ALONG + 1
        for (i in 1..5) for (j in 0..5) {
            val gap = GRID_ORIGIN - 1 + 32 * i; val mid = GRID_ORIGIN + 32 * j + 15
            add(intArrayOf(gap - DOOR_ACROSS, mid - DOOR_ALONG, across, along))
            add(intArrayOf(mid - DOOR_ALONG, gap - DOOR_ACROSS, along, across))
        }
    }
    private val doorsDone = HashSet<Int>()

    // Each spot once when chunk arrives. y73 = frame top (only with door; block = style: stone bricks/cobble/planks, red wool blood).
    // y69 = door: coal wither, red terracotta blood, infested stone entrance, barrier falling, air open. Verified on thousands of doors.
    // line {"k":"dslots","t":t,"d":[[x,z,what,top],...]}, what: "-" none,"n" open,"w" wither,"b" blood,"e" entrance,"f" falling.
    private fun readDoors(level: ClientLevel, t: Int) {
        val read = ArrayList<String>()
        for ((i, spot) in doorSpots.withIndex()) {
            if (i in doorsDone) continue
            val x = spot[0] + spot[2] / 2; val z = spot[1] + spot[3] / 2
            if (!loaded(level, x, z, 1, 1)) continue
            doorsDone += i
            val top = level.getBlockState(BlockPos(x, 73, z))
            val door = level.getBlockState(BlockPos(x, 69, z)).block
            val what = when {
                top.isAir -> "-"
                door == Blocks.COAL_BLOCK -> "w"
                door == Blocks.DYED_TERRACOTTA.red() -> "b"
                door is InfestedBlock -> "e"
                door == Blocks.BARRIER -> "f"
                else -> "n"
            }
            val topName = if (top.isAir) "" else BuiltInRegistries.BLOCK.getKey(top.block).toString()
            read += "[$x,$z,\"$what\",${jsonString(topName)}]"
        }
        if (read.isNotEmpty()) emit("""{"k":"dslots","t":$t,"d":[${read.joinToString(",")}]}""")
    }

    fun tick(level: ClientLevel, t: Int) {
        if (t % 10 == 0) readDoors(level, t)
    }

    private fun loaded(level: ClientLevel, x0: Int, z0: Int, w: Int, d: Int): Boolean {
        for (cx in (x0 shr 4)..((x0 + w - 1) shr 4)) for (cz in (z0 shr 4)..((z0 + d - 1) shr 4))
            if (level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) == null) return false
        return true
    }

    companion object {
        // tile i covers [ORIGIN+32i, ORIGIN+32i+30]; gaps between.
        const val GRID_ORIGIN = -200
        const val DOOR_ALONG = 3
        const val DOOR_ACROSS = 2

        fun jsonString(s: String): String {
            val sb = StringBuilder(s.length + 2).append('"')
            for (ch in s) when {
                ch == '"' -> sb.append("\\\"")
                ch == '\\' -> sb.append("\\\\")
                ch < ' ' -> sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", ch.code))
                else -> sb.append(ch)
            }
            return sb.append('"').toString()
        }
    }
}
