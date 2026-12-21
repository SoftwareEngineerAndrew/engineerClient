package com.adm.features.impl.dungeon.map

import com.adm.AdmMod.mc
import com.adm.events.core.PostGuard
import com.adm.events.LevelEvent
import com.adm.events.LocationChangeEvent
import com.adm.events.RoomEnterEvent
import com.engineerclient.EngineerClient
import com.adm.events.TickEvent
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.RoomData
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.features.impl.dungeon.map.tile.RoomShape
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.IVec2
import com.adm.utils.devMessage
import com.adm.utils.skyblock.Island
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.world.level.block.Block
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.util.concurrent.ConcurrentHashMap

object WorldScan {

    var currentRoom: DungeonRoom? = null
        private set

    private const val UNMAPPED_CORE = -318865360
    private const val PENDING_CHUNKS_PER_TICK = 8
    private const val FALLBACK_TICKS = 10

    private val roomsByData = HashMap<RoomData, DungeonRoom>()
    private val pending = HashSet<IVec2>()
    @Volatile private var pendingDrainActive = false
    @Volatile private var refreshDue = false
    private val blockNames = ConcurrentHashMap<Block, String>()
    // tile index -> highest block of a room centre whose core matched nothing (PuzzleFallback may still name it)
    private val unknownTops = HashMap<Int, Int>()
    // rooms named by PuzzleFallback -> tile index; revoked if their puzzle's real room is identified later
    private val fallbackRooms = HashMap<DungeonRoom, Int>()
    private val fallbackConfirm = PuzzleFallback.Confirm()
    private var fallbackTicks = 0

    init {
        on<LevelEvent.Load> {
            roomsByData.clear()
            unknownTops.clear()
            fallbackRooms.clear()
            fallbackConfirm.reset()
            fallbackTicks = 0
            pending.clear()
            pendingDrainActive = false
            currentRoom = null
        }

        on<TickEvent.End> {
            // before trackRoom, so a room named this tick gets its RoomEnterEvent this tick
            if (unknownTops.isNotEmpty() && DungeonUtils.inClear && ++fallbackTicks % FALLBACK_TICKS == 0) resolveNamelessPuzzle()
            trackRoom()
        }

        ClientChunkEvents.CHUNK_LOAD.register { _, chunk ->
            val cx = chunk.pos.x
            val cz = chunk.pos.z
            if (!isRoomCenterChunk(cx, cz)) return@register
            pending.add(IVec2(cx, cz))
            if (DungeonUtils.inDungeons) pendingDrainActive = true
        }

        ClientChunkEvents.CHUNK_UNLOAD.register { _, chunk ->
            val cx = chunk.pos.x
            val cz = chunk.pos.z
            if (isRoomCenterChunk(cx, cz)) pending.remove(IVec2(cx, cz))
        }

        on<LocationChangeEvent> {
            if (DungeonUtils.inDungeons && pending.isNotEmpty()) {
                pendingDrainActive = true
                drainPending(PENDING_CHUNKS_PER_TICK)
            } else {
                pendingDrainActive = false
                pending.clear()
            }
        }

        // room chunks arrive together on join; spread pending scans across ticks (< 2ms/tick) and batch refresh once
        on<TickEvent.End> {
            if (pendingDrainActive) {
                if (DungeonUtils.inDungeons) drainPending(PENDING_CHUNKS_PER_TICK)
                else {
                    pendingDrainActive = false
                    pending.clear()
                }
            }
            if (!refreshDue) return@on
            refreshDue = false
            DungeonScan.refresh()
        }
    }

    // named so other mods can hook it (ascentclient redirects the player position reads); lambda class numbers shift on any edit
    private fun trackRoom() {
        val player = mc.player ?: return
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) {
            if (currentRoom != null) {
                currentRoom = null
                if (PostGuard.wants<RoomEnterEvent>()) RoomEnterEvent(null).postAndCatch()
            }
            return
        }

        val rooms = DungeonScan.rooms
        for (i in 0 until rooms.size) {
            val room = rooms[i]
            if (room.shape == RoomShape.OneByOne && (room.rotation == null || room.clayPos == null) && room.highestBlock != null) room.get1x1Rotation()
        }

