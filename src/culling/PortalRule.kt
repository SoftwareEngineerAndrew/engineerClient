package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * 3D portal-frustum BFS over the dungeon's 6x6 tile grid. Pure and allocation-free on the hot path.
 *
 * Starting from ALL tiles of the camera's current room(s), keeps the entire current room unconditionally
 * and traverses OPEN_DOOR / UNKNOWN / broken-wall edges, clipping a 2D NDC screen rect through each
 * doorway's padded 3D bounding box.
 */
object PortalRule {
    const val ROOF_Y = 105.0
    const val MAX_STEPS = 5
    const val MARGIN = 1.5
    const val ANGLE_MARGIN_DEG = 15.0
    const val DOOR_Y_MIN = 69.0
    const val DOOR_Y_MAX = 73.0
    private const val QUEUE_CAP = 64
    private const val QUEUE_MASK = QUEUE_CAP - 1

    private val DX = intArrayOf(1, -1, 0, 0)
    private val DZ = intArrayOf(0, 0, 1, -1)

    /** Reusable scratch buffers for zero-allocation per-frame portal solving on the render thread. */
    class Solver {
        private val rx0 = FloatArray(DungeonFrame.TILE_COUNT)
        private val ry0 = FloatArray(DungeonFrame.TILE_COUNT)
        private val rx1 = FloatArray(DungeonFrame.TILE_COUNT)
        private val ry1 = FloatArray(DungeonFrame.TILE_COUNT)
        private val steps = IntArray(DungeonFrame.TILE_COUNT)
        private val queue = IntArray(QUEUE_CAP)
        private val projOut = FloatArray(4)

        fun relevantAt(
            cx: Double,
            cy: Double,
            cz: Double,
            yawDeg: Float,
            pitchDeg: Float,
            fovDeg: Float,
            aspect: Float,
            useFrustum: Boolean,
            cullClosedDoors: Boolean,
            trackBrokenWalls: Boolean,
            broken: BooleanArray?,
            link: (Int) -> Link,
        ): Long {
            if (cy > ROOF_Y) return 0L
            val bx = Math.floor(cx).toInt()
            val bz = Math.floor(cz).toInt()
            val txRange = TileRule.tilesAt(bx)
            val tzRange = TileRule.tilesAt(bz)
            if (txRange.isEmpty() || tzRange.isEmpty()) return 0L

            var cameraMask = 0L
            var startMask = 0L
            for (tz in tzRange) {
                for (tx in txRange) {
                    val joinRoom = TileRule.room(tx, tz) { link(it) == Link.JOIN }
                    if (java.lang.Long.bitCount(joinRoom) > TileRule.MAX_ROOM) return 0L
                    cameraMask = cameraMask or TileRule.bit(tx, tz)
                    startMask = startMask or TileRule.room(tx, tz) { link(it).joins }
                }
            }
            if (startMask == 0L) return 0L

            var head = 0
            var tail = 0
            var reachedMask = startMask
            var inQueueMask = cameraMask
            for (t in 0 until DungeonFrame.TILE_COUNT) {
                val bit = 1L shl t
                if ((cameraMask and bit) != 0L) {
                    rx0[t] = -1f
                    ry0[t] = -1f
                    rx1[t] = 1f
                    ry1[t] = 1f
                    steps[t] = 0
                    queue[tail++ and QUEUE_MASK] = t
                } else if ((startMask and bit) != 0L) {
                    rx0[t] = 1f
                    ry0[t] = 1f
                    rx1[t] = -1f
                    ry1[t] = -1f
                    steps[t] = Int.MAX_VALUE
                }
            }

            // Camera basis (Minecraft yaw: 0=+Z, 90=-X; pitch: +down, -up)
            val yr = Math.toRadians(yawDeg.toDouble())
            val pr = Math.toRadians(pitchDeg.toDouble())
            val fx = -sin(yr) * cos(pr)
            val fy = -sin(pr)
            val fz = cos(yr) * cos(pr)
            val rx = -cos(yr)
            val rz = -sin(yr)
            val ux = -rz * fy
            val uy = rz * fx - rx * fz
            val uz = rx * fy

            val clampedFov = min(150.0, max(30.0, fovDeg.toDouble()) + ANGLE_MARGIN_DEG)
            val tanY = tan(Math.toRadians(clampedFov * 0.5))
            val tanX = tanY * max(0.5, aspect.toDouble())

            while (head < tail) {
                val t = queue[head++ and QUEUE_MASK]
                inQueueMask = inQueueMask and (1L shl t).inv()
                val tx = t % DungeonFrame.TILES
                val tz = t / DungeonFrame.TILES
                val c0 = rx0[t]; val c1 = ry0[t]; val c2 = rx1[t]; val c3 = ry1[t]
                val curSteps = steps[t]

                for (d in 0 until 4) {
                    val nx = tx + DX[d]
                    val nz = tz + DZ[d]
                    if (nx !in 0 until DungeonFrame.TILES || nz !in 0 until DungeonFrame.TILES) continue
                    val slot = Links.between(tx, tz, DX[d], DZ[d])
                    if (slot < 0) continue

                    val lk = link(slot)
                    var nx0 = c0; var ny0 = c1; var nx1 = c2; var ny1 = c3
                    val isJoin = lk == Link.JOIN
                    val isBroken = !isJoin && trackBrokenWalls && broken != null && slot < broken.size && broken[slot]
                    if (!isJoin) {
                        if (curSteps >= MAX_STEPS) continue
                        if (lk == Link.GAP && !isBroken) continue
                        if (lk == Link.CLOSED_DOOR && cullClosedDoors && !isBroken) continue
                    }

                    if (useFrustum && lk != Link.UNKNOWN) {
                        val acrossX = d < 2
                        val gap = (DungeonFrame.ORIGIN + DungeonFrame.PITCH * (if (acrossX) min(tx, nx) else min(tz, nz)) + DungeonFrame.TILE_SIZE).toDouble()
                        val a0 = DungeonFrame.tileMin(if (acrossX) tz else tx).toDouble()
                        val y0: Double; val y1: Double; val s0: Double; val s1: Double
                        if (isJoin || isBroken) {
                            y0 = 0.0; y1 = 140.0
                            s0 = a0 - MARGIN; s1 = a0 + DungeonFrame.TILE_SIZE + MARGIN
                        } else {
                            y0 = DOOR_Y_MIN - MARGIN; y1 = DOOR_Y_MAX + MARGIN
                            s0 = a0 + 14.0 - MARGIN; s1 = a0 + 17.0 + MARGIN
                        }
                        val ok = if (acrossX) {
                            projectBox(cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, tanX, tanY,
                                gap - 1.0 - MARGIN, y0, s0, gap + 2.0 + MARGIN, y1, s1,
                                c0, c1, c2, c3, projOut)
                        } else {
                            projectBox(cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, tanX, tanY,
                                s0, y0, gap - 1.0 - MARGIN, s1, y1, gap + 2.0 + MARGIN,
                                c0, c1, c2, c3, projOut)
                        }
                        if (!ok) continue
                        nx0 = projOut[0]; ny0 = projOut[1]; nx1 = projOut[2]; ny1 = projOut[3]
                    }
                    val nSteps = if (isJoin) curSteps else curSteps + 1

                    val n = nz * DungeonFrame.TILES + nx
                    val nBit = 1L shl n
                    if ((reachedMask and nBit) != 0L) {
                        if (rx0[n] > rx1[n]) {
                            rx0[n] = nx0; ry0[n] = ny0; rx1[n] = nx1; ry1[n] = ny1
                            steps[n] = nSteps
                        } else if (rx0[n] <= nx0 && ry0[n] <= ny0 && rx1[n] >= nx1 && ry1[n] >= ny1 && steps[n] <= nSteps) {
                            continue
                        } else {
                            rx0[n] = min(rx0[n], nx0)
                            ry0[n] = min(ry0[n], ny0)
                            rx1[n] = max(rx1[n], nx1)
                            ry1[n] = max(ry1[n], ny1)
                            steps[n] = min(steps[n], nSteps)
                        }
                    } else {
                        reachedMask = reachedMask or nBit
                        rx0[n] = nx0; ry0[n] = ny0; rx1[n] = nx1; ry1[n] = ny1
                        steps[n] = nSteps
                    }
                    if ((inQueueMask and nBit) == 0L) {
                        inQueueMask = inQueueMask or nBit
                        queue[tail++ and QUEUE_MASK] = n
                    }
                }
            }

            return reachedMask
        }

