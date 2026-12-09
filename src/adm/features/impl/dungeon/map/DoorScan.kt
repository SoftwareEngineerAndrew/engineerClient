package com.adm.features.impl.dungeon.map

import com.adm.AdmMod.mc
import com.adm.events.LevelEvent
import com.adm.events.MapUpdateEvent
import com.adm.events.RoomEnterEvent
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.tile.DoorRotation
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Colors
import com.adm.utils.IVec2
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.InfestedBlock
import net.minecraft.world.level.chunk.ChunkAccess
import net.minecraft.world.level.chunk.status.ChunkStatus

// Reads doors from world blocks before map shows them -> rooms behind seen room's doors appear as unknown early.
object DoorScan {
    // edge = tile*2 (+1 = edge below tile, else right of tile)
    private const val EDGES = 72
    private const val UNLOADED = -1
    private val decided = BooleanArray(EDGES)
    private val found = arrayOfNulls<DoorType>(EDGES)
    private const val AIR_READS = 3
    private val airReads = IntArray(EDGES)
    @Volatile private var anyDoor = false
    private var ticks = 0
    private val probe = BlockPos.MutableBlockPos()
    private val bloodClay: Block by lazy { Blocks.DYED_TERRACOTTA.pick(DyeColor.RED) }

    init {
        on<LevelEvent.Load> {
            decided.fill(false)
            found.fill(null)
            airReads.fill(0)
            anyDoor = false
        }
        on<RoomEnterEvent> { reveal() }
        on<MapUpdateEvent> { reveal() }
        on<TickEvent.End>(gate = com.adm.events.core.GateState.CLEAR) { // gate: returns at once unless inDungeons && !inBoss
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@on
            mc.player?.let { if (it.blockY in 69..72) seeFairy(doorway(it.blockX, it.blockZ)) }
            if (++ticks % 10 != 0) return@on
            val level = mc.level ?: return@on
            if (read(level)) reveal()
        }
    }

    // fairy room's free door doesn't discover it -> its other doors would wait until past doorway
    private fun seeFairy(edge: Int) {
        if (edge < 0) return
        val t = edge shr 1
        val a = DungeonScan.tiles[t].room
        val b = DungeonScan.tiles[if (edge and 1 == 1) t + 6 else t + 1].room
        val fairy = if (a?.type == RoomType.FAIRY) a else if (b?.type == RoomType.FAIRY) b else return
        if (fairy.walkedInto) return
        fairy.walkedInto = true
        reveal()
        DungeonScan.updateViewableDoors()
    }

    internal fun doorway(x: Int, z: Int): Int {
        val dx = x + 201
        val dz = z + 201
        val below = dx and 31 in 15..17 && (dz + 1) and 31 <= 2
        if (!below && !(dz and 31 in 15..17 && (dx + 1) and 31 <= 2)) return -1
        val col = if (below) dx shr 5 else ((dx + 1) shr 5) - 1
        val row = if (below) ((dz + 1) shr 5) - 1 else dz shr 5
        if (col !in 0..(if (below) 5 else 4) || row !in 0..(if (below) 4 else 5)) return -1
        return (row * 6 + col) * 2 + if (below) 1 else 0
    }

    // key door needs now, from blocks (map lags; map shows fairy room's locked doors as fairy). null = none
    fun lock(level: Level, door: DungeonDoor): DoorType? =
        if (fairyEntrance(DungeonScan.tiles.getOrNull(door.originTileIndex)?.room, DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room)) DoorType.Wither
        else lock(level.getBlockState(probe.set(door.worldX, 69, door.worldZ)).block, door.type)

    // door into unentered fairy room: open doorway, map shows it wither. Fairy drops no key -> key must be held before it, spent on the coal door out
    internal fun fairyEntrance(a: DungeonRoom?, b: DungeonRoom?): Boolean {
        val fairy = if (a?.type == RoomType.FAIRY) a else if (b?.type == RoomType.FAIRY) b else return false
        val other = if (fairy === a) b else a
        return !fairy.walkedInto && other?.isViewable == true
    }

    internal fun lock(body: Block, onMap: DoorType): DoorType? = when {
        body === Blocks.COAL_BLOCK -> DoorType.Wither
        body === bloodClay -> DoorType.Blood
        body === Blocks.VOID_AIR -> onMap.takeIf { it == DoorType.Wither || it == DoorType.Blood }
        else -> null
    }

