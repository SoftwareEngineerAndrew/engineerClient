package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

// 3D portal-frustum solve over dungeon's 6x6 tile grid; pure, alloc-free hot path. Start: all tiles of camera's room(s), kept
// unconditionally; traverse OPEN_DOOR/UNKNOWN/broken-wall edges, clipping 2D NDC screen rect through each doorway's padded 3D
// box (the BFS is PortalBfs, shared with POV Previews).
// Tuning numbers (steps, margins, FOV clamp, roof, depth): CullTunables. Door geometry: DungeonFrame (opening y DOOR_Y_MIN..
// DOOR_TOP_EXCLUSIVE in world coordinates = blocks 69..72, along DOOR_ALONG_MIN..DOOR_ALONG_MAX).
object PortalRule {
    // Door opening box in world coordinates (block 72's top face = lintel y 73).
    const val DOOR_Y_MIN = DungeonFrame.DOOR_Y_MIN.toDouble()
    const val DOOR_Y_TOP = DungeonFrame.DOOR_TOP_EXCLUSIVE.toDouble()
    private const val DOOR_ALONG_MIN = DungeonFrame.DOOR_ALONG_MIN.toDouble()
    private const val DOOR_ALONG_END = (DungeonFrame.DOOR_ALONG_MAX + 1).toDouble()

    // Dungeon culling's opening model over live links (Links + broken walls). Render thread only (reused scratch).
    class Solver : PortalBfs() {
        // per-solve inputs read by edge()/clip() (set by relevantAt before traverse)
        private var links: LinkSource = LinkSource { Link.UNKNOWN }
        private var broken: BooleanArray? = null
        private var useFrustum = true
        private var cullClosedDoors = true
        private var trackBrokenWalls = true
        private var pcx = 0.0; private var pcy = 0.0; private var pcz = 0.0
        private var fx = 0.0; private var fy = 0.0; private var fz = 0.0
        private var rxv = 0.0; private var rzv = 0.0
        private var ux = 0.0; private var uy = 0.0; private var uz = 0.0
        private var tanX = 0.0; private var tanY = 0.0
        private var margin = 0.0; private var joinTop = 0.0
        private var lastIsJoin = false
        private var lastIsBroken = false
        private var lastLink = Link.GAP
        // non-null = exact path (relevantAtView): project through this matrix instead of the yaw/pitch/FOV basis
        private var view: ViewMatrix? = null

        // Topology of the camera's position (tiles the camera stands in and their joined rooms), recomputed only when the
        // camera's tile span or the links change (topologyKey), not per solve.
        private var topoSpanX = Int.MIN_VALUE
        private var topoSpanZ = Int.MIN_VALUE
        private var topoKey = Long.MIN_VALUE
        private var topoTunables = -1
        private var topoCamera = 0L
        private var topoStart = 0L
        private var topoTooBig = false
        @JvmField var topologySolves = 0L
        @JvmField var topologyReuses = 0L

        // topologyKey: caller's version of `links` (bumped whenever a link read changes); Long.MIN_VALUE = never reuse.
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
            topologyKey: Long = Long.MIN_VALUE,
            links: LinkSource,
        ): Long {
            if (!topology(cx, cy, cz, topologyKey, links)) return 0L
            setInputs(cx, cy, cz, useFrustum, cullClosedDoors, trackBrokenWalls, broken, links)
            view = null

            // camera basis (MC yaw: 0=+Z, 90=-X; pitch +down)
            val yr = Math.toRadians(yawDeg.toDouble())
            val pr = Math.toRadians(pitchDeg.toDouble())
            fx = -sin(yr) * cos(pr)
            fy = -sin(pr)
            fz = cos(yr) * cos(pr)
            rxv = -cos(yr)
            rzv = -sin(yr)
            ux = -rzv * fy
            uy = rzv * fx - rxv * fz
            uz = rxv * fy

            val clampedFov = min(CullTunables.fovMax, max(CullTunables.fovMin, fovDeg.toDouble()) + CullTunables.angleMarginDeg)
            tanY = tan(Math.toRadians(clampedFov * 0.5))
            tanX = tanY * max(CullTunables.aspectFloor, aspect.toDouble())
            margin = CullTunables.margin
            joinTop = CullTunables.joinTopY
            return traverse(topoCamera, topoStart, CullTunables.maxSteps)
        }