        val col = (player.blockX + 201) shr 5
        val row = (player.blockZ + 201) shr 5
        if (col !in 0..5 || row !in 0..5) return
        val room = DungeonScan.tiles[row * 6 + col].room ?: return
        if (room === currentRoom || room.rotation == null || room.clayPos == null) return
        val top = room.highestBlock ?: return
        if (player.blockY > top - 10 && !LocationUtils.isCurrentArea(Island.SinglePlayer)) return

        currentRoom = room
        room.walkedInto = true
        if (PostGuard.wants<RoomEnterEvent>()) RoomEnterEvent(room).postAndCatch()
        devMessage("${room.data?.name ?: room.type} - ${room.rotation} || clay: ${room.clayPos}")
    }

    private fun drainPending(budget: Int) {
        val level = mc.level ?: run {
            pendingDrainActive = false
            pending.clear()
            return
        }
        val it = pending.iterator()
        var done = 0
        while (it.hasNext() && done < budget) {
            val pos = it.next()
            it.remove()
            val chunk = level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.FULL, false) ?: continue
            scan(chunk)
            done++
        }
        if (!it.hasNext()) {
            pendingDrainActive = false
        }
    }

    private fun isRoomCenterChunk(cx: Int, cz: Int): Boolean =
        cx in -12..-2 && cz in -12..-2 && (cx and 1) == 0 && (cz and 1) == 0

    private fun scan(chunk: LevelChunk) {
        val cx = chunk.pos.x
        val cz = chunk.pos.z
        if (!isRoomCenterChunk(cx, cz)) return
        val tile = DungeonScan.tiles[(cz / 2 + 6) * 6 + cx / 2 + 6]
        if (tile.room?.data == null) identify(chunk, tile.position, IVec2(cx * 16 + 7, cz * 16 + 7))
    }

    private fun identify(chunk: LevelChunk, tilePos: IVec2, column: IVec2) {
        val (core, top) = getRoomCore(chunk, column)
        val data = RoomData.getRoomData(core)
        if (data == null) {
            if (core != UNMAPPED_CORE) {
                devMessage("Unknown room data for core: $core ${IVec2(chunk.pos.x, chunk.pos.z)}")
                unknownTops[tilePos.z * 6 + tilePos.x] = top
            }
            return
        }

        if (ClickGUIModule.dungeonCoresLogging) mc.execute { DungeonScan.recordRoomCore(data.name, core, getRoomCoreBlocks(chunk, column)) }
        unknownTops.remove(tilePos.z * 6 + tilePos.x)
        assign(data, tilePos, top)
    }

    // The one nameless puzzle room gets the one tab puzzle no identified room has (PuzzleFallback); its rotation then comes
    // from the clay block like any 1x1, so RoomEnterEvent and the solvers work as for an identified room.
    private fun resolveNamelessPuzzle() {
        var nameless: DungeonRoom? = null
        var count = 0
        for (room in DungeonScan.rooms) {
            if (room.data == null && room.type == RoomType.PUZZLE) { nameless = room; count++ }
        }
        val room = nameless ?: return fallbackConfirm.reset()
        if (count != 1 || room.tiles.size != 1) return fallbackConfirm.reset()
        val tilePos = room.tiles[0]
        val index = tilePos.z * 6 + tilePos.x
        val top = unknownTops[index] ?: return fallbackConfirm.reset()
        val puzzles = ArrayList<PuzzleFallback.MapPuzzle>(8)
        for (other in DungeonScan.rooms) if (other.type == RoomType.PUZZLE) puzzles += PuzzleFallback.MapPuzzle(other.data?.name, other.mapSeen)
        val name = PuzzleFallback.resolve(DungeonUtils.puzzles.map { it.displayName }, puzzles)
        if (!fallbackConfirm.confirm(name, index) || name == null) return
        val data = RoomData.puzzleByName(name) ?: run {
            EngineerClient.logger.warn("[MAP][PUZZLE_FALLBACK][NO_DATA] name={} (tab name missing from rooms.json)", name)
            fallbackConfirm.reset()
            return
        }
        EngineerClient.logger.info("[MAP][PUZZLE_FALLBACK] name={} tile={},{} top={} puzzles={}", name, tilePos.x, tilePos.z, top, puzzles.size)
        devMessage("Named unknown puzzle room from the tab: $name")
        unknownTops.remove(index)
        fallbackConfirm.reset()
        assign(data, tilePos, top)
        roomsByData[data]?.let { fallbackRooms[it] = index }
    }

    // Tripwire: the real room of a puzzle the fallback already gave away was identified by its core, so the fallback
    // guessed wrong. Strip the guess (data, geometry) and put the tile back in the unknown set before the real room is
    // assigned, instead of merging two rooms into one.
    private fun revokeFallback(room: DungeonRoom, data: RoomData) {
        val index = fallbackRooms.remove(room) ?: return
        EngineerClient.logger.warn("[MAP][PUZZLE_FALLBACK][REVOKED] name={} tile={} (real room identified elsewhere)", data.name, index)
        roomsByData.remove(data)
        room.highestBlock?.let { unknownTops[index] = it }
        room.data = null
        room.rotation = null
        room.clayPos = null
        room.highestBlock = null
        room.foundSecrets = null
        if (currentRoom === room) {
            currentRoom = null
            if (PostGuard.wants<RoomEnterEvent>()) RoomEnterEvent(null).postAndCatch()
        }
    }

    private fun assign(data: RoomData, tilePos: IVec2, top: Int) {
        val tile = DungeonScan.tiles[tilePos.z * 6 + tilePos.x]
        roomsByData[data]?.let { held -> if (held !== tile.room && held in fallbackRooms) revokeFallback(held, data) }
        val room = roomsByData.getOrPut(data) {
            tile.room?.also {
                it.data = data
                it.type = data.type
            } ?: DungeonRoom(data.type, tilePos, data).also { DungeonScan.rooms.add(it); DungeonRoom.version++ }
        }

        if (tile.room !== room) {
            room.highestBlock = top
            tile.room = room
            room.addSegment(tile)
        } else if (room.highestBlock == null) {
            room.highestBlock = top
            if (room.tiles.size == data.shape.tileAmount) room.inferLayout(top)
        }

        if (room.data == null) {
            room.data = data
            room.type = data.type
        }

        refreshDue = true
    }

    fun getRoomCore(chunk: LevelChunk, position: IVec2): Pair<Int, Int> {
        // = String.hashCode of column text (block names, '0' per skipped air), no string built
        var hash = 0
        var top = 0
        var started = false
        var bedrockRun = 0
        val x = position.x
        val z = position.z

        for (y in 140 downTo 12) {
            val state = chunk.stateAt(x, y, z)
            val block = state.block
            if (!started) {
                if (state.isAir || block === Blocks.GOLD_BLOCK) {
                    hash = 31 * hash + '0'.code
                    continue
                }
                started = true
                top = y
            }
            if (state.isAir && bedrockRun >= 2 && y < 69) {
                repeat(y - 11) { hash = 31 * hash + '0'.code }
                break
            }
            if (block === Blocks.BEDROCK) bedrockRun++
            else {
                bedrockRun = 0
                if (block === Blocks.OAK_PLANKS || block === Blocks.TRAPPED_CHEST || block === Blocks.CHEST) continue
            }
            val name = blockNames.getOrPut(block) { block.toString() }
            for (c in name) hash = 31 * hash + c.code
        }
        return hash to top
    }

    fun getRoomCoreBlocks(chunk: LevelChunk, position: IVec2): List<String> =
        (160 downTo 12).map { y -> chunk.stateAt(position.x, y, position.z).block.descriptionId }

    private fun LevelChunk.stateAt(x: Int, y: Int, z: Int): BlockState {
        val index = getSectionIndex(y)
        if (index < 0 || index >= sections.size) return Blocks.AIR.defaultBlockState()
        val section = sections[index]
        return if (section.hasOnlyAir()) Blocks.AIR.defaultBlockState() else section.getBlockState(x and 15, y and 15, z and 15)
    }
}
