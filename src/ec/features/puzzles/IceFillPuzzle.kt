package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.isEtherwarpItem
import adm.kit.WorldRender
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3

/**
 * Clean-room Ice Fill solver powered by `/assets/engineerclient/puzzles/ice-fill-floors.json`.
 * Identifies each of the 3 ice floors via the two-block identifier pairs and renders
 * the selected Easy or Warp solution path.
 */
object IceFillPuzzle {
    private const val ROOM_NAME = "Ice Fill"

    private var activeFrame: RoomFrame? = null
    private val currentPath = ArrayList<BlockPos>()
    private val floorSolved = BooleanArray(3)
    private var completed = false

    fun reset() {
        activeFrame = null
        currentPath.clear()
        floorSolved.fill(false)
        completed = false
    }

    fun markCompleted() {
        completed = true
    }

    fun isInRoom(): Boolean = RoomFrame.currentRoom()?.kind?.name.equals(ROOM_NAME, ignoreCase = true)

    fun onTick(mc: Minecraft, mode: IceFillRouteMode) {
        if (completed) return
        val level = mc.level ?: return
        val found = RoomFrame.findRoom(ROOM_NAME) ?: return
        val frame = found.second

        if (activeFrame != frame || currentPath.isEmpty()) {
            if (activeFrame != frame) reset()
            activeFrame = frame
            solveFloors(level, frame, mode)
        }
    }

    fun rebuild(mc: Minecraft, mode: IceFillRouteMode) {
        val level = mc.level ?: return
        val frame = activeFrame ?: RoomFrame.findRoom(ROOM_NAME)?.second ?: return
        activeFrame = frame
        solveFloors(level, frame, mode)
    }

    private fun solveFloors(level: net.minecraft.world.level.Level, frame: RoomFrame, mode: IceFillRouteMode) {
        currentPath.clear()
        val data = PuzzleAssets.iceFill
        val routes = if (mode == IceFillRouteMode.WARP) data.warp else data.easy

        for (floorIdx in data.identifiers.indices) {
            val variants = data.identifiers[floorIdx]
            val floorRoutes = routes.getOrNull(floorIdx) ?: continue
            var matched = -1
            for (vIdx in variants.indices) {
                val (a, b) = variants[vIdx]
                val posA = frame.toWorld(a)
                val posB = frame.toWorld(b)
                if (!level.isLoaded(posA) || !level.isLoaded(posB)) continue
                if (level.getBlockState(posA).isAir && !level.getBlockState(posB).isAir) {
                    matched = vIdx
                    break
                }
            }
            if (matched in floorRoutes.indices) {
                for (pt in floorRoutes[matched]) {
                    currentPath += frame.toWorld(pt)
                }
            }
        }
    }

    private fun isIceFloorBlock(level: net.minecraft.world.level.Level, pos: BlockPos): Boolean {
        val s = level.getBlockState(pos)
        return s.`is`(Blocks.ICE) || s.`is`(Blocks.PACKED_ICE) || s.`is`(Blocks.BLUE_ICE) || s.`is`(Blocks.FROSTED_ICE)
    }

    fun blocksEtherwarp(mc: Minecraft, blockOnPackedIce: Boolean, blockBreaking: Boolean): Boolean {
        if (completed || !isInRoom() || (!blockOnPackedIce && !blockBreaking)) return false
        val player = mc.player ?: return false
        val level = mc.level ?: return false
        val held = player.mainHandItem
        if (!held.isEtherwarpItem) return false
        val hit = mc.hitResult as? BlockHitResult ?: return false
        val target = hit.blockPos
        val state = level.getBlockState(target)

        if (blockOnPackedIce && (state.`is`(Blocks.PACKED_ICE) || state.`is`(Blocks.BLUE_ICE))) {
            return true
        }
        if (blockBreaking && state.`is`(Blocks.ICE) && target !in currentPath) {
            return true
        }
        return false
    }

    fun render(ctx: WorldRender.Context, color: Color) {
        if (completed || currentPath.size < 2 || !isInRoom()) return
        val rgba = color.rgba
        for (i in 0 until currentPath.size - 1) {
            val a = currentPath[i]
            val b = currentPath[i + 1]
            ctx.line(
                a.x + 0.5, a.y + 0.05, a.z + 0.5,
                b.x + 0.5, b.y + 0.05, b.z + 0.5,
                rgba,
                lineWidth = 3f,
                depth = true,
            )
        }
        val first = currentPath.first()
        ctx.outlineBox(first.x.toDouble(), first.y.toDouble(), first.z.toDouble(), first.x + 1.0, first.y + 0.1, first.z + 1.0, rgba, 2.5f, true)
        val last = Vec3(currentPath.last().x + 0.5, currentPath.last().y + 0.05, currentPath.last().z + 0.5)
        ctx.filledBox(last.x - 0.18, last.y, last.z - 0.18, last.x + 0.18, last.y + 0.18, last.z + 0.18, rgba, true)
    }
}
