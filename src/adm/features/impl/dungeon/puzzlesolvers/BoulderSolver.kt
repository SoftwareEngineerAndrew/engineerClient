package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.BlockUpdateEvent
import com.adm.events.RenderExtractEvent
import com.adm.events.RoomEnterEvent
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.Color
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawStyledBox
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.AABB

object BoulderSolver {
    private var room: DungeonRoom? = null
    private var board = 0L
    private var boxes: List<AABB> = emptyList()
    @Volatile private var gen = 0

    fun onRoomEnter(event: RoomEnterEvent) {
        val room = event.room?.takeIf { it.data?.name == "Boulder" } ?: return reset()
        if (room == this.room) return
        val level = mc.level ?: return
        this.room = room
        var b = 0L
        for (i in 0 until BoulderSearch.CELLS) if (isBoulder(level.getBlockState(room.getRealCoords(BoulderSearch.posOf(i))))) b = b or (1L shl i)
        solve(room, b)
    }

    fun onBlockChange(event: BlockUpdateEvent) {
        val room = room?.takeIf { it == DungeonUtils.currentRoom } ?: return
        val i = BoulderSearch.cellOf(room.getRelativeCoords(event.pos))
        if (i < 0) return
        val b = if (isBoulder(event.updated)) board or (1L shl i) else board and (1L shl i).inv()
        if (b != board) solve(room, b)
    }

    private fun isBoulder(state: BlockState) = state.`is`(Blocks.BIRCH_PLANKS) || state.`is`(Blocks.JUNGLE_PLANKS)

    private fun solve(room: DungeonRoom, b: Long) {
        board = b
        boxes = emptyList()
        val g = ++gen
        PuzzleSolvers.worker.execute {
            val pushes = BoulderSearch.solve(b) { gen == g } ?: return@execute
            mc.execute {
                if (gen != g || this.room != room) return@execute
                boxes = pushes.map { AABB(room.getRealCoords(BoulderSearch.facePos(it))) }
            }
        }
    }

    fun onRenderWorld(event: RenderExtractEvent, showAllBoulderClicks: Boolean, boulderStyle: BoxStyle, boulderColor: Color) {
        if (boxes.isEmpty() || DungeonUtils.currentRoomName != "Boulder") return
        if (showAllBoulderClicks) for (box in boxes) event.drawStyledBox(box, boulderColor, boulderStyle, false)
        else event.drawStyledBox(boxes[0], boulderColor, boulderStyle, false)
    }

    fun reset() {
        room = null
        board = 0L
        boxes = emptyList()
        gen++
    }
}

// room frame: 7x6 grid of 3x3 cells wall to wall x 5..25, z 8..25, boulder = birch/jungle planks at the cell's middle, y 65.
// open strips north z 5..7 (entry) and south z 26 (to the chest). Push = from face cell F the boulder moves one cell
// to the far side and deletes any boulder it lands on (replays every push of Odin's 8 fixed answers).
internal object BoulderSearch {
    const val COLS = 7
    const val ROWS = 6
    const val CELLS = COLS * ROWS
    private const val Y = 65
    private val DX = intArrayOf(1, -1, 0, 0)
    private val DZ = intArrayOf(0, 0, 1, -1)
    private const val SOUTH = 2
    private const val SOUTH_ROW = ((1L shl COLS) - 1) shl (COLS * (ROWS - 1))

    fun posOf(i: Int) = BlockPos(6 + 3 * (i % COLS), Y, 9 + 3 * (i / COLS))

    fun cellOf(rel: BlockPos): Int {
        if (rel.y != Y || rel.x !in 6..24 || rel.z !in 9..24 || (rel.x - 6) % 3 != 0 || (rel.z - 9) % 3 != 0) return -1
        return (rel.z - 9) / 3 * COLS + (rel.x - 6) / 3
    }

    // push = cell * 4 + dir; box on the boulder's block facing the pusher
    fun facePos(push: Int): BlockPos {
        val d = push and 3
        return posOf(push shr 2).offset(-DX[d], 0, -DZ[d])
    }

