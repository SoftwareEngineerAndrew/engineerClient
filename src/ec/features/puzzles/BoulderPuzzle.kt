package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks

/**
 * Clean-room Boulder solver backed by `/assets/engineerclient/puzzles/boulder-solutions.json`.
 * Reads the 6x7 boulder occupancy bitstring inside the room and highlights either the next
 * button click or all remaining solution clicks.
 */
object BoulderPuzzle {
    private const val ROOM_NAME = "Boulder"
    private const val ROWS = 6
    private const val COLS = 7
    private const val START_X = 6
    private const val START_Z = 9
    private const val STRIDE = 3
    private const val BOX_Y = 66

    private var activeFrame: RoomFrame? = null
    private var steps: List<BoulderStep> = emptyList()
    private val clicked = HashSet<BlockPos>()
    private var completed = false

    fun reset() {
        activeFrame = null
        steps = emptyList()
        clicked.clear()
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

        if (activeFrame != frame || steps.isEmpty()) {
            activeFrame = frame
            val pattern = scanPattern(level, frame)
            steps = PuzzleAssets.boulderSolutions[pattern].orEmpty()
        }
    }

    fun onBlockClick(pos: BlockPos) {
        if (!isInRoom()) return
        clicked += pos
    }

    private const val END_X = 24
    private const val END_Z = 24

    fun scanPattern(level: net.minecraft.world.level.Level, frame: RoomFrame): String {
        val sb = StringBuilder(ROWS * COLS)
        for (r in 0 until ROWS) {
            for (c in 0 until COLS) {
                val p = frame.toWorld(END_X - c * STRIDE, BOX_Y, END_Z - r * STRIDE)
                val state = level.getBlockState(p)
                sb.append(if (state.isAir || state.`is`(Blocks.WATER) || state.`is`(Blocks.LIGHT)) '0' else '1')
            }
        }
        return sb.toString()
    }

    fun render(
        ctx: WorldRender.Context,
        showAll: Boolean,
        style: BoxStyle,
        color: Color,
    ) {
        if (completed || !isInRoom() || steps.isEmpty()) return
        val frame = activeFrame ?: return

        val remaining = steps.mapNotNull { step ->
            val pos = frame.toWorld(step.clickX, 65, step.clickZ)
            if (pos in clicked) null else pos
        }
        if (remaining.isEmpty()) return

        val toDraw = if (showAll) remaining else listOf(remaining.first())
        for (pos in toDraw) {
            PuzzleDraw.block(ctx, pos, color, style, depth = false, lineWidth = 2.5f)
        }
    }
}
