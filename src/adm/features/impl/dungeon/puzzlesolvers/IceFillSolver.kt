package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.BlockUpdateEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.render.Etherwarp
import com.adm.utils.Color
import com.adm.utils.Color.Companion.multiplyAlphaRgba
import com.adm.utils.JsonResourceLoader
import com.adm.utils.isEtherwarpItem
import com.adm.utils.itemId
import com.adm.utils.modMessage
import com.engineerclient.render.overlay.BoxBatchKeys
import com.engineerclient.render.overlay.OverlayKeys
import com.engineerclient.render.overlay.OverlayLayer
import com.engineerclient.render.overlay.OverlayOwner
import com.engineerclient.render.overlay.OverlayTracer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.resources.Identifier
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import com.engineerclient.misc.Zpew

object IceFillSolver {

    private val iceFillFloors = JsonResourceLoader.loadJson(Identifier.fromNamespaceAndPath("engineerclient", "puzzles/ice-fill-floors.json")) ?: IceFillData(emptyList(), emptyList(), emptyList())
    private val currentPatterns: ArrayList<Vec3> = ArrayList()
    private val scanned = arrayOfNulls<List<Vec3>>(3)
    private val starts = ArrayList<AABB>(3)
    // bumped where currentPatterns changes (room enter, reset): the retained line layer's content version
    private var patternsVer = 0L
    private val layer = OverlayLayer(OverlayOwner.PUZZLES, "iceFill")

    private val floorCells: List<Set<BlockPos>> = listOf(Triple(14, 7, 3), Triple(13, 12, 5), Triple(12, 19, 7)).mapIndexed { i, (x0, z0, w) ->
        buildSet { for (x in x0 until x0 + w) for (z in z0 until z0 + w) add(BlockPos(x, 69 + i, z)); add(BlockPos(15, 69 + i, z0 + w)) }
    }
    private val heads = arrayOfNulls<BlockPos>(3)
    private var lastAlert = 0L

    private var ticks = 0
    private var cell: BlockPos? = null
    private var steppedAt = -100
    // a floor warp the server hasn't answered: a second one can land in the same server tick and skip the first
    @Volatile private var pendingMs = 0L
    @Volatile private var pendingTarget: BlockPos? = null
    @Volatile private var teleported = false

    fun onRenderWorld(event: RenderExtractEvent, color: Color) {
        if (currentPatterns.isNotEmpty() && DungeonUtils.currentRoomName == "Ice Fill") {
            val rgba = color.rgba
            // = drawLine(currentPatterns, color, true): consecutive points joined
            layer.draw(event, OverlayKeys.versioned(OverlayKeys.L_ICE_FILL, patternsVer, rgba.toLong())) { batch ->
                for (i in 0 until currentPatterns.size - 1) batch.segment(currentPatterns[i], currentPatterns[i + 1], rgba, 3f, true)
                for (box in starts) {
                    batch.filled(box, color.multiplyAlphaRgba(0.3f), true)
                    batch.outline(box, rgba, depth = true)
                }
            }
        }
    }

    fun onRoomEnter(event: RoomEnterEvent, warpRoutes: Boolean) = with (event.room) {
        if (this?.data?.name != "Ice Fill" || scanned.all { it != null }) return@with
        val patterns = if (warpRoutes) iceFillFloors.warp else iceFillFloors.easy

        repeat(3) { index ->
            if (scanned[index] != null) return@repeat
            val floorIdentifiers = iceFillFloors.identifier[index]

            for (patternIndex in floorIdentifiers.indices) {
                if (isRealAir(floorIdentifiers[patternIndex][0]) && !isRealAir(floorIdentifiers[patternIndex][1])) {
                    val route = patterns[index][patternIndex]
                    if (warpRoutes) starts += AABB(getRealCoords(route[0]).below())
                    val entrance = BlockPos(15, 70 + index, ENTRANCES[index]).takeUnless { warpRoutes }
                    scanned[index] = (listOfNotNull(entrance) + route).map { Vec3(getRealCoords(it)).add(0.5, 0.1, 0.5) }
                    return@repeat
                }
            }
            modMessage("§cFailed to scan floor $index")
        }
        currentPatterns.clear()
        scanned.forEach { it?.let(currentPatterns::addAll) }
        patternsVer++
    }

