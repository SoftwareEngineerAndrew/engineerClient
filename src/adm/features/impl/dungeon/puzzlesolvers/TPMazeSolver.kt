package com.adm.features.impl.dungeon.puzzlesolvers

import com.adm.AdmMod.mc
import com.adm.events.*
import com.adm.utils.Color
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.core.BlockPos
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.util.Mth
import net.minecraft.world.level.Level
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.phys.*
import kotlin.math.*

object TPMazeSolver {
    private val frameX = intArrayOf(4, 4, 10, 10, 4, 4, 10, 10, 4, 4, 10, 10, 12, 12, 18, 18, 20, 20, 26, 26, 26, 26, 20, 20, 26, 26, 20, 20, 15, 15)
    private val frameZ = intArrayOf(12, 6, 12, 6, 20, 14, 20, 14, 28, 22, 28, 22, 28, 22, 28, 22, 28, 22, 28, 22, 20, 14, 20, 14, 12, 6, 12, 6, 14, 12)
    private val idle = Color(255, 255, 255, 0.5f)
    @Volatile private var pads: Array<BlockPos>? = null
    private val visited = BooleanArray(30); private val possible = BooleanArray(30)
    @Volatile private var possibleCount = 0; @Volatile private var target = -1
    private val shapeState = arrayOfNulls<BlockState>(30); private val shapeBox = arrayOfNulls<AABB>(30); private val boxes = BoxBatch()

    fun onRoomEnter(event: RoomEnterEvent) {
        val room = event.room?.takeIf { it.data?.name == "Teleport Maze" } ?: return
        pads = Array(30) { room.getRealCoords(BlockPos(frameX[it], 69, frameZ[it])) }; shapeState.fill(null)
    }

    fun tpPacket(event: ClientboundPlayerPositionPacket) {
        val p = event.change.position; if (p.y != 69.5 || p.x % 0.5 != 0.0 || p.z % 0.5 != 0.0 || DungeonUtils.currentRoomName != "Teleport Maze") return
        val pads = pads ?: return; val body = mc.player?.boundingBox; var landed = -1
        for (i in 0..29) {
            val pad = pads[i]; val near = touches(pad, p.x - 1, p.y, p.z - 1, p.x + 2, p.y + 1, p.z + 2)
            if (near && landed < 0) landed = i
            if (near || (body != null && touches(pad, body.minX - 1, body.minY, body.minZ - 1, body.maxX + 1, body.maxY, body.maxZ + 1))) visited[i] = true
        }
        if (possibleCount == 0) possible.fill(true); var count = 0
        for (i in 0..29) if (possible[i]) {
            val pad = pads[i]; val keep = !visited[i] && body != null && lookCrosses(pad.x - 0.75, pad.z - 0.75, pad.x + 1.75, pad.z + 1.75, p, event.change.yRot, event.change.xRot) && !touches(pad, body.minX, body.minY, body.minZ, body.maxX, body.maxY, body.maxZ, 0.5)
            possible[i] = keep; if (keep) count++
        }
        possibleCount = count; if (landed < 0) return; if (landed >= 28) { target = -1; return }
        val cell = landed / 4 * 4; var pick = -1; var byLook = -1; var bestTurn = Float.MAX_VALUE; val facing = Mth.wrapDegrees(event.change.yRot)
        for (i in cell until cell + 4) {
            if (i == landed || visited[i]) continue; if (possible[i]) { pick = i; break }
            val pad = pads[i]; val turn = abs(Mth.wrapDegrees((atan2(pad.z + 0.5 - p.z, pad.x + 0.5 - p.x) * 180.0 / Math.PI).toFloat() - 90f) - facing)
            if (turn < bestTurn) { bestTurn = turn; byLook = i }
        }
        target = if (pick >= 0) pick else byLook
    }

    private fun touches(pad: BlockPos, minX: Double, minY: Double, minZ: Double, maxX: Double, maxY: Double, maxZ: Double, grow: Double = 0.0) =
        minX < pad.x + 1 + grow && maxX > pad.x - grow && minY < pad.y + 1.0 && maxY > pad.y.toDouble() && minZ < pad.z + 1 + grow && maxZ > pad.z - grow

    private fun lookCrosses(minX: Double, minZ: Double, maxX: Double, maxZ: Double, p: Vec3, yaw: Float, pitch: Float): Boolean {
        val flat = -cos(-pitch * 0.017453292f).toDouble(); val dx = sin(-yaw * 0.017453292f - 3.1415927f) * flat * 32.0; val dz = cos(-yaw * 0.017453292f - 3.1415927f) * flat * 32.0
        return along(p.x, p.z, dx, dz, minX, minZ, maxZ) || along(p.x, p.z, dx, dz, maxX, minZ, maxZ) || along(p.z, p.x, dz, dx, minZ, minX, maxX) || along(p.z, p.x, dz, dx, maxZ, minX, maxX)
    }

    private fun along(s: Double, o: Double, d: Double, od: Double, at: Double, lo: Double, hi: Double) =
        d * d >= 1e-8 && ((at - s) / d).let { t -> t in 0.0..1.0 && (o + od * t) in lo..hi }

    fun onRenderWorld(event: RenderExtractEvent, cOne: Color, cMult: Color, cVisited: Color, showTracer: Boolean, tracerColor: Color) {
        val pads = pads ?: return; if (DungeonUtils.currentRoomName != "Teleport Maze") return; val level = mc.level ?: return
        val pc = if (possibleCount == 1) cOne else cMult; boxes.clear()
        for (i in 0..29) {
            val box = padBox(level, i, pads[i])
            when { possible[i] && possibleCount > 0 -> boxes.filled(box, pc, false); visited[i] -> boxes.filled(box, cVisited, true); else -> boxes.filled(box, idle, true) }
        }
        event.drawBoxes(boxes)
        if (showTracer && target >= 0) pads[target].let { event.drawTracer(Vec3(it.x + 0.5, it.y + 0.8, it.z + 0.5), tracerColor, false) }
    }

    private fun padBox(level: Level, i: Int, pad: BlockPos): AABB {
        val state = level.getBlockState(pad)
        if (state !== shapeState[i]) { shapeState[i] = state; val s = state.getShape(level, pad).singleEncompassing(); shapeBox[i] = if (s.isEmpty) AABB(pad) else s.bounds().move(pad) }
        return shapeBox[i]!!
    }
    fun reset() { possible.fill(false); possibleCount = 0; visited.fill(false); target = -1 }
}
