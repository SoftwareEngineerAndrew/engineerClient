package com.engineerclient.pov

import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.IVec2
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.adr.RoomKeys
import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.dungeonpack.pack.rooms.*
import com.engineerclient.dungeonpack.rooms.*
import com.engineerclient.p3sim.Arena
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.*
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.util.concurrent.*

object KnownWorld {
    val AIR: BlockState = Blocks.AIR.defaultBlockState(); val ARENA_SX = 0..8; val ARENA_SZ = 0..9

    class Room(val key: String, val inst: RoomInstance, val tiles: List<Tile>, val core: Int? = null, val shared: Boolean = false, val guessed: Boolean = false) {
        val p = inst.placement; val v = inst.volume; val variant: String? = key.substringAfterLast('|').takeIf { it != "null" }
        private val keyCache = ConcurrentHashMap<Int, String>()
        fun pieceKey(lx: Int, ly: Int, lz: Int) = keyCache.getOrPut((lx shl 16) or ((ly and 0xFF) shl 8) or lz) { "$key/$lx/$ly/$lz" }
        val states: Array<BlockState> = Array(v.palette.size) { i -> val s = v.palette[i]; if (i == 0 || s == "minecraft:air") AIR else BlockStates.rotated(s, p.quarterTurns) }
        val x0 = p.originX; val z0 = p.originZ; val x1 = x0 + p.boxW - 1; val z1 = z0 + p.boxD - 1; val y0 = v.y0; val y1 = v.y0 + v.h - 1
        fun designAt(bx: Int, y: Int, bz: Int): BlockState {
            val c = p.toCanonical(x0 + bx, z0 + bz) ?: return AIR; return if (v.contains(c.first, y, c.second)) states[v.paletteIndexAt(c.first, y, c.second)] else AIR
        }
        fun covers(x: Int, z: Int) = x in x0..x1 && z in z0..z1
        @Volatile var cutPockets = true; @Volatile private var cut: RoomCut? = null
        fun cut(): RoomCut = cut ?: synchronized(this) {
            cut ?: RoomCut(inst.design.w, inst.design.d, inst.design.y0, inst.design.h, runCatching {
                RoomCut.pockets(inst.design.w, inst.design.d, inst.design.y0, inst.design.h) { x, y, z -> v.contains(x, y, z) && states[v.paletteIndexAt(x, y, z)].isSolidRender }
            }.getOrNull()).also { cut = it }
        }
        fun inPocket(x: Int, y: Int, z: Int) = cut?.let { c -> p.toCanonical(x, z)?.let { (cx, cz) -> c.hiddenAt(cx, y, cz) } } == true
    }

    private val changed = ConcurrentHashMap<Long, BlockState>(); val touchedCells = ConcurrentLinkedQueue<Long>()
    @Volatile private var edits: Map<Long, BlockState> = emptyMap(); private var editSections: Set<Long> = emptySet()
    private val changedSections = ConcurrentHashMap.newKeySet<Long>(); private val tiles = arrayOfNulls<Room>(36)
    @Volatile private var roomList: List<Room>? = null; val rooms: List<Room> get() = roomList ?: tiles.filterNotNull().distinct().also { roomList = it }
    private var lastDoors: Map<Slot, DoorKind> = emptyMap(); private val cores = HashMap<DungeonRoom, Int>()
    @Volatile private var pack: RoomPack? = null; val roomPack: RoomPack? get() = pack
    @Volatile private var arenaReady = false; @Volatile private var loading = false; @Volatile private var loadRetryAt = 0L
    val changedCells: Set<Long> get() = changed.keys; fun tile(t: Int) = tiles[t]; fun requeueChanges() { touchedCells.addAll(changed.keys) }

    fun change(pos: BlockPos, state: BlockState) {
        val k = pos.asLong(); changed[k] = state; changedSections.add(SectionPos.asLong(pos.x shr 4, pos.y shr 4, pos.z shr 4)); touchedCells.add(k)
    }

