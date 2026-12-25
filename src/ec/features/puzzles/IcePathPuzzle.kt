package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.tags.BlockTags
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.monster.Silverfish
import net.minecraft.world.item.DyeColor
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import java.util.ArrayDeque

/**
 * Clean-room Ice Path (Silverfish) solver.
 * Solves sliding-ice physics via BFS from the silverfish's current tile to the
 * red-concrete goal tile, renders the planned route and next target block, and
 * optionally blocks wrong hits that would push the silverfish off-route.
 */
object IcePathPuzzle {
    private const val ROOM_NAME = "Ice Path"
    private const val FLOOR_Y = 66
    private const val GRID_MIN_X = 7
    private const val GRID_MAX_X = 23
    private const val GRID_MIN_Z = 7
    private const val GRID_MAX_Z = 23

    private val DIRS = arrayOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    private var activeFrame: RoomFrame? = null
    private var route: List<BlockPos> = emptyList()
    private var silverfishPos: BlockPos? = null
    private var goalPos: BlockPos? = null
    private var completed = false

    fun reset() {
        activeFrame = null
        route = emptyList()
        silverfishPos = null
        goalPos = null
        completed = false
    }

    fun markCompleted() {
        completed = true
    }

    fun isInRoom(): Boolean = RoomFrame.currentRoom()?.kind?.name.equals(ROOM_NAME, ignoreCase = true)

    fun onTick(mc: Minecraft) {
        if (completed) return
        val level = mc.level ?: return
        val found = RoomFrame.findRoom(ROOM_NAME) ?: return
        val frame = found.second

        if (activeFrame != frame) {
            reset()
            activeFrame = frame
            goalPos = findGoalTile(level, frame)
        }

        val sf = level.entitiesForRendering().firstOrNull { e ->
            e is Silverfish && frame.contains(e.x, e.z)
        } ?: return

        val sfBlock = BlockPos(sf.blockX, FLOOR_Y, sf.blockZ)
        if (sfBlock != silverfishPos || route.isEmpty()) {
            silverfishPos = sfBlock
            val goal = goalPos ?: findGoalTile(level, frame)?.also { goalPos = it } ?: return
            route = solveSlidingBfs(level, frame, sfBlock, goal)
        }
    }

    private val redConcrete by lazy { Blocks.CONCRETE.pick(DyeColor.RED) }
    private val redWool by lazy { Blocks.WOOL.pick(DyeColor.RED) }

    private fun findGoalTile(level: net.minecraft.world.level.Level, frame: RoomFrame): BlockPos? {
        for (rx in GRID_MIN_X..GRID_MAX_X) {
            for (rz in GRID_MIN_Z..GRID_MAX_Z) {
                val p = frame.toWorld(rx, FLOOR_Y, rz)
                if (level.getBlockState(p).`is`(redConcrete) || level.getBlockState(p).`is`(redWool)) {
                    return p
                }
            }
        }
        return null
    }

    private fun solveSlidingBfs(
        level: net.minecraft.world.level.Level,
        frame: RoomFrame,
        start: BlockPos,
        goal: BlockPos,
    ): List<BlockPos> {
        fun passable(pos: BlockPos): Boolean {
            val c = frame.toCanonical(pos)
            if (c.x !in GRID_MIN_X..GRID_MAX_X || c.z !in GRID_MIN_Z..GRID_MAX_Z) return false
            val floorState = level.getBlockState(pos)
            val wallState = level.getBlockState(pos.above())
            val isFloor = floorState.`is`(Blocks.PACKED_ICE) || floorState.`is`(Blocks.ICE) ||
                floorState.`is`(redConcrete) || floorState.`is`(redWool) ||
                floorState.`is`(Blocks.CHEST)
            val isBlocked = wallState.`is`(BlockTags.WOOL) ||
                wallState.`is`(Blocks.STONE) || wallState.`is`(Blocks.IRON_BLOCK) ||
                wallState.`is`(Blocks.COBBLESTONE) || wallState.`is`(Blocks.STONE_BRICKS)
            return isFloor && !isBlocked
        }

        val queue = ArrayDeque<BlockPos>()
        val parent = HashMap<BlockPos, BlockPos?>()
        queue.add(start)
        parent[start] = null

        var iterations = 0
        while (queue.isNotEmpty() && iterations++ < 1024) {
            val cur = queue.removeFirst()
            if (cur == goal) {
                val path = ArrayList<BlockPos>()
                var step: BlockPos? = cur
                while (step != null) {
                    path += step
                    step = parent[step]
                }
                path.reverse()
                return path
            }
            for ((dx, dz) in DIRS) {
                var nx = cur.x
                var nz = cur.z
                while (true) {
                    val next = BlockPos(nx + dx, FLOOR_Y, nz + dz)
                    if (!passable(next)) break
                    nx = next.x
                    nz = next.z
                    if (next == goal) break
                }
                val stop = BlockPos(nx, FLOOR_Y, nz)
                if (stop != cur && stop !in parent) {
                    parent[stop] = cur
                    queue.add(stop)
                }
            }
        }
        return emptyList()
    }

    fun blocksWrongHit(entity: Entity?, playerPos: BlockPos): Boolean {
        if (completed || !isInRoom() || route.size < 2) return false
        if (entity !is Silverfish) return false
        val start = route[0]
        val next = route[1]
        val moveDx = (next.x - start.x).coerceIn(-1, 1)
        val moveDz = (next.z - start.z).coerceIn(-1, 1)
        val hitDx = (start.x - playerPos.x).coerceIn(-1, 1)
        val hitDz = (start.z - playerPos.z).coerceIn(-1, 1)
        return hitDx != moveDx || hitDz != moveDz
    }

    fun render(ctx: WorldRender.Context, showRoute: Boolean, routeColor: Color, nextColor: Color) {
        if (completed || !isInRoom() || route.size < 2) return
        if (showRoute) {
            val rgba = routeColor.rgba
            for (i in 0 until route.size - 1) {
                val a = route[i]
                val b = route[i + 1]
                ctx.line(
                    a.x + 0.5, a.y + 1.15, a.z + 0.5,
                    b.x + 0.5, b.y + 1.15, b.z + 0.5,
                    rgba,
                    lineWidth = 3f,
                    depth = true,
                )
            }
        }
        val next = route[1]
        val box = AABB(next.x.toDouble(), next.y + 1.0, next.z.toDouble(), next.x + 1.0, next.y + 2.0, next.z + 1.0)
        PuzzleDraw.box(ctx, box, nextColor, BoxStyle.FILLED_OUTLINE, depth = false, lineWidth = 2.5f)
    }
}