        private fun projectBox(
            cx: Double, cy: Double, cz: Double,
            fx: Double, fy: Double, fz: Double,
            rx: Double, rz: Double,
            ux: Double, uy: Double, uz: Double,
            tanX: Double, tanY: Double,
            x0: Double, y0: Double, z0: Double,
            x1: Double, y1: Double, z1: Double,
            c0: Float, c1: Float, c2: Float, c3: Float,
            out: FloatArray,
        ): Boolean {
            var anyFront = false
            var anyBehind = false
            var minX = Float.MAX_VALUE
            var minY = Float.MAX_VALUE
            var maxX = -Float.MAX_VALUE
            var maxY = -Float.MAX_VALUE

            for (k in 0 until 8) {
                val dx = (if ((k and 1) == 0) x0 else x1) - cx
                val dy = (if ((k and 2) == 0) y0 else y1) - cy
                val dz = (if ((k and 4) == 0) z0 else z1) - cz
                val depth = dx * fx + dy * fy + dz * fz
                if (depth <= 0.1) {
                    anyBehind = true
                } else {
                    anyFront = true
                    val sx = ((dx * rx + dz * rz) / (depth * tanX)).toFloat()
                    val sy = ((dx * ux + dy * uy + dz * uz) / (depth * tanY)).toFloat()
                    if (sx < minX) minX = sx
                    if (sx > maxX) maxX = sx
                    if (sy < minY) minY = sy
                    if (sy > maxY) maxY = sy
                }
            }
            if (!anyFront) return false
            if (anyBehind) {
                out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3
                return true
            }
            val nx0 = max(minX, c0)
            val ny0 = max(minY, c1)
            val nx1 = min(maxX, c2)
            val ny1 = min(maxY, c3)
            if (nx0 < nx1 && ny0 < ny1) {
                out[0] = nx0; out[1] = ny0; out[2] = nx1; out[3] = ny1
                return true
            }
            return false
        }
    }
}
