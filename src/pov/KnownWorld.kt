package com.engineerclient.pov

import com.engineerclient.EngineerClient
import com.engineerclient.adr.RoomKeys
import com.engineerclient.p3sim.Arena
import com.engineerclient.dungeonpack.rooms.BlockStates
import com.engineerclient.dungeonpack.rooms.RegionEdits
import com.engineerclient.dungeonpack.rooms.RoomInstance
import com.engineerclient.dungeonpack.rooms.Slot
import com.engineerclient.dungeonpack.pack.BundledPacks
import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.dungeonpack.pack.PackFiles
import com.engineerclient.dungeonpack.pack.PackReport
import com.engineerclient.dungeonpack.pack.PackSource
import com.engineerclient.dungeonpack.pack.Rot
import com.engineerclient.dungeonpack.pack.Tile
import com.engineerclient.dungeonpack.pack.DoorKind
import com.engineerclient.dungeonpack.pack.rooms.RoomPack
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.WorldScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.IVec2
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.core.SectionPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

// Pose POV block source, ADR-style; priority: 1 server changes since load (changed: doors, P3 gates) > 2 door edits for
// ADM door map (RegionEdits: seals, frames, bodies) > 3 F7/M7 shipped arena (p3sim Arena from ADR lib, x,z>=0) >
// 4 ADM-named+rotated room from bundled ADS room pack > 5 loaded chunks
object KnownWorld {
    val AIR: BlockState = Blocks.AIR.defaultBlockState()
    // arena sections from shipped data only (x,z>=0); its -8 edge shares sections w/ dungeon
    val ARENA_SX = 0..8
    val ARENA_SZ = 0..9

    // core = hash it was named by (sent to teammates); shared = named by teammate; guessed = only edge columns (RoomEdges)
    class Room(val key: String, val inst: RoomInstance, val tiles: List<Tile>, val core: Int? = null, val shared: Boolean = false, val guessed: Boolean = false) {
        val p = inst.placement
        val v = inst.volume
        // pack variant if not base
        val variant: String? = key.substringAfterLast('|').takeIf { it != "null" }
        private val keyCache = java.util.concurrent.ConcurrentHashMap<Int, String>()
        // key for piece at unturned box (lx,ly,lz) in 16-block steps; cached
        fun pieceKey(lx: Int, ly: Int, lz: Int): String = keyCache.getOrPut((lx shl 16) or ((ly and 0xFF) shl 8) or lz) { "$key/$lx/$ly/$lz" }
        val states: Array<BlockState> = Array(v.palette.size) { i ->
            val s = v.palette[i]
            if (i == 0 || s == "minecraft:air") AIR else BlockStates.rotated(s, p.quarterTurns)
        }
        val x0 = p.originX; val z0 = p.originZ
        val x1 = x0 + p.boxW - 1; val z1 = z0 + p.boxD - 1
        val y0 = v.y0; val y1 = v.y0 + v.h - 1

        // design block only, no run changes
        fun designAt(bx: Int, y: Int, bz: Int): BlockState {
            val c = p.toCanonical(x0 + bx, z0 + bz) ?: return AIR
            return if (v.contains(c.first, y, c.second)) states[v.paletteIndexAt(c.first, y, c.second)] else AIR
        }
        fun covers(x: Int, z: Int) = x in x0..x1 && z in z0..z1

        // pieces omit faces toward sealed pockets (RoomCut) until run opens one
        @Volatile var cutPockets = true
        @Volatile private var cut: RoomCut? = null
        // lazily computed, any thread; pockets cost a few ms
        fun cut(): RoomCut = cut ?: synchronized(this) {
            cut ?: run {
                val d = inst.design
                val opaque = { x: Int, y: Int, z: Int -> v.contains(x, y, z) && states[v.paletteIndexAt(x, y, z)].isSolidRender }
                RoomCut(d.w, d.d, d.y0, d.h, runCatching { RoomCut.pockets(d.w, d.d, d.y0, d.h, opaque) }.getOrNull())
            }.also { cut = it }
        }
        fun inPocket(x: Int, y: Int, z: Int): Boolean {
            val c = cut ?: return false
            val (cx, cz) = p.toCanonical(x, z) ?: return false
            return c.hiddenAt(cx, y, cz)
        }
    }

    private val changed = ConcurrentHashMap<Long, BlockState>()
    // cells differing from known (change/door edit) -> mesher rebuilds around; any thread
    val touchedCells = ConcurrentLinkedQueue<Long>()
    @Volatile private var edits: Map<Long, BlockState> = emptyMap()
    private var editSections: Set<Long> = emptySet()
    private val changedSections = ConcurrentHashMap.newKeySet<Long>()
    private val tiles = arrayOfNulls<Room>(36)
    // rebuilt only on room place (queried several times/frame)
    @Volatile private var roomList: List<Room>? = null
    val rooms: List<Room> get() = roomList ?: tiles.filterNotNull().distinct().also { roomList = it }
    private var lastDoors: Map<Slot, DoorKind> = emptyMap()
    // core cached once found: never changes, column scan was per frame
    private val cores = HashMap<DungeonRoom, Int>()
    @Volatile private var pack: RoomPack? = null
    val roomPack: RoomPack? get() = pack
    @Volatile private var arenaReady = false
    @Volatile private var loading = false
    @Volatile private var loadRetryAt = 0L

