package com.adm.features.impl.dungeon.map

import com.adm.AdmMod
import com.adm.AdmMod.mc
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.features.impl.render.ClickGUIModule
import com.adm.utils.*
import com.adm.utils.Color.Companion.darker
import com.adm.utils.JsonResourceLoader.defaultGson
import com.adm.utils.skyblock.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.misc.DiskWrites
import com.google.gson.reflect.TypeToken
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.*
import net.minecraft.world.level.chunk.*
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.level.saveddata.maps.*
import java.io.File
import java.util.concurrent.*

object DungeonScan {
    const val ROOM_SPACING = 4
    var roomSize = 16; val roomGap get() = roomSize + ROOM_SPACING; val connectionGap get() = roomSize + ROOM_SPACING / 2; var startX = 5; var startY = 5
    val tiles = Array(36) { DungeonTile(IVec2(it % 6, it / 6)) }
    val rooms = CopyOnWriteArrayList<DungeonRoom>(); val doors = ConcurrentHashMap<IVec2, DungeonDoor>()
    val mapNoDoors: MutableSet<IVec2> = ConcurrentHashMap.newKeySet()
    val viewableDoors = CopyOnWriteArrayList<Pair<DungeonDoor, Color>>(); val pathHints = CopyOnWriteArrayList<DungeonTile>()
    private val coresFile = File(AdmMod.configFile, "room-cores.json")
    val roomCores: MutableMap<String, MutableList<Map<Int, List<String>>>> by lazy {
        runCatching { defaultGson.fromJson<MutableMap<String, MutableList<Map<Int, List<String>>>>>(coresFile.readText(), object : TypeToken<MutableMap<String, MutableList<Map<Int, List<String>>>>>() {}.type) }.getOrNull() ?: mutableMapOf()
    }
    private var dimBloodSource = 0; private var dimBlood: Color? = null

    init {
        on<LevelEvent.Load> { for (i in tiles.indices) tiles[i] = DungeonTile(IVec2(i % 6, i / 6)); rooms.clear(); doors.clear(); mapNoDoors.clear(); viewableDoors.clear(); pathHints.clear(); roomSize = 16; startX = 5; startY = 5 }
        on<FloorEnterEvent> { initClient(floor) }; on<RoomEnterEvent> { if (room != null) updateViewableDoors() }; on<MapUpdateEvent> { updateViewableDoors() }
        EventBus.subscribe(WorldScan); EventBus.subscribe(MapScan); EventBus.subscribe(SpecialColumn); EventBus.subscribe(DoorScan)
    }

    fun preloadRoomCores() { check(roomCores.size >= 0) }
    fun recordRoomCore(name: String, core: Int, blocks: List<String>) {
        val known = roomCores.getOrPut(name) { mutableListOf() }; if (known.any { it.containsKey(core) }) return
        known.add(mapOf(core to blocks)); val json = defaultGson.toJson(roomCores); DiskWrites.write { coresFile.parentFile.mkdirs(); coresFile.writeText(json) }
    }
    fun initClient(floor: Floor) { val n = floor.floorNumber; roomSize = if (n <= 3) 18 else 16; startX = if (n <= 1) 22 else if (n <= 3) 11 else 5; startY = when (n) { 0 -> 22; 1, 2, 3 -> 11; 4 -> 16; else -> 5 } }
    fun refresh() { updateViewableDoors(); SpecialColumn.update() }

    fun updateViewableDoors() {
        val hints = ArrayList<DungeonTile>()
        for (door in doors.values) {
            val from = tiles[door.originTileIndex]; val to = tiles[door.destinationTileIndex]; val fr = from.room; val tr = to.room
            val fs = fr?.isViewable == true; val ts = tr?.isViewable == true; if (!fs && !ts) continue; if (!fs) hints.add(from) else if (!ts) hints.add(to); val both = fs && ts
            door.color = when (door.type) {
                DoorType.Wither -> DungeonMap.witherDoorColor; DoorType.Blood -> if (both) DungeonMap.bloodDoorColor else dimmedBlood(); DoorType.Fairy -> DungeonMap.fairyDoorColor
                DoorType.Normal -> when { !both -> DungeonMap.unknownDoorColor; fr != null && fr.type != RoomType.NORMAL && fr.type != RoomType.FAIRY -> roomTypeColor(fr.type); tr != null && tr.type != RoomType.NORMAL && tr.type != RoomType.FAIRY -> roomTypeColor(tr.type); else -> DungeonMap.normalDoorColor }
            }
        }; pathHints.clear(); pathHints.addAll(hints)
    }
    private fun dimmedBlood() = DungeonMap.bloodDoorColor.let { s -> dimBlood?.takeIf { dimBloodSource == s.rgba } ?: s.darker(0.5f).also { dimBlood = it; dimBloodSource = s.rgba } }
}