    class SharedRoom(val core: Int, val rot: Rot, val tiles: List<Tile>)
    private val sharedBy = ConcurrentHashMap<String, List<SharedRoom>>()
    fun shared(from: String, rooms: List<SharedRoom>) { sharedBy[from] = rooms }
    fun mine() = rooms.filter { !it.shared && it.core != null }.map { SharedRoom(it.core!!, it.p.rot, it.tiles) }

    private fun addRoom(key: String, design: RoomDesign, vol: RoomVolume?, rot: Rot, ts: List<Tile>, core: Int?, shared: Boolean, guessed: Boolean, placed: (Room) -> Unit): Boolean {
        val v = vol ?: return false
        val r = runCatching { Room(key, RoomInstance(design, v, design.place(rot, ts)), ts, core, shared, guessed) }.getOrNull() ?: return false
        for (t in r.tiles) tiles[t.z * 6 + t.x]?.takeIf { it !== r }?.let { old -> for (i in tiles.indices) if (tiles[i] === old) tiles[i] = null }
        for (t in r.tiles) tiles[t.z * 6 + t.x] = r
        roomList = null; placed(r); for (k in changed.keys) if (r.covers(BlockPos.getX(k), BlockPos.getZ(k))) touchedCells.add(k); return true
    }

    fun reset() {
        sharedBy.clear(); RoomEdges.reset(); changed.clear(); changedSections.clear(); touchedCells.clear()
        tiles.fill(null); roomList = null; edits = emptyMap(); editSections = emptySet(); lastDoors = emptyMap(); cores.clear()
    }

    fun load(onReady: () -> Unit) {
        if (loading || System.currentTimeMillis() < loadRetryAt) return; loading = true; val report = PackReport()
        CompletableFuture.runAsync {
            val dir = PackFiles.defaultDir()
            pack = RoomPack.load(PackSource.resolve(dir, BundledPacks.JAR, PackFiles.cacheRootFor(dir), report, listOf(PackFiles.ROOMS_INDEX, PackFiles.ROOMS_BLOCKS)))
            Arena.data; arenaReady = true
        }.whenComplete { _, err ->
            if (err != null || pack == null || !arenaReady) { EngineerClient.logger.warn("[pose pov] room pack didn't load: ${report.errors()}", err); loadRetryAt = System.currentTimeMillis() + 60_000L; loading = false }
            onReady()
        }
    }

    fun bossFloor() = arenaReady && DungeonUtils.floor.let { it == Floor.F7 || it == Floor.M7 }

    fun refresh(level: ClientLevel, edges: Boolean, placed: (Room) -> Unit) {
        val pack = pack ?: return; var changedRooms = false
        for (room in DungeonScan.rooms) {
            val name = room.data?.name ?: continue; val rot = Rot.fromWord(room.rotation?.name) ?: continue
            if (!RoomKeys.rotationKnown(room) || room.tiles.isEmpty()) continue
            val ts = room.tiles.map { Tile(it.x, it.z) }; if (ts.any { it.x !in 0..5 || it.z !in 0..5 }) continue
            val core = cores[room]?.takeIf { room.data?.cores?.contains(it) == true } ?: core(level, room)?.also { cores[room] = it }
            val entry = core?.let { pack.designByCore(it) }
            val design = entry?.let { pack.design(it.design) } ?: pack.designsByName(name).firstOrNull() ?: continue
            val variant = entry?.takeIf { it.design == design.id }?.variant
            val key = "$name|$rot|$ts|$variant"; if (tiles[ts[0].z * 6 + ts[0].x]?.key == key) continue
            if (addRoom(key, design, pack.volumeFor(design, variant), rot, ts, entry?.takeIf { it.design == design.id }?.let { core }, false, false, placed)) changedRooms = true
        }
        for (list in sharedBy.values) for (s in list) {
            if (s.tiles.any { tiles[it.z * 6 + it.x]?.guessed == false }) continue
            val entry = pack.designByCore(s.core) ?: continue; val design = pack.design(entry.design) ?: continue
            if (s.rot in design.rotations && s.tiles.size == design.tiles.size &&
                addRoom("${design.id}|${s.rot}|${s.tiles}|shared|${entry.variant}", design, pack.volumeFor(design, entry.variant), s.rot, s.tiles, s.core, true, false, placed)) changedRooms = true
        }
        if (edges) RoomEdges.step(level, pack) { tiles[it] != null }?.let { f ->
            if (addRoom("${f.design.id}|${f.rot}|${f.tiles}|guess|null", f.design, pack.volume(f.design), f.rot, f.tiles, null, false, true, placed)) changedRooms = true
        }
        val doors = doors(); if (!changedRooms && doors == lastDoors) return
        lastDoors = doors; val old = edits
        edits = runCatching { RegionEdits.build(rooms.map { it.inst }, doors).associate { BlockPos.asLong(it.x, it.y, it.z) to BlockStates.rotated(it.state, it.quarterTurns) } }.getOrElse { emptyMap() }
        editSections = edits.keys.mapTo(HashSet()) { SectionPos.asLong(BlockPos.getX(it) shr 4, BlockPos.getY(it) shr 4, BlockPos.getZ(it) shr 4) }
        for (k in old.keys) if (edits[k] != old[k]) touchedCells.add(k); for (k in edits.keys) if (old[k] != edits[k]) touchedCells.add(k)
    }