    fun onTick() {
        ticks++
        val player = mc.player ?: return
        val room = iceFillRoom() ?: return
        val stand = BlockPos.containing(player.x, player.y - 1, player.z)
        if (stand == cell) return
        cell = stand
        if (floorOf(room, stand) != null && pendingMs == 0L && !teleported) steppedAt = ticks
        teleported = false
    }

    fun onTeleport() {
        pendingMs = 0L
        teleported = true
    }

    // the server answered the warp: a refusal only resends the cell
    fun onBlockPacket(pos: BlockPos) {
        if (pos == pendingTarget) pendingMs = 0L
    }

    fun onBlockChange(event: BlockUpdateEvent) {
        val room = iceFillRoom() ?: return
        val floor = floorOf(room, event.pos) ?: return
        when {
            event.old.block == Blocks.ICE && event.updated.block == Blocks.PACKED_ICE -> heads[floor] = event.pos
            event.updated.isAir -> heads[floor] = null
        }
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
            Blocks.ICE -> if (PuzzleSolvers.iceFillBlockBreak) breaksFloor(room, floor, target) else null
            else -> null
        }
        if (reason == null) {
            if (PuzzleSolvers.iceFillBlockBreak) { pendingMs = System.currentTimeMillis(); pendingTarget = target }
            return false
        }

        PuzzleSolvers.blocked()
        if (System.currentTimeMillis() - lastAlert > 1000) {
            lastAlert = System.currentTimeMillis()
            modMessage("§cBlocked ${if (data != null) "etherwarp" else "teleport"}: $reason")
        }
        return true
    }

    // Hypixel checks your cell once per server tick: any cell it never sees you on drops the floor
    private fun breaksFloor(room: DungeonRoom, floor: Int, target: BlockPos): String? {
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        if (System.currentTimeMillis() - pendingMs < PENDING_MS) return "last warp hasn't landed"
        // an etherwarp lands 0.05 above the ice
        if (!player.onGround() && player.y - target.y - 1 > 0.5) return "mid-air"
        val stand = BlockPos.containing(player.x, player.y - 1, player.z)
        val onFloor = floorOf(room, stand) == floor
        if (onFloor && ticks - steppedAt < 2) return "too soon after a step"
        val head = heads[floor] ?: stand.takeIf { onFloor && level.getBlockState(it).block == Blocks.PACKED_ICE } ?: return null
        if (onFloor && (abs(player.x - stand.x - 0.5) > 0.05 || abs(player.z - stand.z - 0.5) > 0.05)) return "off centre"
        return "not next to your cell".takeIf { target.distManhattan(if (onFloor) stand else head) != 1 }
    }

    private fun isDone(room: DungeonRoom, floor: Int): Boolean {
        val level = mc.level ?: return true
        return floorCells[floor].none { cell ->
            val pos = room.getRealCoords(cell)
            level.getBlockState(pos).block == Blocks.ICE && level.getBlockState(pos.above()).isAir
        }
    }

    private fun floorOf(room: DungeonRoom, pos: BlockPos): Int? {
        val rel = room.getRelativeCoords(pos)
        return (rel.y - 69).takeIf { it in 0..2 && rel in floorCells[it] }
    }

    private fun iceFillRoom(): DungeonRoom? = DungeonUtils.currentRoom?.takeIf { it.data?.name == "Ice Fill" }

    private fun DungeonRoom.isRealAir(pos: BlockPos): Boolean =
        mc.level?.getBlockState(getRealCoords(pos))?.isAir == true

    fun reset() {
        currentPatterns.clear()
        scanned.fill(null)
        starts.clear()
        patternsVer++
        heads.fill(null)
        pendingMs = 0L
        pendingTarget = null
        cell = null
    }

    private val ENTRANCES = intArrayOf(6, 11, 18)
    private const val PENDING_MS = 2500L

    private data class IceFillData(
        val identifier: List<List<List<BlockPos>>>,
        val easy: List<List<List<BlockPos>>>,
        val warp: List<List<List<BlockPos>>>
    )
}