object DoorGraph {
    var version = 0; private set; private var print = 0L; private var links = HashMap<DungeonRoom, MutableSet<DungeonRoom>>()
    fun roomAt(tile: Int) = DungeonScan.tiles.getOrNull(tile)?.room
    fun links(): Map<DungeonRoom, Set<DungeonRoom>> {
        var h = DungeonScan.doors.size.toLong() * 31 + DungeonScan.rooms.size
        for (d in DungeonScan.doors.values) h = ((h * 31 + System.identityHashCode(roomAt(d.originTileIndex))) * 31 + System.identityHashCode(roomAt(d.destinationTileIndex))) * 31 + d.type.ordinal
        for (r in DungeonScan.rooms) h = h * 31 + r.type.ordinal
        if (h != print) {
            print = h; version++; val next = HashMap<DungeonRoom, MutableSet<DungeonRoom>>()
            for (d in DungeonScan.doors.values) { val a = roomAt(d.originTileIndex) ?: continue; val b = roomAt(d.destinationTileIndex) ?: continue; if (a !== b) { next.getOrPut(a) { HashSet() } += b; next.getOrPut(b) { HashSet() } += a } }
            links = next
        }; return links
    }
}

object SpecialColumn {
    val openedSpecialRooms = mutableSetOf<DungeonRoom>(); var discoveredFullSpecialColumn = 0; var columnRoomCount = 0; var discovered1x1s = 0; var column = -1
    internal const val CHAMPION = 0; internal const val TRAP = 1; internal const val PUZZLE = 2
    init { on<LevelEvent.Load> { unload() }; on<RoomEnterEvent> { if (room != null) update() }; on<MapUpdateEvent> { update() } }
    fun unload() { column = -1; discoveredFullSpecialColumn = 0; discovered1x1s = 0; openedSpecialRooms.clear(); columnRoomCount = 0 }
    private val gridWidth get() = if (DungeonScan.startX == 5) 6 else 5
    private val hasTrap get() = (DungeonUtils.floor?.floorNumber ?: 7) >= 3
    private fun specialCount(puzzles: Int) = puzzles + if (hasTrap) 2 else 1

    fun update() {
        val width = gridWidth; val grid = DungeonScan.tiles
        for (i in grid.indices) {
            val room = grid[i].room ?: continue; if (room.isKnown1x1 || room.isViewable || room.data?.shape.let { it != null && it != RoomShape.OneByOne }) continue
            val x = i % 6; val z = i / 6
            if (!((x < 5 && seenOther(i + 1, room)) || (x > 0 && seenOther(i - 1, room)) || (z < 5 && seenOther(i + 6, room)) || (z > 0 && seenOther(i - 6, room)))) continue
            if (x == column) { if (doorToSeen(i, room)) { room.isKnown1x1 = true; discovered1x1s++; columnRoomCount++ } } else if (enclosed(x, z, width, room)) { room.isKnown1x1 = true; discovered1x1s++ }
        }
        for (r in DungeonScan.rooms) if ((r.type == RoomType.CHAMPION || r.type == RoomType.TRAP || r.type == RoomType.PUZZLE) && r.isViewable) openedSpecialRooms.add(r)
        discoveredFullSpecialColumn = when { discovered1x1s == specialCount(DungeonUtils.puzzleCount) -> width; column != -1 -> (0 until width).count { z -> DungeonScan.tiles[column + z * 6].room?.let { !it.isViewable } == true }; else -> 0 }
    }
    private fun seenOther(i: Int, s: DungeonRoom) = DungeonScan.tiles[i].room.let { it != null && it !== s && it.isViewable }
    private fun doorToSeen(i: Int, s: DungeonRoom) = DungeonScan.doors.values.any { d -> val o = when (i) { d.originTileIndex -> d.destinationTileIndex; d.destinationTileIndex -> d.originTileIndex; else -> -1 }; o in 0..35 && seenOther(o, s) }
    private fun isHint(x: Int, z: Int) = DungeonScan.pathHints.any { it.position.x == x && it.position.z == z }
    private fun closedSide(x: Int, z: Int, w: Int, s: DungeonRoom, sh: Boolean) = x < 0 || x >= w || z < 0 || z >= 6 || DungeonScan.tiles[z * 6 + x].room.let { it != null && it !== s && (it.isViewable || (sh && isHint(x, z))) }
    private fun enclosed(x: Int, z: Int, w: Int, s: DungeonRoom) = isHint(x, z).let { sh -> closedSide(x + 1, z, w, s, sh) && closedSide(x - 1, z, w, s, sh) && closedSide(x, z + 1, w, s, sh) && closedSide(x, z - 1, w, s, sh) }
    internal fun guessCount(code: Int) = code ushr 6; internal fun guessKind(code: Int, i: Int) = (code ushr (i * 2)) and 3
    internal fun kindColor(kind: Int) = when (kind) { CHAMPION -> DungeonMap.championRoomColor; TRAP -> DungeonMap.trapRoomColor; else -> DungeonMap.puzzleRoomColor }