        // Exact path: doorway boxes projected through the frame's rendered view (CullView), no FOV clamp / extra angle /
        // aspect floor / near-plane guess (a corner with clip w <= 0 is behind) and no padding: the caller re-solves on any
        // change of camera position or matrix. No doorway-hop limit (DungeonPvs bounds reach by geometry).
        fun relevantAtView(
            view: ViewMatrix,
            useFrustum: Boolean,
            cullClosedDoors: Boolean,
            trackBrokenWalls: Boolean,
            broken: BooleanArray?,
            topologyKey: Long = Long.MIN_VALUE,
            links: LinkSource,
        ): Long {
            val cx = view.camX; val cy = view.camY; val cz = view.camZ
            if (!topology(cx, cy, cz, topologyKey, links)) return 0L
            setInputs(cx, cy, cz, useFrustum, cullClosedDoors, trackBrokenWalls, broken, links)
            this.view = view
            margin = 0.0
            joinTop = CullTunables.joinTopY
            return traverse(topoCamera, topoStart, Int.MAX_VALUE)
        }

        // Tiles open links connect to the camera's room within maxSteps doorway hops, whatever the view: every opening passes.
        // Superset of relevantAt / relevantAtView at the same position, links and maxSteps (their clips only narrow).
        fun connectedAt(
            cx: Double,
            cy: Double,
            cz: Double,
            cullClosedDoors: Boolean,
            trackBrokenWalls: Boolean,
            broken: BooleanArray?,
            topologyKey: Long = Long.MIN_VALUE,
            maxSteps: Int,
            links: LinkSource,
        ): Long {
            if (!topology(cx, cy, cz, topologyKey, links)) return 0L
            setInputs(cx, cy, cz, false, cullClosedDoors, trackBrokenWalls, broken, links)
            view = null
            return traverse(topoCamera, topoStart, maxSteps)
        }

        // drops the last solve's link source (it holds the world)
        fun release() {
            links = LinkSource { Link.UNKNOWN }
            broken = null
            view = null
            topoKey = Long.MIN_VALUE
        }

        // tiles kept unconditionally by the last solve (camera's room(s)); 0 when the last solve kept everything
        val lastStartMask: Long get() = topoStart

        private fun setInputs(cx: Double, cy: Double, cz: Double, useFrustum: Boolean, cullClosedDoors: Boolean, trackBrokenWalls: Boolean,
                              broken: BooleanArray?, links: LinkSource) {
            this.links = links
            this.broken = broken
            this.useFrustum = useFrustum
            this.cullClosedDoors = cullClosedDoors
            this.trackBrokenWalls = trackBrokenWalls
            pcx = cx; pcy = cy; pcz = cz
        }

        // false = keep everything (above the roof, outside the grid, oversized joined room, no start tiles)
        private fun topology(cx: Double, cy: Double, cz: Double, topologyKey: Long, links: LinkSource): Boolean {
            if (cy > CullTunables.roofY) return false
            val sx = TileRule.span(Math.floor(cx).toInt())
            val sz = TileRule.span(Math.floor(cz).toInt())
            if (sx < 0 || sz < 0) return false

            if (topologyKey == Long.MIN_VALUE || topologyKey != topoKey || sx != topoSpanX || sz != topoSpanZ || CullTunables.version != topoTunables) {
                topologySolves++
                var cameraMask = 0L
                var startMask = 0L
                var tooBig = false
                val n = DungeonFrame.TILES
                outer@ for (tz in sz / n..sz % n) {
                    for (tx in sx / n..sx % n) {
                        val joinRoom = TileRule.room(tx, tz) { links.link(it) == Link.JOIN }
                        if (java.lang.Long.bitCount(joinRoom) > CullTunables.maxRoom) { tooBig = true; break@outer }
                        cameraMask = cameraMask or TileRule.bit(tx, tz)
                        startMask = startMask or TileRule.room(tx, tz) { links.link(it).joins }
                    }
                }
                topoKey = topologyKey; topoSpanX = sx; topoSpanZ = sz; topoTunables = CullTunables.version
                topoCamera = cameraMask; topoStart = startMask; topoTooBig = tooBig
            } else {
                topologyReuses++
            }
            return !(topoTooBig || topoStart == 0L)
        }

        override fun edge(t: Int, n: Int, d: Int, slot: Int): Int {
            val lk = links.link(slot)
            lastLink = lk
            val isJoin = lk == Link.JOIN
            val b = broken
            val isBroken = !isJoin && trackBrokenWalls && b != null && slot < b.size && b[slot]
            lastIsJoin = isJoin
            lastIsBroken = isBroken
            if (isJoin) return EDGE_SAME_ROOM
            if (lk == Link.GAP && !isBroken) return EDGE_BLOCKED
            if (lk == Link.CLOSED_DOOR && cullClosedDoors && !isBroken) return EDGE_BLOCKED
            return EDGE_OPENING
        }