    val changedCells: Set<Long> get() = changed.keys
    // t = z*6+x
    fun tile(t: Int): Room? = tiles[t]

    // re-touch all changes for pieces now standing where they landed (arena once read)
    fun requeueChanges() { touchedCells.addAll(changed.keys) }

    fun change(pos: BlockPos, state: BlockState) {
        val k = pos.asLong()
        changed[k] = state
        changedSections.add(SectionPos.asLong(pos.x shr 4, pos.y shr 4, pos.z shr 4))
        touchedCells.add(k)
    }

    // teammate-named room: core hash names design+variant in pack
    class SharedRoom(val core: Int, val rot: Rot, val tiles: List<Tile>)

    private val sharedBy = ConcurrentHashMap<String, List<SharedRoom>>()
    fun shared(from: String, rooms: List<SharedRoom>) { sharedBy[from] = rooms }

    fun mine(): List<SharedRoom> = rooms.filter { !it.shared && it.core != null }.map { SharedRoom(it.core!!, it.p.rot, it.tiles) }

    // replaces whatever was on any of its tiles (from all their tiles)
    private fun put(r: Room) {
        for (t in r.tiles) tiles[t.z * 6 + t.x]?.takeIf { it !== r }?.let { old -> for (i in tiles.indices) if (tiles[i] === old) tiles[i] = null }
        for (t in r.tiles) tiles[t.z * 6 + t.x] = r
        roomList = null
    }

    fun reset() {
        sharedBy.clear(); RoomEdges.reset()
        changed.clear(); changedSections.clear(); touchedCells.clear()
        tiles.fill(null); roomList = null; edits = emptyMap(); editSections = emptySet(); lastDoors = emptyMap(); cores.clear()
    }

    // reads room pack + arena off-thread on first want; onReady on arrival
    fun load(onReady: () -> Unit) {
        if (loading || System.currentTimeMillis() < loadRetryAt) return
        loading = true
        val report = PackReport()
        CompletableFuture.runAsync {
            val dir = PackFiles.defaultDir()
            pack = RoomPack.load(PackSource.resolve(dir, BundledPacks.JAR, PackFiles.cacheRootFor(dir), report, listOf(PackFiles.ROOMS_INDEX, PackFiles.ROOMS_BLOCKS)))
            Arena.data
            arenaReady = true
        }.whenComplete { _, err ->
            if (err != null || pack == null || !arenaReady) {
                EngineerClient.logger.warn("[pose pov] room pack didn't load: ${report.errors()}", err)
                loadRetryAt = System.currentTimeMillis() + 60_000L
                loading = false
            }
            onReady()
        }
    }

    // arena from shipped data: F7/M7 (differ only in P5)
    fun bossFloor(): Boolean = arenaReady && DungeonUtils.floor.let { it == Floor.F7 || it == Floor.M7 }

