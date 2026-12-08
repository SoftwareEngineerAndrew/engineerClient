package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.*
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.render.Etherwarp
import com.adm.utils.*
import com.adm.utils.render.drawLine
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.misc.Zpew
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

object IceFillSolver {
    private val iceFillFloors = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/ice-fill-floors.json")) ?: IceFillData(emptyList(), emptyList(), emptyList())
    private val currentPatterns = ArrayList<Vec3>()
    private val floorCells = listOf(Triple(14, 7, 3), Triple(13, 12, 5), Triple(12, 19, 7)).mapIndexed { i, (x0, z0, w) ->
        buildSet { for (x in x0 until x0 + w) for (z in z0 until z0 + w) add(BlockPos(x, 69 + i, z)); add(BlockPos(15, 69 + i, z0 + w)) }
    }
    private val heads = arrayOfNulls<BlockPos>(3); private var lastAlert = 0L

    fun onRenderWorld(event: RenderExtractEvent, color: Color) { if (currentPatterns.isNotEmpty() && DungeonUtils.currentRoomName == "Ice Fill") event.drawLine(currentPatterns, color, true) }

    fun onRoomEnter(event: RoomEnterEvent, optimizePatterns: Boolean) {
        val room = event.room?.takeIf { it.data?.name == "Ice Fill" } ?: return; if (currentPatterns.isNotEmpty()) return
        val patterns = if (optimizePatterns) iceFillFloors.hard else iceFillFloors.easy
        repeat(3) { idx ->
            val ids = iceFillFloors.identifier[idx]
            val pIdx = ids.indices.firstOrNull { room.isRealAir(ids[it][0]) && !room.isRealAir(ids[it][1]) } ?: return@repeat modMessage("§cFailed to scan floor $idx")
            patterns[idx][pIdx].mapTo(currentPatterns) { Vec3(room.getRealCoords(it)).add(0.5, 0.1, 0.5) }
        }
    }

    fun onBlockChange(event: BlockUpdateEvent) {
        val room = iceFillRoom() ?: return; val floor = floorOf(room, event.pos) ?: return
        if (event.old.block == Blocks.ICE && event.updated.block == Blocks.PACKED_ICE) heads[floor] = event.pos else if (event.updated.isAir) heads[floor] = null
    }

    @JvmStatic fun blocksEtherwarp(): Boolean {
        if (!PuzzleSolvers.enabled || !(PuzzleSolvers.iceFillBlockPacked || PuzzleSolvers.iceFillBlockBreak) || !DungeonUtils.inClear) return false
        val room = iceFillRoom() ?: return false; val player = mc.player ?: return false; val level = mc.level ?: return false
        val data = player.mainHandItem.isEtherwarpItem()?.takeIf { player.isShiftKeyDown || it.itemId == "ETHERWARP_CONDUIT" }
        val target = if (data != null) Etherwarp.getEtherPos(player.position(), Etherwarp.getEtherwarpDistance(data), etherWarp = true).let { it.pos?.takeIf { _ -> it.succeeded } } ?: return false
        else Zpew.blinkLanding()?.let { BlockPos.containing(it.x, it.y - 1, it.z) } ?: return false
        val floor = floorOf(room, target) ?: return false
        val reason = when (level.getBlockState(target).block) {
            Blocks.PACKED_ICE -> "packed ice".takeIf { PuzzleSolvers.iceFillBlockPacked && !isDone(room, floor) }
            Blocks.ICE -> "it would break the floor".takeIf { PuzzleSolvers.iceFillBlockBreak && breaksFloor(room, floor, target) }
            else -> null
        } ?: return false
        PuzzleSolvers.blocked(); if (System.currentTimeMillis() - lastAlert > 1000) { lastAlert = System.currentTimeMillis(); modMessage("§cBlocked ${if (data != null) "etherwarp" else "teleport"}: $reason") }
        return true
    }

    private fun breaksFloor(room: DungeonRoom, floor: Int, target: BlockPos): Boolean {
        val player = mc.player ?: return false; val level = mc.level ?: return false
        val stand = BlockPos.containing(player.x, player.y - 1, player.z); val onFloor = floorOf(room, stand) == floor
        val head = heads[floor] ?: stand.takeIf { onFloor && level.getBlockState(it).block == Blocks.PACKED_ICE } ?: return false
        if (onFloor && (abs(player.x - stand.x - 0.5) > 0.05 || abs(player.z - stand.z - 0.5) > 0.05)) return true
        return target.distManhattan(if (onFloor) stand else head) != 1
    }

    private fun isDone(room: DungeonRoom, floor: Int) = mc.level?.let { lvl -> floorCells[floor].none { val p = room.getRealCoords(it); lvl.getBlockState(p).block == Blocks.ICE && lvl.getBlockState(p.above()).isAir } } ?: true
    private fun floorOf(room: DungeonRoom, pos: BlockPos) = room.getRelativeCoords(pos).let { rel -> (rel.y - 69).takeIf { it in 0..2 && rel in floorCells[it] } }
    private fun iceFillRoom() = DungeonUtils.currentRoom?.takeIf { it.data?.name == "Ice Fill" }
    private fun DungeonRoom.isRealAir(pos: BlockPos) = mc.level?.getBlockState(getRealCoords(pos))?.isAir == true
    fun reset() { currentPatterns.clear(); heads.fill(null) }
    private class IceFillData(val identifier: List<List<List<BlockPos>>>, val easy: List<List<List<BlockPos>>>, val hard: List<List<List<BlockPos>>>)
}