        override fun clip(t: Int, n: Int, d: Int, slot: Int, c0: Float, c1: Float, c2: Float, c3: Float, out: FloatArray): Boolean {
            if (!useFrustum || lastLink == Link.UNKNOWN) {
                out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3
                return true
            }
            val tx = t % DungeonFrame.TILES; val tz = t / DungeonFrame.TILES
            val nx = n % DungeonFrame.TILES; val nz = n / DungeonFrame.TILES
            val acrossX = d < 2
            val gap = (DungeonFrame.ORIGIN + DungeonFrame.PITCH * (if (acrossX) min(tx, nx) else min(tz, nz)) + DungeonFrame.TILE_SIZE).toDouble()
            val a0 = DungeonFrame.tileMin(if (acrossX) tz else tx).toDouble()
            val y0: Double; val y1: Double; val s0: Double; val s1: Double
            if (lastIsJoin || lastIsBroken) {
                y0 = 0.0; y1 = joinTop
                s0 = a0 - margin; s1 = a0 + DungeonFrame.TILE_SIZE + margin
            } else {
                y0 = DOOR_Y_MIN - margin; y1 = DOOR_Y_TOP + margin
                s0 = a0 + DOOR_ALONG_MIN - margin; s1 = a0 + DOOR_ALONG_END + margin
            }
            val v = view
            if (v != null) {
                return if (acrossX) projectBoxView(v, gap - 1.0 - margin, y0, s0, gap + 2.0 + margin, y1, s1, c0, c1, c2, c3, out)
                else projectBoxView(v, s0, y0, gap - 1.0 - margin, s1, y1, gap + 2.0 + margin, c0, c1, c2, c3, out)
            }
            return if (acrossX) {
                projectBox(pcx, pcy, pcz, fx, fy, fz, rxv, rzv, ux, uy, uz, tanX, tanY,
                    gap - 1.0 - margin, y0, s0, gap + 2.0 + margin, y1, s1,
                    c0, c1, c2, c3, out)
            } else {
                projectBox(pcx, pcy, pcz, fx, fy, fz, rxv, rzv, ux, uy, uz, tanX, tanY,
                    s0, y0, gap - 1.0 - margin, s1, y1, gap + 2.0 + margin,
                    c0, c1, c2, c3, out)
            }
        }

        // NDC bounding rect of the box's 8 corners through the view matrix, clipped to c0..c3. A corner with w <= 0 lies
        // behind the eye: the box's screen extent is unbounded there, so the whole incoming rect passes (conservative).
        private fun projectBoxView(
            v: ViewMatrix,
            x0: Double, y0: Double, z0: Double,
            x1: Double, y1: Double, z1: Double,
            c0: Float, c1: Float, c2: Float, c3: Float,
            out: FloatArray,
        ): Boolean {
            var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE
            var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
            for (k in 0 until 8) {
                val dx = (if ((k and 1) == 0) x0 else x1) - v.camX
                val dy = (if ((k and 2) == 0) y0 else y1) - v.camY
                val dz = (if ((k and 4) == 0) z0 else z1) - v.camZ
                val w = v.wx * dx + v.wy * dy + v.wz * dz + v.ww
                if (w <= 0.0) {
                    out[0] = c0; out[1] = c1; out[2] = c2; out[3] = c3
                    return true
                }
                val sx = (v.xx * dx + v.xy * dy + v.xz * dz + v.xw) / w
                val sy = (v.yx * dx + v.yy * dy + v.yz * dz + v.yw) / w
                if (sx < minX) minX = sx
                if (sx > maxX) maxX = sx
                if (sy < minY) minY = sy
                if (sy > maxY) maxY = sy
            }
            // float rect, rounded outwards so the narrowing never loses a sliver to float rounding
            val nx0 = max(Math.nextDown(minX.toFloat()), c0)
            val ny0 = max(Math.nextDown(minY.toFloat()), c1)
            val nx1 = min(Math.nextUp(maxX.toFloat()), c2)
            val ny1 = min(Math.nextUp(maxY.toFloat()), c3)
            if (nx0 <= nx1 && ny0 <= ny1) {
                out[0] = nx0; out[1] = ny0; out[2] = nx1; out[3] = ny1
                return true
            }
            return false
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
                if (depth <= CullTunables.depthEpsilon) {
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