    private fun read(level: Level): Boolean {
        var any = false
        for (edge in 0 until EDGES) {
            if (decided[edge]) continue
            val t = edge shr 1
            val below = edge and 1 == 1
            val col = t % 6
            val row = t / 6
            if (if (below) row == 5 else col == 5) continue
            val a = DungeonScan.tiles[t].room
            val b = DungeonScan.tiles[if (below) t + 6 else t + 1].room
            if (a === b || partial(a, b) || partial(b, a)) continue

            val x = col * 32 - 185 + if (below) 0 else 16
            val z = row * 32 - 185 + if (below) 16 else 0
            val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: continue
            val top = surface(chunk, x, z)
            if (top == UNLOADED) continue
            // chunk may load before blocks arrive: all-air column counts only after staying air (AIR_READS)
            if (top == 0 && ++airReads[edge] < AIR_READS) continue

            val gap = gap(level, x, z, below)
            if (gap === Blocks.VOID_AIR) continue
            val fairy = a?.type == RoomType.FAIRY || b?.type == RoomType.FAIRY
            val type = when {
                gap == null -> null
                gap === bloodClay -> DoorType.Blood
                gap === Blocks.COAL_BLOCK -> if (fairy) DoorType.Fairy else DoorType.Wither
                gap === Blocks.AIR || gap === Blocks.BARRIER || gap is InfestedBlock -> if (fairy) DoorType.Fairy else DoorType.Normal
                else -> null
            }
            found[edge] = type
            decided[edge] = true
            if (type != null) {
                anyDoor = true
                any = true
            }
        }
        return any
    }

    private fun reveal() {
        if (!DungeonUtils.inDungeons || !anyDoor) return
        var added = false
        for (edge in 0 until EDGES) {
            val type = found[edge] ?: continue
            val t = edge shr 1
            val rotation = if (edge and 1 == 0) DoorRotation.Horizontal else DoorRotation.Vertical
            val step = rotation.offset
            if (!visible(DungeonScan.tiles[t].room) && !visible(DungeonScan.tiles[t + step.x + step.z * 6].room)) continue
            val col = t % 6
            val row = t / 6
            val key = IVec2(2 * col - 12 + step.x, 2 * row - 12 + step.z)
            if (DungeonScan.doors.containsKey(key) || key in DungeonScan.mapNoDoors) continue
            if (DoorEdits.add(DungeonScan.doors, key, DungeonDoor(IVec2(col, row), rotation, type, Colors.WHITE))) added = true
        }
        if (added) DungeonScan.updateViewableDoors()
    }

    // beside unknown tile, room missing tiles may span both sides: Well's middle looks like a door
    private fun partial(room: DungeonRoom?, other: DungeonRoom?): Boolean {
        if (room == null || other != null) return false
        val need = room.data?.shape?.tileAmount ?: return false
        return room.tiles.size < need
    }

    private fun visible(room: DungeonRoom?) = room != null && room.isViewable

    // door = 3w x 4h gap (y69-72) in shared wall under lintel (y73), one block type: air=open, infested stone=entrance, coal|red terracotta=shut, barrier=falling. No door -> wall; inside one room -> no wall beside
    private fun gap(level: Level, x: Int, z: Int, alongX: Boolean): Block? {
        fun at(x: Int, y: Int, z: Int) = level.getBlockState(probe.set(x, y, z)).block
        val lintel = at(x, 73, z)
        if (lintel === Blocks.VOID_AIR) return Blocks.VOID_AIR
        if (lintel === Blocks.AIR) return null
        val body = at(x, 69, z)
        for (y in 70..72) if (at(x, y, z) !== body) return null
        for (side in intArrayOf(-2, 2)) {
            val wall = if (alongX) at(x + side, 70, z) else at(x, 70, z + side)
            if (wall === Blocks.VOID_AIR) return Blocks.VOID_AIR
            if (wall === Blocks.AIR) return null
        }
        return body
    }

    private fun surface(chunk: ChunkAccess, x: Int, z: Int): Int {
        for (y in 160 downTo 11) {
            val block = chunk.getBlockState(probe.set(x, y, z)).block
            if (block === Blocks.VOID_AIR) return UNLOADED
            if (block !== Blocks.AIR) return y
        }
        return 0
    }
}
