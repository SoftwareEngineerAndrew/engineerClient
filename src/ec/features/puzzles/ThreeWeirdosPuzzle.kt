package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import adm.line.TextPlain
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.phys.Vec3

/**
 * Clean-room Three Weirdos solver.
 * Matches NPC chat dialogue against the canonical truth/lie statements,
 * maps speakers to their nearby chest positions, highlights correct/wrong chests,
 * draws optional tracer, and blocks wrong chest clicks.
 */
object ThreeWeirdosPuzzle {
    private const val ROOM_NAME = "Three Weirdos"

    private val TRUTH_PHRASES = listOf(
        "The reward is not in my chest!",
        "At least one of them is lying, and the reward is not in",
        "My chest doesn't have the reward we are all looking for",
        "My chest has the reward and I'm telling the truth!",
        "The reward isn't in any of our chests",
        "Both of them are telling the truth",
    )

    private val NPC_RE = Regex("""^\[NPC]\s*([^:]+):\s*(.+)$""")

    private var correctNpc: String? = null
    private val wrongNpcs = HashSet<String>()
    private var correctChest: BlockPos? = null
    private val wrongChests = LinkedHashSet<BlockPos>()
    private var completed = false

    fun reset() {
        correctNpc = null
        wrongNpcs.clear()
        correctChest = null
        wrongChests.clear()
        completed = false
    }

    fun markCompleted() {
        completed = true
    }

    fun isInRoom(): Boolean = RoomFrame.currentRoom()?.kind?.name.equals(ROOM_NAME, ignoreCase = true)

    fun isCorrectStatement(message: String): Boolean {
        val clean = TextPlain.strip(message).trim()
        return TRUTH_PHRASES.any { clean.contains(it, ignoreCase = true) }
    }

    fun onChat(rawMessage: String, mc: Minecraft) {
        if (completed) return
        val clean = TextPlain.strip(rawMessage).trim()
        val match = NPC_RE.matchEntire(clean) ?: return
        val speaker = match.groupValues[1].trim()
        val line = match.groupValues[2].trim()

        if (isCorrectStatement(line)) {
            correctNpc = speaker
            wrongNpcs.remove(speaker)
        } else if (speaker != correctNpc) {
            wrongNpcs += speaker
        }
        resolveChests(mc)
    }

    fun onTick(mc: Minecraft) {
        if (completed) return
        if (correctNpc != null && correctChest == null) {
            resolveChests(mc)
        }
    }

    private fun findNearestChest(level: net.minecraft.world.level.Level, center: BlockPos): BlockPos? {
        var best: BlockPos? = null
        var bestDist = Int.MAX_VALUE
        for (dx in -2..2) {
            for (dy in -2..1) {
                for (dz in -2..2) {
                    val p = center.offset(dx, dy, dz)
                    val s = level.getBlockState(p)
                    if (s.`is`(net.minecraft.world.level.block.Blocks.CHEST) || s.`is`(net.minecraft.world.level.block.Blocks.TRAPPED_CHEST)) {
                        val d = dx * dx + dy * dy + dz * dz
                        if (d < bestDist) {
                            bestDist = d
                            best = p.immutable()
                        }
                    }
                }
            }
        }
        return best
    }

    private fun resolveChests(mc: Minecraft) {
        val level = mc.level ?: return
        val frame = RoomFrame.findRoom(ROOM_NAME)?.second ?: return
        correctChest = null
        wrongChests.clear()

        for (entity in level.entitiesForRendering()) {
            if (entity !is ArmorStand) continue
            if (!frame.contains(entity.x, entity.z)) continue
            val name = TextPlain.strip(entity.customName?.string ?: continue).trim()
            if (name.isEmpty()) continue
            val chest = findNearestChest(level, entity.blockPosition()) ?: BlockPos(entity.blockX, entity.blockY, entity.blockZ)
            when {
                correctNpc != null && name.equals(correctNpc, ignoreCase = true) -> correctChest = chest
                wrongNpcs.any { it.equals(name, ignoreCase = true) } -> wrongChests += chest
            }
        }
    }

    fun blocksWrongClick(pos: BlockPos): Boolean {
        if (completed || !isInRoom()) return false
        return pos in wrongChests
    }

    fun render(
        ctx: WorldRender.Context,
        correctColor: Color,
        wrongColor: Color,
        style: BoxStyle,
        showTracer: Boolean,
        tracerColor: Color,
    ) {
        if (completed || !isInRoom()) return
        correctChest?.let { pos ->
            PuzzleDraw.block(ctx, pos, correctColor, style, depth = false, lineWidth = 2.5f)
            if (showTracer) {
                PuzzleDraw.tracer(ctx, Vec3(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5), tracerColor, 2f)
            }
        }
        for (pos in wrongChests) {
            PuzzleDraw.block(ctx, pos, wrongColor, style, depth = true, lineWidth = 1.5f)
        }
    }
}