    private fun doors(): Map<Slot, DoorKind> = buildMap {
        for (d in DungeonScan.doors.values) {
            val x = d.worldX; val z = d.worldZ; val tx = Math.floorDiv(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH); val tz = Math.floorDiv(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
            val slot = when { Math.floorMod(x - DungeonFrame.ORIGIN - 31, DungeonFrame.PITCH) == 0 -> Slot('E', tx, tz); Math.floorMod(z - DungeonFrame.ORIGIN - 31, DungeonFrame.PITCH) == 0 -> Slot('S', tx, tz); else -> continue }
            put(slot, when (d.type) { DoorType.Wither -> DoorKind.WITHER; DoorType.Blood -> DoorKind.BLOOD; DoorType.Fairy -> DoorKind.FAIRY; else -> DoorKind.NORMAL })
        }
    }

    private fun core(level: ClientLevel, room: DungeonRoom): Int? {
        for (t in room.tiles) {
            val cx = (t.x - 6) * 2; val cz = (t.z - 6) * 2
            val chunk = level.chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false) as? LevelChunk ?: continue
            WorldScan.getRoomCore(chunk, IVec2(cx * 16 + 7, cz * 16 + 7)).first.takeIf { room.data?.cores?.contains(it) == true }?.let { return it }
        }
        return null
    }

    private fun arena(x: Int, z: Int) = x >= 0 && z >= 0 && bossFloor()
    fun roomAt(x: Int, z: Int): Room? {
        val tx = Math.floorDiv(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH); val tz = Math.floorDiv(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH)
        return if (tx in 0..5 && tz in 0..5) tiles[tz * 6 + tx]?.takeIf { it.p.toCanonical(x, z) != null } else null
    }
    fun mayHaveBlocks(level: ClientLevel, sx: Int, sy: Int, sz: Int): Boolean {
        if (arena((sx shl 4) + 15, (sz shl 4) + 15)) return true
        val key = SectionPos.asLong(sx, sy, sz)
        return key in editSections || key in changedSections || (level.hasChunk(sx, sz) && !level.getChunk(sx, sz).sections[level.getSectionIndexFromSectionY(sy)].hasOnlyAir())
    }
    fun coveredByRoom(x: Int, z: Int) = roomAt(x, z) != null
    fun stateAt(level: ClientLevel, pos: BlockPos.MutableBlockPos, x: Int, y: Int, z: Int) = known(x, y, z) ?: level.getBlockState(pos.set(x, y, z))
    fun known(x: Int, y: Int, z: Int): BlockState? {
        val k = BlockPos.asLong(x, y, z)
        if (changed.isNotEmpty()) changed[k]?.let { return it }
        edits[k]?.let { return it }
        if (arena(x, z)) return Arena.data.get(x, y, z)
        return roomAt(x, z)?.let { r -> r.designAt(x - r.x0, y, z - r.z0) }
    }
}
