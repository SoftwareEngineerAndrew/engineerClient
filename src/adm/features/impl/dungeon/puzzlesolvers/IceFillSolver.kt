package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.BlockUpdateEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.render.Etherwarp
import com.adm.utils.Color
import com.adm.utils.JsonResourceLoader
import com.adm.utils.isEtherwarpItem
import com.adm.utils.itemId
import com.adm.utils.modMessage
import com.adm.utils.render.drawLine
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import com.engineerclient.misc.Zpew

object IceFillSolver {

    private val iceFillFloors = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/ice-fill-floors.json")) ?: IceFillData(emptyList(), emptyList(), emptyList())

    // ice at y 69+i, w x w grid from (x0, z0), entrance (15, z0), exit cell (15, z0+w) one row past the grid
    private class Floor(val x0: Int, val z0: Int, val w: Int, val y: Int) {
        val rows = w + 1
        val exit = w * w + w / 2
        val entrance = w / 2

        fun cellOf(rel: BlockPos): Int {
            if (rel.y != y) return -1
            val col = rel.x - x0
            val row = rel.z - z0
            if (col !in 0 until w || row !in 0..w) return -1
            val idx = row * w + col
            return if (isCell(idx)) idx else -1
        }

        fun isCell(idx: Int) = idx / w < w || idx == exit

        fun posOf(idx: Int) = BlockPos(x0 + idx % w, y, z0 + idx / w)
    }

    private val floors = arrayOf(Floor(14, 7, 3, 69), Floor(13, 12, 5, 70), Floor(12, 19, 7, 71))

    private val table = arrayOfNulls<IntArray>(3)
    private val tableLine = arrayOfNulls<List<Vec3>>(3)
    private val path = arrayOfNulls<IntArray>(3)
    private val line = arrayOfNulls<List<Vec3>>(3)
    private val at = IntArray(3) { -1 }
    private val gen = IntArray(3)
    private var room: DungeonRoom? = null

    private val heads = arrayOfNulls<BlockPos>(3)
    private var lastAlert = 0L

    fun onRenderWorld(event: RenderExtractEvent, color: Color) {
        if (room == null || DungeonUtils.currentRoomName != "Ice Fill") return
        for (l in line) if (l != null) event.drawLine(l, color, true)
    }

    fun onRoomEnter(event: RoomEnterEvent, optimizePatterns: Boolean) {
        val room = event.room?.takeIf { it.data?.name == "Ice Fill" } ?: return
        if (this.room != null) return
        this.room = room
        val patterns = if (optimizePatterns) iceFillFloors.hard else iceFillFloors.easy

        for (f in 0 until 3) {
            val ids = iceFillFloors.identifier.getOrNull(f).orEmpty()
            val match = ids.indexOfFirst { room.isRealAir(it[0]) && !room.isRealAir(it[1]) }
            val points = patterns.getOrNull(f)?.getOrNull(match)
            if (points != null) {
                table[f] = cellsOf(floors[f], points)
                tableLine[f] = points.map { Vec3(room.getRealCoords(it)).add(0.5, 0.1, 0.5) }
            }
            restore(room, f)
        }
    }

    fun onBlockChange(event: BlockUpdateEvent, solving: Boolean) {
        val room = iceFillRoom() ?: return
        val f = floorOf(room, event.pos) ?: return
        val stepped = event.old.block == Blocks.ICE && event.updated.block == Blocks.PACKED_ICE
        when {
            stepped -> heads[f] = event.pos
            event.updated.isAir -> heads[f] = null
        }
        if (!solving || this.room != room) return
        val cell = floors[f].cellOf(room.getRelativeCoords(event.pos))
        when {
            stepped -> step(room, f, cell)
            event.updated.isAir || (event.updated.block == Blocks.ICE && event.old.block != Blocks.ICE) -> restore(room, f)
        }
    }

    // on the route -> advance; anyone's off-route step -> re-route from the block that changed
    private fun step(room: DungeonRoom, f: Int, cell: Int) {
        val p = path[f]
        val next = at[f] + 1
        if (p != null && next < p.size && p[next] == cell) { at[f] = next; return }
        solve(room, f, cell, entered = true)
    }

    private fun restore(room: DungeonRoom, f: Int) {
        val t = table[f]
        if (t == null) return solve(room, f, floors[f].entrance, entered = false)
        if (path[f] === t && at[f] == -1) return
        gen[f]++
        path[f] = t
        line[f] = tableLine[f]
        at[f] = -1
    }

    private fun solve(room: DungeonRoom, f: Int, start: Int, entered: Boolean) {
        val level = mc.level ?: return
        val floor = floors[f]
        var free = 1L shl start
        for (idx in 0 until floor.w * floor.rows) {
            if (!floor.isCell(idx)) continue
            val pos = room.getRealCoords(floor.posOf(idx))
            if (level.getBlockState(pos).block == Blocks.ICE && level.getBlockState(pos.above()).isAir) free = free or (1L shl idx)
        }
        val g = ++gen[f]
        path[f] = null
        line[f] = null
        PuzzleSolvers.worker.execute {
            val cells = IceFillPath.solve(floor.w, floor.rows, free, start, floor.exit)
            mc.execute {
                if (gen[f] != g || this.room != room) return@execute
                path[f] = cells
                at[f] = if (entered) 0 else -1
                line[f] = cells?.let { lineOf(room, floor, it) }
                if (!entered && cells != null) { table[f] = cells; tableLine[f] = line[f] }
            }
        }
    }

