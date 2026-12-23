package adm.features.devices

import adm.kit.Feature
import adm.kit.WorldRender
import adm.line.Core
import adm.line.Encoder
import adm.line.Run
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import java.util.ArrayDeque

object Devices : Feature("devices") {
    val simonSays by toggle("Simon Says", true)
    val arrowAlign by toggle("Arrow Align", true)
    val lights by toggle("Lights", true)
    val pre4 by toggle("Pre-4 / i4", true)

    private val ssOrder = ArrayList<BlockPos>()
    private val ssSeen = HashSet<BlockPos>()
    private var lastPhase = ""

    // 5x5 grid values: -1 = empty/wall, -2 = start, -3 = target, 0..7 = clockwise orientation (0=N, 2=E, 4=S, 6=W)
    // For any grid of rotatable arrows (values 0..7, 0=right, 2=down, 4=left, 6=up), returns cellIdx -> clockwise clicks.
    fun solveArrowAlign(grid: IntArray, startIdx: Int, targetIdx: Int): Map<Int, Int> {
        require(grid.size == 25) { "Arrow Align grid must have 25 cells" }
        if (startIdx !in 0..24 || targetIdx !in 0..24) return emptyMap()
        val dr = intArrayOf(0, 1, 0, -1) // E, S, W, N
        val dc = intArrayOf(1, 0, -1, 0)
        val dirVal = intArrayOf(0, 2, 4, 6)

        val prev = IntArray(25) { -1 }
        val prevDir = IntArray(25) { -1 }
        val visited = BooleanArray(25)
        val q = ArrayDeque<Int>()
        visited[startIdx] = true
        q.add(startIdx)

        while (q.isNotEmpty()) {
            val cur = q.removeFirst()
            if (cur == targetIdx) break
            val r = cur / 5
            val c = cur % 5
            for (d in 0..3) {
                val nr = r + dr[d]
                val nc = c + dc[d]
                if (nr !in 0..4 || nc !in 0..4) continue
                val nxt = nr * 5 + nc
                if (visited[nxt] || grid[nxt] < 0) continue
                visited[nxt] = true
                prev[nxt] = cur
                prevDir[nxt] = dirVal[d]
                q.add(nxt)
            }
        }
        if (!visited[targetIdx]) return emptyMap()

        val clicks = LinkedHashMap<Int, Int>()
        var node = targetIdx
        while (prev[node] != -1) {
            val from = prev[node]
            val needed = prevDir[node]
            val current = grid[from] and 7
            val diff = (needed - current + 8) % 8
            if (diff != 0) clicks[from] = diff
            node = from
        }
        return clicks
    }

    init {
        tick {
            if (!Encoder.live || !Core.inDungeon || Run.phase != "terms") {
                if (ssOrder.isNotEmpty() || ssSeen.isNotEmpty()) {
                    ssOrder.clear()
                    ssSeen.clear()
                }
                lastPhase = Run.phase.orEmpty()
                return@tick
            }
            if (lastPhase != "terms") {
                ssOrder.clear()
                ssSeen.clear()
                lastPhase = "terms"
            }
            if (!simonSays) return@tick
            val level = Minecraft.getInstance().level ?: return@tick
            val pos = BlockPos.MutableBlockPos()
            var anyLit = false
            for (y in 120..123) {
                for (z in 92..95) {
                    pos.set(110, y, z)
                    if (level.getBlockState(pos).block === Blocks.SEA_LANTERN) {
                        anyLit = true
                        val bp = pos.immutable()
                        if (ssSeen.add(bp)) ssOrder += bp
                    }
                }
            }
            if (!anyLit && ssOrder.isNotEmpty()) {
                // Keep sequence for clicking once lanterns clear
            }
        }

        WorldRender.register(this) { ctx ->
            if (!Encoder.live || !Core.inDungeon || Run.phase != "terms") return@register
            val level = Minecraft.getInstance().level ?: return@register

            if (simonSays && ssOrder.isNotEmpty()) {
                for ((i, bp) in ssOrder.withIndex()) {
                    val col = if (i == 0) 0xFF55FF55.toInt() else 0xFFFFFF55.toInt()
                    ctx.outlineBox(bp.x - 0.05, bp.y + 0.05, bp.z + 0.05, bp.x + 0.25, bp.y + 0.95, bp.z + 0.95, col, 3f)
                    ctx.label(bp.x - 0.2, bp.y + 0.5, bp.z + 0.5, "§e${i + 1}")
                }
            }

            if (lights) {
                val pos = BlockPos.MutableBlockPos()
                for (y in 118..122) {
                    for (z in 76..80) {
                        pos.set(60, y, z)
                        val b = level.getBlockState(pos).block
                        if (b === Blocks.REDSTONE_LAMP) {
                            ctx.outlineBox(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(), pos.x + 1.0, pos.y + 1.0, pos.z + 1.0, 0xFFFF5555.toInt(), 2f)
                        }
                    }
                }
            }

            if (pre4) {
                val pos = BlockPos.MutableBlockPos()
                for (y in 126..130) {
                    for (x in 64..68) {
                        pos.set(x, y, 50)
                        if (level.getBlockState(pos).block === Blocks.EMERALD_BLOCK) {
                            ctx.filledBox(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble(), pos.x + 1.0, pos.y + 1.0, pos.z + 1.0, 0x6655FF55)
                        }
                    }
                }
            }
        }
    }
}
