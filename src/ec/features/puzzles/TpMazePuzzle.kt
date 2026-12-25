package adm.ec.features.puzzles

import adm.ec.utils.Color
import adm.ec.utils.render.BoxStyle
import adm.kit.WorldRender
import net.minecraft.client.Minecraft
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Clean-room Teleport Maze solver.
 * Tracks teleport frame pads in the room, logs visited pads when the server sends
 * a teleport position packet, and intersects yaw rays to narrow down the final pad.
 */
object TpMazePuzzle {
    private const val ROOM_NAME = "Teleport Maze"
    private const val MIN_COS = 0.995
    private const val PAD_TOP_OFFSET = 0.8125

    data class Pad(val pos: BlockPos, var visited: Boolean = false, var candidateCount: Int = 0)

    private var activeFrame: RoomFrame? = null
    private val pads = ArrayList<Pad>()
    private val cells = HashMap<Long, MutableList<Pad>>()
    private val rayOrigins = ArrayList<Pair<Vec3, Vec3>>() // origin, unit dir
    private val correctPads = LinkedHashSet<BlockPos>()
    private var completed = false
    private var lastPlayerPos: Vec3? = null

    fun reset() {
        activeFrame = null
        pads.clear()
        cells.clear()
        rayOrigins.clear()
        correctPads.clear()
        completed = false
        lastPlayerPos = null
    }

    fun markCompleted() {
        completed = true
    }

    fun isInRoom(): Boolean = RoomFrame.currentRoom()?.kind?.name.equals(ROOM_NAME, ignoreCase = true)

    fun onTick(mc: Minecraft) {
        if (completed) return
        val level = mc.level ?: return
        val player = mc.player ?: return
        val found = RoomFrame.findRoom(ROOM_NAME) ?: return
        val frame = found.second

        if (activeFrame != frame) {
            reset()
            activeFrame = frame
            scanPads(level, frame)
        }
        if (frame.contains(player.x, player.z)) {
            lastPlayerPos = Vec3(player.x, player.y, player.z)
        }
    }

    fun onTeleportPacket(packet: ClientboundPlayerPositionPacket) {
        if (completed) return
        val frame = activeFrame ?: return
        val change = packet.change()
        val dest = change.position()
        if (!frame.contains(dest.x, dest.z)) return

        lastPlayerPos?.let { prev ->
            findClosestPad(prev, 2.2)?.let { it.visited = true }
        }
        findClosestPad(dest, 2.2)?.let { it.visited = true }

        val yawRad = Math.toRadians(change.yRot().toDouble())
        val dir = Vec3(-sin(yawRad), 0.0, cos(yawRad))
        rayOrigins += Vec3(dest.x, dest.y, dest.z) to dir
        recomputeCandidates()
    }

    private fun scanPads(level: net.minecraft.world.level.Level, frame: RoomFrame) {
        pads.clear()
        cells.clear()
        for (rx in 0..30) {
            for (rz in 0..30) {
                val pos = frame.toWorld(rx, 69, rz)
                val state = level.getBlockState(pos)
                if (state.`is`(Blocks.END_PORTAL_FRAME)) {
                    val pad = Pad(pos)
                    pads += pad
                    val key = ((rx / 10).toLong() shl 32) or ((rz / 10).toLong() and 0xFFFFFFFFL)
                    cells.getOrPut(key) { ArrayList() }.add(pad)
                }
            }
        }
    }

    private fun findClosestPad(pos: Vec3, maxDist: Double): Pad? {
        var best: Pad? = null
        var bestSq = maxDist * maxDist
        for (pad in pads) {
            val dx = pad.pos.x + 0.5 - pos.x
            val dz = pad.pos.z + 0.5 - pos.z
            val d2 = dx * dx + dz * dz
            if (d2 < bestSq) {
                bestSq = d2
                best = pad
            }
        }
        return best
    }

    private fun recomputeCandidates() {
        for (pad in pads) pad.candidateCount = 0
        correctPads.clear()
        if (rayOrigins.isEmpty()) return

        for (pad in pads) {
            val px = pad.pos.x + 0.5
            val pz = pad.pos.z + 0.5
            var matches = 0
            for ((origin, dir) in rayOrigins) {
                val vx = px - origin.x
                val vz = pz - origin.z
                val len = sqrt(vx * vx + vz * vz)
                if (len < 1.0) continue
                val dot = (vx * dir.x + vz * dir.z) / len
                if (dot >= MIN_COS) matches++
            }
            pad.candidateCount = matches
            if (matches == rayOrigins.size) correctPads += pad.pos
        }
    }

    fun render(
        ctx: WorldRender.Context,
        oneColor: Color,
        multipleColor: Color,
        visitedColor: Color,
        showTracer: Boolean,
        tracerColor: Color,
    ) {
        if (completed || pads.isEmpty() || !isInRoom()) return
        val singleMatch = correctPads.size == 1

        for (pad in pads) {
            val p = pad.pos
            val box = AABB(p.x.toDouble(), p.y + 0.0, p.z.toDouble(), p.x + 1.0, p.y + PAD_TOP_OFFSET, p.z + 1.0)
            when {
                p in correctPads -> {
                    val col = if (singleMatch) oneColor else multipleColor
                    PuzzleDraw.box(ctx, box, col, BoxStyle.FILLED_OUTLINE, depth = false, lineWidth = 2.5f)
                    if (singleMatch && showTracer) {
                        PuzzleDraw.tracer(ctx, Vec3(p.x + 0.5, p.y + PAD_TOP_OFFSET, p.z + 0.5), tracerColor, 2f)
                    }
                }
                pad.visited -> PuzzleDraw.box(ctx, box, visitedColor, BoxStyle.FILLED_OUTLINE, depth = true, lineWidth = 1.5f)
            }
        }
    }
}