    internal fun guessCode(inColumn: Boolean): Int {
        var ch = 0; var tr = 0; var pz = 0; var outP = 0; var outT = false
        for (r in openedSpecialRooms) when (r.type) { RoomType.CHAMPION -> ch++; RoomType.TRAP -> { tr++; if (r.topLeft.x != column) outT = true }; RoomType.PUZZLE -> { pz++; if (r.topLeft.x != column) outP++ }; else -> {} }
        val pt = DungeonUtils.puzzleCount; val allowed = (if (ch == 0) 1 shl CHAMPION else 0) or (if (tr == 0 && hasTrap) 1 shl TRAP else 0) or (if (pz < pt) 1 shl PUZZLE else 0)
        if (pt > 0 && ch + tr + pz == specialCount(pt) - 1) return narrow(allowed, CHAMPION, TRAP, PUZZLE)
        val inSp = if (column != -1 && columnRoomCount == 0) 1 else columnRoomCount
        if (inColumn) { val sz = gridWidth - discoveredFullSpecialColumn + inSp; val el = discovered1x1s - inSp; return when { sz <= pt || el >= 2 || outT -> narrow(allowed, PUZZLE); sz == pt + 1 || el == 1 -> narrow(allowed, TRAP, PUZZLE); else -> narrow(allowed, CHAMPION, TRAP, PUZZLE) } }
        return when { inSp + outP == pt -> narrow(allowed, CHAMPION, TRAP); inSp == pt + 1 -> narrow(allowed, CHAMPION); else -> narrow(allowed, PUZZLE, TRAP, CHAMPION) }
    }
    private fun narrow(allowed: Int, a: Int, b: Int = -1, c: Int = -1) = append(allowed, append(allowed, append(allowed, 0, a), b), c).takeIf { it ushr 6 != 0 } ?: append(allowed, append(allowed, append(allowed, 0, CHAMPION), TRAP), PUZZLE).let { if (it ushr 6 != 0) it else (1 shl 6) or PUZZLE }
    private fun append(allowed: Int, code: Int, kind: Int) = if (kind < 0 || allowed and (1 shl kind) == 0) code else (code ushr 6).let { n -> (code and 63) or (kind shl (n * 2)) or ((n + 1) shl 6) }
}

object WorldScan {
    var currentRoom: DungeonRoom? = null; private set
    private val roomsByData = HashMap<RoomData, DungeonRoom>(); private val pending = HashSet<IVec2>()
    @Volatile private var pendingDrainActive = false; @Volatile private var refreshDue = false; private val blockNames = ConcurrentHashMap<Block, String>()

