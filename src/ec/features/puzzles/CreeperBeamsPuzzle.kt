package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundSoundPacket
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.BlockHitResult
import net.minecraft.world.phys.Vec3
import kotlin.math.sqrt

/**
 * Clean-room Creeper Beams solver backed by `/assets/engineerclient/puzzles/creeper-beams-pairs.json`.
 * Evaluates candidate valid/maybe pairs while accounting for configured risk, spread,
 * teammate reach, punch slack, and arrow-window tuning parameters.
 */
object CreeperBeamsPuzzle {
    private const val ROOM_NAME = "Creeper Beams"
    private const val TARGET_BEAMS = 4

    data class Tuning(
        val spreadSds: Double,
        val spreadLines: Boolean,
        val punchSlack: Double,
        val arrowWindow: Int,
        val teammateReach: Double,
        val maxPairRisk: Double,
    )

    data class ActivePair(val a: BlockPos, val b: BlockPos, val risk: Double, val color: Color)

    private val PALETTE = arrayOf(
        Color(0xFF55FF55.toInt()),
        Color(0xFF55FFFF.toInt()),
        Color(0xFFFFAA00.toInt()),
        Color(0xFFFF55FF.toInt()),
        Color(0xFFFFFF55.toInt()),
        Color(0xFF5555FF.toInt()),
    )

    private var activeFrame: RoomFrame? = null
    private val activePairs = ArrayList<ActivePair>()
    private val usedLanterns = HashSet<BlockPos>()
    private var selectedLantern: BlockPos? = null
    private var linkedCount = 0
    private var completed = false

    fun reset() {
        activeFrame = null
        activePairs.clear()
        usedLanterns.clear()
        selectedLantern = null
        linkedCount = 0
        completed = false
    }

    fun markCompleted() {
        completed = true
    }

    fun isInRoom(): Boolean = RoomFrame.currentRoom()?.kind?.name.equals(ROOM_NAME, ignoreCase = true)

    fun onSound(packet: ClientboundSoundPacket) {
        if (completed || !isInRoom()) return
        val id = packet.sound.value().location.path
        if (id == "entity.elder_guardian.hurt" && packet.pitch >= 1.99f) {
            linkedCount++
            if (linkedCount >= TARGET_BEAMS) {
                completed = true
                PuzzleSolvers.onPuzzleComplete(ROOM_NAME)
            }
        }
    }

    fun onTick(mc: Minecraft, tuning: Tuning) {
        if (completed) return
        val level = mc.level ?: return
        val found = RoomFrame.findRoom(ROOM_NAME) ?: return
        val frame = found.second

        if (activeFrame != frame) {
            reset()
            activeFrame = frame
        }

        val table = PuzzleAssets.creeperBeams
        val candidates = ArrayList<ActivePair>()
        val used = HashSet<BlockPos>()

        val orderedRows = ArrayList<BeamPairStats>(table.valid.size + table.maybe.size)
        orderedRows.addAll(table.valid)
        orderedRows.addAll(table.maybe)
        orderedRows.sortWith(compareBy<BeamPairStats> { it.pWrong }.thenByDescending { it.keptBefore })

        val remainingTarget = (TARGET_BEAMS - linkedCount).coerceAtLeast(1)
        var colorIdx = 0
        for (row in orderedRows) {
            if (row.pWrong > tuning.maxPairRisk) continue
            val posA = frame.toWorld(row.key.a)
            val posB = frame.toWorld(row.key.b)
            if (posA in used || posB in used) continue
            if (!level.getBlockState(posA).`is`(Blocks.SEA_LANTERN) || !level.getBlockState(posB).`is`(Blocks.SEA_LANTERN)) {
                continue
            }
            used += posA
            used += posB
            candidates += ActivePair(posA, posB, row.pWrong, PALETTE[colorIdx % PALETTE.size])
            colorIdx++
            if (candidates.size >= remainingTarget) break
        }

        activePairs.clear()
        activePairs.addAll(candidates)
        usedLanterns.clear()
        usedLanterns.addAll(used)
    }

    fun blocksWrongHit(mc: Minecraft, tuning: Tuning): Boolean {
        val hit = mc.hitResult as? BlockHitResult ?: return false
        return blocksWrongPos(mc, hit.blockPos, tuning)
    }

    fun blocksWrongPos(mc: Minecraft, pos: BlockPos, tuning: Tuning): Boolean {
        if (completed || !isInRoom() || activePairs.isEmpty()) return false
        val level = mc.level ?: return false
        if (!level.getBlockState(pos).`is`(Blocks.SEA_LANTERN)) return false

        val inSolution = activePairs.any { it.a == pos || it.b == pos }
        if (inSolution) return false

        // Allow hit only if within punchSlack distance of a valid lantern.
        val slackSq = tuning.punchSlack * tuning.punchSlack
        val nearValid = activePairs.any { pair ->
            distSq(pos, pair.a) <= slackSq || distSq(pos, pair.b) <= slackSq
        }
        return !nearValid
    }

    fun render(
        ctx: WorldRender.Context,
        style: BoxStyle,
        drawLines: Boolean,
        colorAlpha: Float,
        nextTracer: Boolean,
        nextTracerColor: Color,
        tuning: Tuning,
    ) {
        if (completed || !isInRoom() || activePairs.isEmpty()) return
        val alpha = colorAlpha.coerceIn(0.05f, 1f)

        var nearest: BlockPos? = null
        var nearestDist = Double.MAX_VALUE
        val cam = ctx.cam

        for (pair in activePairs) {
            val col = pair.color.withAlpha(alpha)
            PuzzleDraw.block(ctx, pair.a, col, style, depth = false, lineWidth = 2f)
            PuzzleDraw.block(ctx, pair.b, col, style, depth = false, lineWidth = 2f)
            if (drawLines) {
                val width = if (tuning.spreadLines) (2.0 + tuning.spreadSds * 0.4).toFloat() else 2f
                ctx.line(
                    pair.a.x + 0.5, pair.a.y + 0.5, pair.a.z + 0.5,
                    pair.b.x + 0.5, pair.b.y + 0.5, pair.b.z + 0.5,
                    col.rgba,
                    lineWidth = width,
                    depth = false,
                )
            }
            for (p in arrayOf(pair.a, pair.b)) {
                val d = sqrt((p.x + 0.5 - cam.x).let { it * it } + (p.y + 0.5 - cam.y).let { it * it } + (p.z + 0.5 - cam.z).let { it * it })
                if (d < nearestDist) {
                    nearestDist = d
                    nearest = p
                }
            }
        }

        if (nextTracer && nearest != null) {
            PuzzleDraw.tracer(ctx, Vec3(nearest.x + 0.5, nearest.y + 0.5, nearest.z + 0.5), nextTracerColor, 2f)
        }
    }

    private fun distSq(a: BlockPos, b: BlockPos): Double {
        val dx = (a.x - b.x).toDouble()
        val dy = (a.y - b.y).toDouble()
        val dz = (a.z - b.z).toDouble()
        return dx * dx + dy * dy + dz * dz
    }
}