    private fun cellsOf(floor: Floor, points: List<BlockPos>): IntArray {
        val out = ArrayList<Int>()
        fun add(x: Int, z: Int) {
            val idx = floor.cellOf(BlockPos(x, floor.y, z))
            if (idx >= 0 && out.lastOrNull() != idx) out += idx
        }
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val dx = Integer.signum(b.x - a.x)
            val dz = Integer.signum(b.z - a.z)
            var x = a.x
            var z = a.z
            while (x != b.x || z != b.z) { add(x, z); x += dx; z += dz }
        }
        points.lastOrNull()?.let { add(it.x, it.z) }
        return out.toIntArray()
    }

    private fun lineOf(room: DungeonRoom, floor: Floor, cells: IntArray): List<Vec3> {
        val out = ArrayList<Vec3>()
        for (i in cells.indices) {
            val turn = i == 0 || i == cells.size - 1 || cells[i] - cells[i - 1] != cells[i + 1] - cells[i]
            if (turn) out += Vec3(room.getRealCoords(floor.posOf(cells[i]).above())).add(0.5, 0.1, 0.5)
        }
        return out
    }

    // RMB: true = block etherwarp onto packed ice of unfinished floor, or one floor check reads as bad step
    @JvmStatic
    fun blocksEtherwarp(): Boolean {
        if (!PuzzleSolvers.enabled || !(PuzzleSolvers.iceFillBlockPacked || PuzzleSolvers.iceFillBlockBreak) || !DungeonUtils.inClear) return false
        val room = iceFillRoom() ?: return false
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val data = player.mainHandItem.isEtherwarpItem()?.takeIf { player.isShiftKeyDown || it.itemId == "ETHERWARP_CONDUIT" }
        val target = if (data != null) {
            val ether = Etherwarp.getEtherPos(player.position(), Etherwarp.getEtherwarpDistance(data), etherWarp = true)
            ether.pos?.takeIf { ether.succeeded } ?: return false
        } else Zpew.blinkLanding()?.let { BlockPos.containing(it.x, it.y - 1, it.z) } ?: return false
        val floor = floorOf(room, target) ?: return false

        val reason = when (level.getBlockState(target).block) {
            Blocks.PACKED_ICE -> "packed ice".takeIf { PuzzleSolvers.iceFillBlockPacked && !isDone(room, floor) }
            Blocks.ICE -> "it would break the floor".takeIf { PuzzleSolvers.iceFillBlockBreak && breaksFloor(room, floor, target) }
            else -> null
        } ?: return false

        PuzzleSolvers.blocked()
        if (System.currentTimeMillis() - lastAlert > 1000) {
            lastAlert = System.currentTimeMillis()
            modMessage("§cBlocked ${if (data != null) "etherwarp" else "teleport"}: $reason")
        }
        return true
    }

    // warp from off-centre of standing block reads as skip/diagonal
    private fun breaksFloor(room: DungeonRoom, floor: Int, target: BlockPos): Boolean {
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val stand = BlockPos.containing(player.x, player.y - 1, player.z)
        val onFloor = floorOf(room, stand) == floor
        val head = heads[floor] ?: stand.takeIf { onFloor && level.getBlockState(it).block == Blocks.PACKED_ICE } ?: return false
        if (onFloor && (abs(player.x - stand.x - 0.5) > 0.05 || abs(player.z - stand.z - 0.5) > 0.05)) return true
        return target.distManhattan(if (onFloor) stand else head) != 1
    }

    private fun isDone(room: DungeonRoom, f: Int): Boolean {
        val level = mc.level ?: return true
        val floor = floors[f]
        for (idx in 0 until floor.w * floor.rows) {
            if (!floor.isCell(idx)) continue
            val pos = room.getRealCoords(floor.posOf(idx))
            if (level.getBlockState(pos).block == Blocks.ICE && level.getBlockState(pos.above()).isAir) return false
        }
        return true
    }

    private fun floorOf(room: DungeonRoom, pos: BlockPos): Int? {
        val rel = room.getRelativeCoords(pos)
        val f = rel.y - 69
        return f.takeIf { it in 0..2 && floors[it].cellOf(rel) >= 0 }
    }

    private fun iceFillRoom(): DungeonRoom? = DungeonUtils.currentRoom?.takeIf { it.data?.name == "Ice Fill" }

    private fun DungeonRoom.isRealAir(pos: BlockPos): Boolean =
        mc.level?.getBlockState(getRealCoords(pos))?.isAir == true

    fun reset() {
        room = null
        table.fill(null); tableLine.fill(null); path.fill(null); line.fill(null)
        at.fill(-1)
        for (f in gen.indices) gen[f]++
        heads.fill(null)
    }

    private data class IceFillData(
        val identifier: List<List<List<BlockPos>>>,
        val easy: List<List<List<BlockPos>>>,
        val hard: List<List<List<BlockPos>>>
    )
}