    init {
        on<LevelEvent.Load> { roomsByData.clear(); pending.clear(); pendingDrainActive = false; currentRoom = null }
        on<TickEvent.End> {
            val player = mc.player ?: return@on
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) { if (currentRoom != null) { currentRoom = null; RoomEnterEvent(null).postAndCatch() }; return@on }
            for (r in DungeonScan.rooms) if (r.shape == RoomShape.OneByOne && (r.rotation == null || r.clayPos == null) && r.highestBlock != null) r.get1x1Rotation()
            val col = (player.blockX + 201) shr 5; val row = (player.blockZ + 201) shr 5; if (col !in 0..5 || row !in 0..5) return@on
            val room = DungeonScan.tiles[row * 6 + col].room ?: return@on; if (room === currentRoom || room.rotation == null || room.clayPos == null) return@on
            val top = room.highestBlock ?: return@on; if (player.blockY > top - 10 && !LocationUtils.isCurrentArea(Island.SinglePlayer)) return@on
            currentRoom = room; room.walkedInto = true; RoomEnterEvent(room).postAndCatch(); devMessage("${room.data?.name ?: room.type} - ${room.rotation} || clay: ${room.clayPos}")
        }
        ClientChunkEvents.CHUNK_LOAD.register { _, chunk -> val cx = chunk.pos.x; val cz = chunk.pos.z; if (isRoomCenterChunk(cx, cz)) { pending.add(IVec2(cx, cz)); if (DungeonUtils.inDungeons) pendingDrainActive = true } }
        ClientChunkEvents.CHUNK_UNLOAD.register { _, chunk -> val cx = chunk.pos.x; val cz = chunk.pos.z; if (isRoomCenterChunk(cx, cz)) pending.remove(IVec2(cx, cz)) }
        on<LocationChangeEvent> { if (DungeonUtils.inDungeons && pending.isNotEmpty()) { pendingDrainActive = true; drainPending(8) } else { pendingDrainActive = false; pending.clear() } }
        on<TickEvent.End> {
            if (pendingDrainActive) { if (DungeonUtils.inDungeons) drainPending(8) else { pendingDrainActive = false; pending.clear() } }
            if (refreshDue) { refreshDue = false; DungeonScan.refresh() }
        }
    }

    private fun drainPending(budget: Int) {
        val level = mc.level ?: run { pendingDrainActive = false; pending.clear(); return }
        val it = pending.iterator(); var done = 0
        while (it.hasNext() && done < budget) { val pos = it.next(); it.remove(); val chunk = level.chunkSource.getChunk(pos.x, pos.z, ChunkStatus.FULL, false) ?: continue; scan(chunk); done++ }
        if (!it.hasNext()) pendingDrainActive = false
    }
    private fun isRoomCenterChunk(cx: Int, cz: Int) = cx in -12..-2 && cz in -12..-2 && (cx and 1) == 0 && (cz and 1) == 0
    private fun scan(chunk: LevelChunk) {
        val cx = chunk.pos.x; val cz = chunk.pos.z; if (!isRoomCenterChunk(cx, cz)) return
        val tile = DungeonScan.tiles[(cz / 2 + 6) * 6 + cx / 2 + 6]; if (tile.room?.data == null) identify(chunk, tile.position, IVec2(cx * 16 + 7, cz * 16 + 7))
    }

    private fun identify(chunk: LevelChunk, tilePos: IVec2, column: IVec2) {
        val (core, top) = getRoomCore(chunk, column)
        val data = RoomData.getRoomData(core) ?: return run { if (core != -318865360) devMessage("Unknown room data for core: $core ${IVec2(chunk.pos.x, chunk.pos.z)}") }
        if (ClickGUIModule.dungeonCoresLogging) mc.execute { DungeonScan.recordRoomCore(data.name, core, getRoomCoreBlocks(chunk, column)) }
        val tile = DungeonScan.tiles[tilePos.z * 6 + tilePos.x]
        val room = roomsByData.getOrPut(data) { tile.room?.also { it.data = data; it.type = data.type } ?: DungeonRoom(data.type, tilePos, data).also { DungeonScan.rooms.add(it) } }
        if (tile.room !== room) { room.highestBlock = top; tile.room = room; room.addSegment(tile) } else if (room.highestBlock == null) { room.highestBlock = top; if (room.tiles.size == data.shape.tileAmount) room.inferLayout(top) }
        if (room.data == null) { room.data = data; room.type = data.type }; refreshDue = true
    }

    fun getRoomCore(chunk: LevelChunk, position: IVec2): Pair<Int, Int> {
        var hash = 0; var top = 0; var started = false; var bedrockRun = 0; val x = position.x; val z = position.z
        for (y in 140 downTo 12) {
            val state = chunk.stateAt(x, y, z); val block = state.block
            if (!started) { if (state.isAir || block === Blocks.GOLD_BLOCK) { hash = 31 * hash + '0'.code; continue }; started = true; top = y }
            if (state.isAir && bedrockRun >= 2 && y < 69) { repeat(y - 11) { hash = 31 * hash + '0'.code }; break }
            if (block === Blocks.BEDROCK) bedrockRun++ else { bedrockRun = 0; if (block === Blocks.OAK_PLANKS || block === Blocks.TRAPPED_CHEST || block === Blocks.CHEST) continue }
            for (c in blockNames.getOrPut(block) { block.toString() }) hash = 31 * hash + c.code
        }
        return hash to top
    }
    fun getRoomCoreBlocks(chunk: LevelChunk, position: IVec2) = (160 downTo 12).map { chunk.stateAt(position.x, it, position.z).block.descriptionId }
    private fun LevelChunk.stateAt(x: Int, y: Int, z: Int) = getSectionIndex(y).let { i -> if (i < 0 || i >= sections.size || sections[i].hasOnlyAir()) Blocks.AIR.defaultBlockState() else sections[i].getBlockState(x and 15, y and 15, z and 15) }
}