    private fun step(i: Int, d: Int): Int {
        val col = i % COLS + DX[d]
        val row = i / COLS + DZ[d]
        return if (col in 0 until COLS && row in 0 until ROWS) row * COLS + col else -1
    }

    fun reach(board: Long): Long {
        var seen = 0L
        val queue = IntArray(CELLS)
        var n = 0
        for (c in 0 until COLS) if (board and (1L shl c) == 0L) { seen = seen or (1L shl c); queue[n++] = c }
        var head = 0
        while (head < n) {
            val i = queue[head++]
            for (d in 0 until 4) {
                val j = step(i, d)
                if (j < 0 || (board or seen) and (1L shl j) != 0L) continue
                seen = seen or (1L shl j)
                queue[n++] = j
            }
        }
        return seen
    }

    // empty south cells never come back (no push empties one before you can walk to it), and one is only walked to
    // through the cell above it -> solvable iff some south hole has that cell empty or isn't on an edge column.
    // Then clearing a neighbour column top-down (<= 5 pushes) and one sideways push opens it: BFS depth <= 6.
    fun live(board: Long): Boolean {
        for (c in 0 until COLS) {
            val south = COLS * (ROWS - 1) + c
            if (board and (1L shl south) != 0L) continue
            if (board and (1L shl (south - COLS)) == 0L || c in 1 until COLS - 1) return true
        }
        return false
    }

    // board after the push, null if it can't be made
    fun push(board: Long, reach: Long, push: Int): Long? {
        val i = push shr 2
        val d = push and 3
        if (board and (1L shl i) == 0L) return null
        val to = step(i, d)
        if (to < 0) return null
        val face = step(i, d xor 1)
        val canStand = if (face < 0) d == SOUTH && i < COLS else reach and (1L shl face) != 0L
        return if (canStand) (board and (1L shl i).inv()) or (1L shl to) else null
    }

    // fewest pushes until an empty south-row cell is walkable from the north strip; null = none or cancelled
    fun solve(start: Long, alive: () -> Boolean): IntArray? {
        var boards = LongArray(1024)
        var parent = IntArray(1024)
        var move = IntArray(1024)
        var index = IntArray(2048) { -1 }
        var size = 0

        fun slot(b: Long, table: IntArray): Int {
            var h = (java.lang.Long.hashCode(b * -0x61c8864680b583ebL) and Int.MAX_VALUE) and (table.size - 1)
            while (table[h] >= 0 && boards[table[h]] != b) h = (h + 1) and (table.size - 1)
            return h
        }
        fun add(b: Long, from: Int, push: Int) {
            if (size == boards.size) {
                boards = boards.copyOf(size * 2); parent = parent.copyOf(size * 2); move = move.copyOf(size * 2)
            }
            if (size * 2 >= index.size) {
                val grown = IntArray(index.size * 2) { -1 }
                for (k in 0 until size) grown[slot(boards[k], grown)] = k
                index = grown
            }
            boards[size] = b; parent[size] = from; move[size] = push
            index[slot(b, index)] = size++
        }

        if (!live(start)) return null
        add(start, -1, 0)
        var head = 0
        while (head < size) {
            if (!alive()) return null
            val at = head++
            val board = boards[at]
            val reach = reach(board)
            if (reach and SOUTH_ROW != 0L) {
                var n = 0
                var k = at
                while (parent[k] >= 0) { n++; k = parent[k] }
                val out = IntArray(n)
                k = at
                while (parent[k] >= 0) { out[--n] = move[k]; k = parent[k] }
                return out
            }
            for (i in 0 until CELLS) {
                if (board and (1L shl i) == 0L) continue
                for (d in 0 until 4) {
                    val next = push(board, reach, i * 4 + d) ?: continue
                    if (!live(next) || index[slot(next, index)] >= 0) continue
                    add(next, at, i * 4 + d)
                }
            }
        }
        return null
    }
}