    // places rooms ADM named w/ sure rotation; relays doors on room/ADM-door change; placed() per new room.
    // render thread; cheap when unchanged
    fun refresh(level: ClientLevel, edges: Boolean, placed: (Room) -> Unit) {
        val pack = pack ?: return
        var changedRooms = false
        for (room in DungeonScan.rooms) {
            val name = room.data?.name ?: continue
            val rot = Rot.fromWord(room.rotation?.name) ?: continue
            if (!RoomKeys.rotationKnown(room) || room.tiles.isEmpty()) continue
            val ts = room.tiles.map { Tile(it.x, it.z) }
            if (ts.any { it.x !in 0..5 || it.z !in 0..5 }) continue
            val core = cores[room]?.takeIf { room.data?.cores?.contains(it) == true } ?: core(level, room)?.also { cores[room] = it }
            val entry = core?.let { pack.designByCore(it) }
            val design = entry?.let { pack.design(it.design) } ?: pack.designsByName(name).firstOrNull() ?: continue
            val variant = entry?.takeIf { it.design == design.id }?.variant
            val key = "$name|$rot|$ts|$variant"
            if (tiles[ts[0].z * 6 + ts[0].x]?.key == key) continue
            val r = try {
                val p = design.place(rot, ts)
                Room(key, RoomInstance(design, pack.volumeFor(design, variant) ?: continue, p), ts, entry?.takeIf { it.design == design.id }?.let { core })
            } catch (e: Exception) { continue }
            put(r)
            placed(r)
            // pre-place changes now apply to its pieces
            for (k in changed.keys) if (r.covers(BlockPos.getX(k), BlockPos.getZ(k))) touchedCells.add(k)
            changedRooms = true
        }
        // teammate rooms where unnamed locally (local wins; among teammates first placed stays); only if pack agrees
        // (core -> design+variant must allow that rotation + tile count)
        for (list in sharedBy.values) for (s in list) {
            val idx = s.tiles.map { it.z * 6 + it.x }
            if (idx.any { tiles[it]?.guessed == false }) continue
            val entry = pack.designByCore(s.core) ?: continue
            val design = pack.design(entry.design) ?: continue
            if (s.rot !in design.rotations || s.tiles.size != design.tiles.size) continue
            val r = try {
                Room("${design.id}|${s.rot}|${s.tiles}|shared|${entry.variant}", RoomInstance(design, pack.volumeFor(design, entry.variant) ?: continue, design.place(s.rot, s.tiles)), s.tiles, s.core, true)
            } catch (e: Exception) { continue }
            put(r)
            placed(r)
            for (k in changed.keys) if (r.covers(BlockPos.getX(k), BlockPos.getZ(k))) touchedCells.add(k)
            changedRooms = true
        }
        // unnamed rooms from edge columns (until ADM/teammate names)
        if (edges) RoomEdges.step(level, pack) { tiles[it] != null }?.let { f ->
            val r = try {
                Room("${f.design.id}|${f.rot}|${f.tiles}|guess|null", RoomInstance(f.design, pack.volume(f.design) ?: return@let, f.design.place(f.rot, f.tiles)), f.tiles, guessed = true)
            } catch (e: Exception) { return@let }
            put(r)
            placed(r)
            for (k in changed.keys) if (r.covers(BlockPos.getX(k), BlockPos.getZ(k))) touchedCells.add(k)
            changedRooms = true
        }
        val doors = doors()
        if (!changedRooms && doors == lastDoors) return
        lastDoors = doors
        val old = edits
        edits = try {
            RegionEdits.build(rooms.map { it.inst }, doors).associate { BlockPos.asLong(it.x, it.y, it.z) to BlockStates.rotated(it.state, it.quarterTurns) }
        } catch (e: Exception) { emptyMap() }
        editSections = edits.keys.mapTo(HashSet()) { SectionPos.asLong(BlockPos.getX(it) shr 4, BlockPos.getY(it) shr 4, BlockPos.getZ(it) shr 4) }
        for (k in old.keys) if (edits[k] != old[k]) touchedCells.add(k)
        for (k in edits.keys) if (old[k] != edits[k]) touchedCells.add(k)
    }

    private fun doors(): Map<Slot, DoorKind> {
        val out = HashMap<Slot, DoorKind>()
        for (d in DungeonScan.doors.values) {
            val x = d.worldX; val z = d.worldZ
            val slot = when {
                Math.floorMod(x - DungeonFrame.ORIGIN - 31, DungeonFrame.PITCH) == 0 -> Slot('E', Math.floorDiv(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH), Math.floorDiv(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH))
                Math.floorMod(z - DungeonFrame.ORIGIN - 31, DungeonFrame.PITCH) == 0 -> Slot('S', Math.floorDiv(x - DungeonFrame.ORIGIN, DungeonFrame.PITCH), Math.floorDiv(z - DungeonFrame.ORIGIN, DungeonFrame.PITCH))
                else -> continue
            }
            out[slot] = when (d.type) {
                DoorType.Wither -> DoorKind.WITHER
                DoorType.Blood -> DoorKind.BLOOD
                DoorType.Fairy -> DoorKind.FAIRY
                else -> DoorKind.NORMAL
            }
        }
        return out
    }

    // ADM core of first tile w/ loaded chunk having one (names variant)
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
        if (tx !in 0..5 || tz !in 0..5) return null
        return tiles[tz * 6 + tx]?.takeIf { it.p.toCanonical(x, z) != null }
    }

    // section may hold drawables: arena, loaded non-empty section, door edit/change. room cells are rooms' own pieces,
    // never world's; rest (sky over dungeon) skipped
    fun mayHaveBlocks(level: ClientLevel, sx: Int, sy: Int, sz: Int): Boolean {
        if (arena((sx shl 4) + 15, (sz shl 4) + 15)) return true
        val key = SectionPos.asLong(sx, sy, sz)
        if (key in editSections || key in changedSections) return true
        return level.hasChunk(sx, sz) && !level.getChunk(sx, sz).sections[level.getSectionIndexFromSectionY(sy)].hasOnlyAir()
    }

    // column drawn by room/arena mesh, not world sections
    fun coveredByRoom(x: Int, z: Int) = roomAt(x, z) != null

    fun stateAt(level: ClientLevel, pos: BlockPos.MutableBlockPos, x: Int, y: Int, z: Int): BlockState =
        known(x, y, z) ?: level.getBlockState(pos.set(x, y, z))

    // non-null when anything but loaded chunks defines cell (change, door edit, arena, room). any thread (builders use
    // BlockMesh chunk snapshots for rest)
    fun known(x: Int, y: Int, z: Int): BlockState? {
        val k = BlockPos.asLong(x, y, z)
        if (changed.isNotEmpty()) changed[k]?.let { return it }
        edits[k]?.let { return it }
        if (arena(x, z)) return Arena.data.get(x, y, z)
        roomAt(x, z)?.let { r -> return r.designAt(x - r.x0, y, z - r.z0) }
        return null
    }
}