object MapScan {
    @Volatile private var located = false; @Volatile var pixels: ByteArray? = null; private set
    init {
        on<LevelEvent.Load> { located = false; pixels = null }
        onReceive<ClientboundMapItemDataPacket> {
            if (!DungeonUtils.inClear || mapId().id and 1000 != 0) return@onReceive
            val marks = decorations().orElse(null); val patch = colorPatch().orElse(null)?.mapColors()
            val px = if (patch != null && patch.size >= 16384 && patch[0] == 0.toByte()) patch.copyOf() else null
            if (marks != null || px != null) mc.execute { update(marks, px) }
        }
    }
    private fun update(marks: List<MapDecoration>?, pixels: ByteArray?) {
        if (!DungeonUtils.inClear) return; if (marks != null) placeTeammates(marks)
        if (pixels == null || (!located && !locate(pixels)) || DungeonScan.roomSize == -1) return
        read(pixels); MapScan.pixels = pixels; MapUpdateEvent.postAndCatch()
    }
    private fun locate(pixels: ByteArray): Boolean {
        var i = 0; while (i < pixels.size) {
            if (pixels[i] != 30.toByte()) { i++; continue }; var end = i; while (end < pixels.size && pixels[end] == 30.toByte()) end++
            val size = if (end - i >= 18) 18 else if (end - i >= 16) 16 else 0
            if (size != 0) {
                val start = end - size; DungeonScan.roomSize = size; val gap = DungeonScan.roomGap
                DungeonScan.startX = ((start % 128) % gap).let { if (it == 0) 22 else it }; DungeonScan.startY = ((start / 128) % gap).let { if (it == 0) 22 else it }
                located = true; if (DungeonScan.startX == 5 && DungeonUtils.isFloor(4, 5, 6)) SpecialColumn.column = 5; return true
            }
            i = end
        }
        return false
    }
    private fun placeTeammates(marks: List<MapDecoration>) {
        val frame = MapDecorationTypes.FRAME.value()
        if (marks.count { it.type.value() != frame } != DungeonUtils.dungeonTeammatesNoSelf.count { !it.isDead }) return placeNearest(marks, frame)
        val mates = DungeonUtils.dungeonTeammatesNoSelf.iterator()
        for (mark in marks) if (mark.type.value() != frame) while (mates.hasNext()) { val m = mates.next(); if (!m.isDead) { m.mapPos = IVec2(mark.x.toInt(), mark.y.toInt()); m.yaw = mark.rot() * 360 / 16f; break } }
    }
    private fun placeNearest(marks: List<MapDecoration>, frame: MapDecorationType) {
        val free = marks.filterTo(ArrayList()) { it.type.value() != frame }; val mates = DungeonUtils.dungeonTeammatesNoSelf.filterTo(ArrayList()) { !it.isDead }
        while (free.isNotEmpty() && mates.isNotEmpty()) {
            var best = Int.MAX_VALUE; var bm = 0; var bk = 0
            for (i in mates.indices) for (j in free.indices) { val dx = mates[i].mapPos.x - free[j].x.toInt(); val dz = mates[i].mapPos.z - free[j].y.toInt(); val d = dx * dx + dz * dz; if (d < best) { best = d; bm = i; bk = j } }
            if (best > 576) return; val mark = free.removeAt(bk); val mate = mates.removeAt(bm); mate.mapPos = IVec2(mark.x.toInt(), mark.y.toInt()); mate.yaw = mark.rot() * 360 / 16f
        }
    }
    private fun read(pixels: ByteArray) {
        val gap = DungeonScan.roomGap; val half = DungeonScan.roomSize / 2; val link = DungeonScan.connectionGap; val ox = DungeonScan.startX; val oz = DungeonScan.startY
        val types = arrayOfNulls<RoomType>(36); val corners = ByteArray(36); val centres = ByteArray(36)
        for (t in 0..35) {
            val col = t % 6; val row = t / 6; val x = ox + col * gap; val z = oz + row * gap; val corner = pixel(pixels, x, z)
            if (corner != 0.toByte()) RoomType.fromMapColor(corner)?.takeIf { it != RoomType.UNKNOWN && it != RoomType.UNDISCOVERED }?.let { types[t] = it; corners[t] = corner; centres[t] = pixel(pixels, x + half, z + half) }
            if (col < 5) pixel(pixels, x + link, z + half).takeIf { it != 0.toByte() && pixel(pixels, x + link, z + half - 4) == 0.toByte() }?.let { markDoor(col, row, DoorRotation.Horizontal, DoorType.fromColor(it)) }
            if (row < 5) pixel(pixels, x + half, z + link).takeIf { it != 0.toByte() && pixel(pixels, x + half - 4, z + link) == 0.toByte() }?.let { markDoor(col, row, DoorRotation.Vertical, DoorType.fromColor(it)) }
        }
        for (t in 0..35) if (types[t] != null) {
            val col = t % 6; val row = t / 6; val x = ox + col * gap; val z = oz + row * gap
            if (col < 5 && types[t + 1] != null && pixel(pixels, x + link, z + half) == 0.toByte()) forbid(col, row, DoorRotation.Horizontal)
            if (row < 5 && types[t + 6] != null && pixel(pixels, x + half, z + link) == 0.toByte()) forbid(col, row, DoorRotation.Vertical)
        }
        val seen = BooleanArray(36); val group = IntArray(36)
        for (t in 0..35) {
            val type = types[t] ?: continue; if (seen[t]) continue; seen[t] = true; group[0] = t; var head = 0; var size = 1
            while (head < size) {
                val at = group[head++]; val col = at % 6; val row = at / 6
                if (col < 5) size = join(pixels, types, seen, group, size, type, at + 1, col, row, true)
                if (col > 0) size = join(pixels, types, seen, group, size, type, at - 1, col - 1, row, true)
                if (row < 5) size = join(pixels, types, seen, group, size, type, at + 6, col, row, false)
                if (row > 0) size = join(pixels, types, seen, group, size, type, at - 6, col, row - 1, false)
            }
            settle(group, size, type, corners, centres)
        }
    }
    private fun join(pixels: ByteArray, types: Array<RoomType?>, seen: BooleanArray, group: IntArray, size: Int, type: RoomType, next: Int, gc: Int, gr: Int, across: Boolean): Int {
        if (seen[next] || types[next] != type) return size
        val x = DungeonScan.startX + gc * DungeonScan.roomGap + if (across) DungeonScan.connectionGap else 0; val z = DungeonScan.startY + gr * DungeonScan.roomGap + if (across) 0 else DungeonScan.connectionGap
        if (pixel(pixels, x, z) == 0.toByte()) return size; seen[next] = true; group[size] = next; return size + 1
    }
    private fun settle(group: IntArray, size: Int, type: RoomType, corners: ByteArray, centres: ByteArray) {
        val grid = DungeonScan.tiles; var room: DungeonRoom? = null; for (i in 0 until size) { room = grid[group[i]].room; if (room != null) break }
        if (room != null) { for (i in 0 until size) { val tile = grid[group[i]]; if (tile.room !== room) { tile.room = room; room.addSegment(tile) } }; if (room.highestBlock == null) room.inferLayoutFromMap() }
        else { var minC = 5; var minR = 5; for (i in 0 until size) { minC = minOf(minC, group[i] % 6); minR = minOf(minR, group[i] / 6) }; room = DungeonRoom(type, IVec2(minC, minR)).also { DungeonScan.rooms.add(it) }; for (i in 0 until size) { val tile = grid[group[i]]; tile.room = room; room.addSegment(tile) }; room.inferLayoutFromMap() }
        room.mapSeen = true
        for (i in 0 until size) {
            val centre = centres[group[i]]; val now = room.checkmark; val plain = centre == corners[group[i]]
            val mark = when { plain && (now == MapCheckmark.UNDISCOVERED || now == MapCheckmark.QUESTION_MARK) -> MapCheckmark.NONE; plain && now == MapCheckmark.RED && room.type == RoomType.PUZZLE -> MapCheckmark.NONE; else -> MapCheckmark.fromMapColor(centre) }
            if (mark != null && mark != now) { room.checkmark = mark; if (mark == MapCheckmark.GREEN) room.foundSecrets = room.data?.maxSecrets ?: room.foundSecrets; CheckmarkUpdateEvent(room, mark).postAndCatch() }
        }
    }
    private fun forbid(col: Int, row: Int, rot: DoorRotation) { val key = doorKey(col, row, rot); DungeonScan.mapNoDoors.add(key); DungeonScan.doors.remove(key) }
    private fun doorKey(col: Int, row: Int, rot: DoorRotation) = IVec2(2 * col - 12 + rot.offset.x, 2 * row - 12 + rot.offset.z)
    private fun markDoor(col: Int, row: Int, rot: DoorRotation, type: DoorType) {
        val key = doorKey(col, row, rot); DungeonScan.mapNoDoors.remove(key)
        DungeonScan.doors[key]?.let { it.type = type } ?: DungeonScan.doors.putIfAbsent(key, DungeonDoor(IVec2(col, row), rot, type, Colors.WHITE))?.let { it.type = type }
    }
    private fun pixel(pixels: ByteArray, x: Int, z: Int) = if (x < 0 || z < 0 || x >= 128 || z >= 128) 0.toByte() else pixels[z * 128 + x]
}

object DoorScan {
    private val decided = BooleanArray(72); private val found = arrayOfNulls<DoorType>(72); private val airReads = IntArray(72)
    @Volatile private var anyDoor = false; private var ticks = 0; private val probe = BlockPos.MutableBlockPos()
    private val bloodClay: Block by lazy { Blocks.DYED_TERRACOTTA.pick(DyeColor.RED) }
    init {
        on<LevelEvent.Load> { decided.fill(false); found.fill(null); airReads.fill(0); anyDoor = false }
        on<RoomEnterEvent> { reveal() }; on<MapUpdateEvent> { reveal() }
        on<TickEvent.End> { if (DungeonUtils.inDungeons && !DungeonUtils.inBoss) { mc.player?.let { if (it.blockY in 69..72) seeFairy(doorway(it.blockX, it.blockZ)) }; if (++ticks % 10 == 0 && mc.level?.let(::read) == true) reveal() } }
    }
    private fun seeFairy(edge: Int) {
        if (edge < 0) return; val t = edge shr 1; val a = DungeonScan.tiles[t].room; val b = DungeonScan.tiles[if (edge and 1 == 1) t + 6 else t + 1].room
        val fairy = (if (a?.type == RoomType.FAIRY) a else if (b?.type == RoomType.FAIRY) b else null)?.takeIf { !it.walkedInto } ?: return
        fairy.walkedInto = true; reveal(); DungeonScan.updateViewableDoors()
    }
    internal fun doorway(x: Int, z: Int): Int {
        val dx = x + 201; val dz = z + 201; val below = dx and 31 in 15..17 && (dz + 1) and 31 <= 2
        if (!below && !(dz and 31 in 15..17 && (dx + 1) and 31 <= 2)) return -1
        val col = if (below) dx shr 5 else ((dx + 1) shr 5) - 1; val row = if (below) ((dz + 1) shr 5) - 1 else dz shr 5
        return if (col in 0..(if (below) 5 else 4) && row in 0..(if (below) 4 else 5)) (row * 6 + col) * 2 + if (below) 1 else 0 else -1
    }
    fun lock(level: Level, door: DungeonDoor): DoorType? =
        if (fairyEntrance(DungeonScan.tiles.getOrNull(door.originTileIndex)?.room, DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room)) DoorType.Wither
        else lock(level.getBlockState(probe.set(door.worldX, 69, door.worldZ)).block, door.type)
    internal fun fairyEntrance(a: DungeonRoom?, b: DungeonRoom?): Boolean {
        val fairy = if (a?.type == RoomType.FAIRY) a else if (b?.type == RoomType.FAIRY) b else return false
        val other = if (fairy === a) b else a; return !fairy.walkedInto && other?.isViewable == true
    }
    internal fun lock(body: Block, onMap: DoorType) = when { body === Blocks.COAL_BLOCK -> DoorType.Wither; body === bloodClay -> DoorType.Blood; body === Blocks.VOID_AIR -> onMap.takeIf { it == DoorType.Wither || it == DoorType.Blood }; else -> null }
    private fun read(level: Level): Boolean {
        var any = false
        for (edge in 0..71) {
            if (decided[edge]) continue; val t = edge shr 1; val below = edge and 1 == 1; val col = t % 6; val row = t / 6; if (if (below) row == 5 else col == 5) continue
            val a = DungeonScan.tiles[t].room; val b = DungeonScan.tiles[if (below) t + 6 else t + 1].room; if (a === b || partial(a, b) || partial(b, a)) continue
            val x = col * 32 - 185 + if (below) 0 else 16; val z = row * 32 - 185 + if (below) 16 else 0
            val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: continue
            val top = surface(chunk, x, z); if (top == -1 || (top == 0 && ++airReads[edge] < 3)) continue
            val gap = gap(level, x, z, below); if (gap === Blocks.VOID_AIR) continue; val fairy = a?.type == RoomType.FAIRY || b?.type == RoomType.FAIRY
            val type = when { gap == null -> null; gap === bloodClay -> DoorType.Blood; gap === Blocks.COAL_BLOCK -> if (fairy) DoorType.Fairy else DoorType.Wither; gap === Blocks.AIR || gap === Blocks.BARRIER || gap is InfestedBlock -> if (fairy) DoorType.Fairy else DoorType.Normal; else -> null }
            found[edge] = type; decided[edge] = true; if (type != null) { anyDoor = true; any = true }
        }
        return any
    }
    private fun reveal() {
        if (!DungeonUtils.inDungeons || !anyDoor) return; var added = false
        for (edge in 0..71) {
            val type = found[edge] ?: continue; val t = edge shr 1; val rot = if (edge and 1 == 0) DoorRotation.Horizontal else DoorRotation.Vertical; val step = rot.offset
            if (DungeonScan.tiles[t].room?.isViewable != true && DungeonScan.tiles[t + step.x + step.z * 6].room?.isViewable != true) continue
            val col = t % 6; val row = t / 6; val key = IVec2(2 * col - 12 + step.x, 2 * row - 12 + step.z)
            if (!DungeonScan.doors.containsKey(key) && key !in DungeonScan.mapNoDoors) { DungeonScan.doors[key] = DungeonDoor(IVec2(col, row), rot, type, Colors.WHITE); added = true }
        }
        if (added) DungeonScan.updateViewableDoors()
    }
    private fun partial(r: DungeonRoom?, o: DungeonRoom?) = r != null && o == null && (r.data?.shape?.tileAmount?.let { r.tiles.size < it } == true)
    private fun gap(level: Level, x: Int, z: Int, alongX: Boolean): Block? {
        fun at(x: Int, y: Int, z: Int) = level.getBlockState(probe.set(x, y, z)).block
        val lintel = at(x, 73, z); if (lintel === Blocks.VOID_AIR) return Blocks.VOID_AIR; if (lintel === Blocks.AIR) return null
        val body = at(x, 69, z); for (y in 70..72) if (at(x, y, z) !== body) return null
        for (side in intArrayOf(-2, 2)) { val w = if (alongX) at(x + side, 70, z) else at(x, 70, z + side); if (w === Blocks.VOID_AIR) return Blocks.VOID_AIR; if (w === Blocks.AIR) return null }
        return body
    }
    private fun surface(chunk: ChunkAccess, x: Int, z: Int): Int { for (y in 160 downTo 11) { val b = chunk.getBlockState(probe.set(x, y, z)).block; if (b === Blocks.VOID_AIR) return -1; if (b !== Blocks.AIR) return y }; return 0 }
}
