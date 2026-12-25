package adm.features.performance

import adm.line.Core
import adm.line.Rooms
import adm.line.Run
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * Ground-up, zero-allocation dungeon portal-frustum visibility engine for MC 26.3.
 *
 * Hypixel dungeons occupy a fixed 6x6 tile grid (origin -200, pitch 32, 31-block rooms with
 * 1-block gaps). We read live chunk columns along each of the 60 inter-tile boundaries to build
 * the room/door graph, then run a 3D portal-frustum BFS clipped through 3x4 doorway boxes.
 *
 * Output:
 *  - 36-bit `visibleTiles` bitmask (O(1) point checks for entities, block entities, particles)
 *  - 13x13 chunk column keep-mask (O(1) section filtering for SectionOcclusionGraph)
 *  - Dungeon Y-bounds section filter (0..159 -> sections 0..9, active in both clear and boss)
 */
object DungeonCull {
    private const val ORIGIN = -200
    private const val PITCH = 32
    private const val TILE_SIZE = 31
    private const val TILES = 6
    private const val TILE_COUNT = TILES * TILES // 36
    private const val E_COUNT = (TILES - 1) * TILES // 30
    private const val SLOT_COUNT = E_COUNT * 2 // 60

    private const val CHUNK_MIN = -13
    private const val CHUNK_SPAN = 13 // -13..-1
    private const val ROOF_Y = 105.0
    private const val MAX_STEPS = 5
    private const val MARGIN = 1.5
    private const val ANGLE_MARGIN_DEG = 15.0
    private const val DOOR_Y_MIN = 69.0
    private const val DOOR_Y_MAX = 73.0
    private const val MAX_ROOM_TILES = 8

    // Dungeon blocks live strictly in Y 0..145 (sections 0..9); culling outside strips empty void/sky sections.
    private const val MIN_SEC_Y = 0
    private const val MAX_SEC_Y = 9

    // Inter-tile link states
    private const val LINK_UNKNOWN = 0
    private const val LINK_GAP = 1
    private const val LINK_CLOSED_DOOR = 2
    private const val LINK_OPEN_DOOR = 3
    private const val LINK_JOIN = 4

    // Gap columns beside the 3-wide doorway (in same chunk as middle col 15)
    private val BESIDE = intArrayOf(8, 9, 10, 20, 21, 22, 23)
    private val DX = intArrayOf(1, -1, 0, 0)
    private val DZ = intArrayOf(0, 0, 1, -1)

    // Reused BFS scratch arrays (render thread only, zero allocations)
    private val rx0 = FloatArray(TILE_COUNT)
    private val ry0 = FloatArray(TILE_COUNT)
    private val rx1 = FloatArray(TILE_COUNT)
    private val ry1 = FloatArray(TILE_COUNT)
    private val steps = IntArray(TILE_COUNT)
    private val queue = IntArray(64)
    private val roomStack = IntArray(TILE_COUNT)
    private val projOut = FloatArray(4)

    // Link cache (60 edges between adjacent tiles)
    private val linkState = IntArray(SLOT_COUNT)
    private val linkStampMs = LongArray(SLOT_COUNT)
    private val brokenWall = BooleanArray(SLOT_COUNT)
    private var cacheLevel: ClientLevel? = null
    private var graphVersion = 1L

    // Active chunk mask (double-buffered boolean arrays to avoid allocations)
    private val chunkKeep = BooleanArray(CHUNK_SPAN * CHUNK_SPAN)
    private val probePos = BlockPos.MutableBlockPos()

    // Published frame state (read by chunk/entity/block-entity/particle hooks)
    @JvmField @Volatile var inDungeonClear = false
    @JvmField @Volatile var inDungeonAny = false
    @JvmField @Volatile var visibleTiles = 0L
    @JvmField @Volatile var chunkMaskActive = false
    @JvmField @Volatile var vanillaDirty = false

    // Camera memoization to skip BFS when camera barely moved
    private var lastLevel: ClientLevel? = null
    private var lastBx = Int.MIN_VALUE
    private var lastBy = Int.MIN_VALUE
    private var lastBz = Int.MIN_VALUE
    private var lastYaw = Float.NaN
    private var lastPitch = Float.NaN
    private var lastFov = Float.NaN
    private var lastGraphVersion = -1L

    // Cached per-frame player/camera references
    private var framePlayer: Entity? = null
    private var frameCamEntity: Entity? = null

    // Live culling telemetry counters (read by PerfMonitor)
    @JvmField var frameSecOffered = 0
    @JvmField var frameSecCulled = 0
    @JvmField var frameEntCulled = 0
    @JvmField var frameBeCulled = 0
    @JvmField var framePartCulled = 0
    @Volatile var lastSecOffered = 0; private set
    @Volatile var lastSecCulled = 0; private set
    @Volatile var lastEntCulled = 0; private set
    @Volatile var lastBeCulled = 0; private set
    @Volatile var lastPartCulled = 0; private set

    private fun tileMin(t: Int): Int = ORIGIN + t * PITCH

    private fun slotIndex(axisE: Boolean, tx: Int, tz: Int): Int = if (axisE) {
        if (tx in 0 until TILES - 1 && tz in 0 until TILES) tz * (TILES - 1) + tx else -1
    } else {
        if (tx in 0 until TILES && tz in 0 until TILES - 1) E_COUNT + tz * TILES + tx else -1
    }

    private fun slotBetween(tx: Int, tz: Int, dx: Int, dz: Int): Int = when {
        dx > 0 -> slotIndex(true, tx, tz)
        dx < 0 -> slotIndex(true, tx - 1, tz)
        dz > 0 -> slotIndex(false, tx, tz)
        else -> slotIndex(false, tx, tz - 1)
    }

    @JvmStatic
    fun reset() {
        cacheLevel = null
        lastLevel = null
        lastGraphVersion = -1L
        linkState.fill(LINK_UNKNOWN)
        linkStampMs.fill(0L)
        brokenWall.fill(false)
        clearActive()
    }

    private fun clearActive() {
        val was = chunkMaskActive
        inDungeonClear = false
        inDungeonAny = false
        visibleTiles = 0L
        chunkMaskActive = false
        if (was) vanillaDirty = true
    }

    @JvmStatic
    fun onBlockChanged(x: Int, y: Int, z: Int, oldSolid: Boolean, newSolid: Boolean) {
        if (!inDungeonClear) return
        if (x !in -201..-9 || z !in -201..-9) return
        val ox = Math.floorMod(x - ORIGIN, PITCH)
        val oz = Math.floorMod(z - ORIGIN, PITCH)

        if (ox == 30 || ox == 31 || ox == 0) {
            val tx = Math.floorDiv(x - ORIGIN - 15, PITCH)
            val tz = Math.floorDiv(z - ORIGIN, PITCH)
            val slot = slotIndex(true, tx, tz)
            if (slot >= 0) {
                if (oz in 14..16 && y in 69..72) {
                    linkStampMs[slot] = 0L
                    graphVersion++
                } else if (oldSolid && !newSolid) {
                    brokenWall[slot] = true
                    graphVersion++
                }
            }
        }
        if (oz == 30 || oz == 31 || oz == 0) {
            val tx = Math.floorDiv(x - ORIGIN, PITCH)
            val tz = Math.floorDiv(z - ORIGIN - 15, PITCH)
            val slot = slotIndex(false, tx, tz)
            if (slot >= 0) {
                if (ox in 14..16 && y in 69..72) {
                    linkStampMs[slot] = 0L
                    graphVersion++
                } else if (oldSolid && !newSolid) {
                    brokenWall[slot] = true
                    graphVersion++
                }
            }
        }
    }

    @JvmStatic
    fun updateFromCamera(level: ClientLevel?, camera: Camera?) {
        // Rotate telemetry counters once per frame
        if (frameSecOffered > 0) {
            lastSecOffered = frameSecOffered
            lastSecCulled = frameSecCulled
            frameSecOffered = 0
            frameSecCulled = 0
        }
        lastEntCulled = frameEntCulled; frameEntCulled = 0
        lastBeCulled = frameBeCulled; frameBeCulled = 0
        lastPartCulled = framePartCulled; framePartCulled = 0

        val mc = Minecraft.getInstance()
        framePlayer = mc.player
        frameCamEntity = mc.cameraEntity

        if (!Performance.dungeonCullingOn() || level == null || camera == null) {
            clearActive()
            return
        }

        val dungeonNow = Rooms.on || Core.inDungeon
        if (!dungeonNow) {
            clearActive()
            return
        }
        inDungeonAny = true

        val pos = camera.position()
        val inBoss = Run.reached("boss") || (pos.x >= 0.0 && pos.z >= 0.0)
        if (inBoss || pos.y > ROOF_Y || pos.x < -202.0 || pos.x > -8.0 || pos.z < -202.0 || pos.z > -8.0) {
            val was = chunkMaskActive
            inDungeonClear = false
            visibleTiles = 0L
            chunkMaskActive = false
            if (was) vanillaDirty = true
            return
        }
        inDungeonClear = true

        val bx = floor(pos.x).toInt()
        val by = floor(pos.y).toInt()
        val bz = floor(pos.z).toInt()
        val yaw = camera.yRot()
        val pitch = camera.xRot()
        val fov = mc.options.fov().get().toFloat()

        if (level === lastLevel &&
            bx == lastBx && by == lastBy && bz == lastBz &&
            abs(yaw - lastYaw) < 0.25f && abs(pitch - lastPitch) < 0.25f && abs(fov - lastFov) < 0.5f &&
            graphVersion == lastGraphVersion
        ) {
            return
        }

        lastLevel = level
        lastBx = bx; lastBy = by; lastBz = bz
        lastYaw = yaw; lastPitch = pitch; lastFov = fov
        lastGraphVersion = graphVersion

        if (cacheLevel !== level) {
            cacheLevel = level
            linkState.fill(LINK_UNKNOWN)
            linkStampMs.fill(0L)
            brokenWall.fill(false)
        }

        val w = mc.window
        val aspect = if (w.height > 0) w.width.toFloat() / w.height.toFloat() else 16f / 9f
        val nowMs = System.nanoTime() / 1_000_000L
        val tiles = solveVisibleTiles(level, pos.x, pos.y, pos.z, yaw, pitch, fov, aspect, nowMs)

        if (tiles == 0L) {
            val was = chunkMaskActive
            visibleTiles = 0L
            chunkMaskActive = false
            if (was) vanillaDirty = true
        } else if (tiles != visibleTiles || !chunkMaskActive) {
            visibleTiles = tiles
            rebuildChunkMask(tiles)
            chunkMaskActive = true
            vanillaDirty = true
        }
    }

    private fun rebuildChunkMask(tiles: Long) {
        chunkKeep.fill(false)
        for (t in 0 until TILE_COUNT) {
            if ((tiles and (1L shl t)) == 0L) continue
            val tx = t % TILES
            val tz = t / TILES
            val cx0 = Math.floorDiv(tileMin(tx) - 1, 16)
            val cx1 = Math.floorDiv(tileMin(tx) + TILE_SIZE, 16)
            val cz0 = Math.floorDiv(tileMin(tz) - 1, 16)
            val cz1 = Math.floorDiv(tileMin(tz) + TILE_SIZE, 16)
            for (cz in cz0..cz1) {
                val iz = cz - CHUNK_MIN
                if (iz !in 0 until CHUNK_SPAN) continue
                val row = iz * CHUNK_SPAN
                for (cx in cx0..cx1) {
                    val ix = cx - CHUNK_MIN
                    if (ix in 0 until CHUNK_SPAN) chunkKeep[row + ix] = true
                }
            }
        }
    }

    // --- Fast O(1) culling queries (zero alloc) ---

    @JvmStatic
    fun cullsSection(secX: Int, secY: Int, secZ: Int): Boolean {
        if (!inDungeonAny) return false
        frameSecOffered++
        if (secY < MIN_SEC_Y || secY > MAX_SEC_Y) {
            frameSecCulled++
            return true
        }
        if (!chunkMaskActive) return false
        val ix = secX - CHUNK_MIN
        val iz = secZ - CHUNK_MIN
        val keep = ix in 0 until CHUNK_SPAN && iz in 0 until CHUNK_SPAN && chunkKeep[iz * CHUNK_SPAN + ix]
        if (!keep) frameSecCulled++
        return !keep
    }

    @JvmStatic
    fun keepsBlock(bx: Int, bz: Int): Boolean {
        val m = visibleTiles
        if (m == 0L) return true
        val t0x = max(0, Math.floorDiv(bx - ORIGIN, PITCH))
        val t1x = min(TILES - 1, Math.floorDiv(bx - ORIGIN + 1, PITCH))
        val t0z = max(0, Math.floorDiv(bz - ORIGIN, PITCH))
        val t1z = min(TILES - 1, Math.floorDiv(bz - ORIGIN + 1, PITCH))
        if (t0x > t1x || t0z > t1z) return true
        for (tz in t0z..t1z) {
            val row = tz * TILES
            for (tx in t0x..t1x) {
                if ((m and (1L shl (row + tx))) != 0L) return true
            }
        }
        return false
    }

    @JvmStatic
    fun cullsBlockEntity(be: BlockEntity): Boolean {
        if (!inDungeonClear || visibleTiles == 0L) return false
        val pos = be.blockPos
        if (keepsBlock(pos.x, pos.z)) return false
        frameBeCulled++
        return true
    }

    @JvmStatic
    fun cullsEntity(e: Entity): Boolean {
        if (!inDungeonClear || visibleTiles == 0L) return false
        if (e === framePlayer || e === frameCamEntity) return false
        if (keepsBlock(e.blockX, e.blockZ)) return false
        // Always keep teammates / highlighted entities so ESP / nametags / glowing never break.
        if (e.isCurrentlyGlowing || e is Player) return false
        frameEntCulled++
        return true
    }

    @JvmStatic
    fun cullsParticle(x: Double, y: Double, z: Double): Boolean {
        if (!inDungeonClear || visibleTiles == 0L) return false
        if (keepsBlock(floor(x).toInt(), floor(z).toInt())) return false
        framePartCulled++
        return true
    }

    // --- Link reader (cached per edge with staggered TTL) ---

    private fun getLink(level: ClientLevel, slot: Int, nowMs: Long): Int {
        val cur = linkState[slot]
        val stamp = linkStampMs[slot]
        if (stamp != 0L) {
            val ttl = when (cur) {
                LINK_JOIN -> Long.MAX_VALUE // rooms never split
                LINK_OPEN_DOOR -> 10_000L
                LINK_GAP -> 1_500L
                LINK_CLOSED_DOOR -> 350L
                else -> 120L
            }
            if (ttl == Long.MAX_VALUE || nowMs - stamp < ttl) return cur
        }
        val computed = computeLink(level, slot)
        linkState[slot] = computed
        linkStampMs[slot] = nowMs + (slot % 8) * 16L
        return computed
    }

    private fun computeLink(level: ClientLevel, slot: Int): Int {
        val axisE = slot < E_COUNT
        val tx = if (axisE) slot % (TILES - 1) else (slot - E_COUNT) % TILES
        val tz = if (axisE) slot / (TILES - 1) else (slot - E_COUNT) / TILES

        val midX = if (axisE) tileMin(tx) + TILE_SIZE else tileMin(tx) + 15
        val midZ = if (axisE) tileMin(tz) + 15 else tileMin(tz) + TILE_SIZE
        val midEmpty = isColumnEmpty(level, midX, midZ) ?: return LINK_UNKNOWN

        var solidBeside = 0
        for (i in BESIDE.indices) {
            val along = BESIDE[i]
            val bx = if (axisE) tileMin(tx) + TILE_SIZE else tileMin(tx) + along
            val bz = if (axisE) tileMin(tz) + along else tileMin(tz) + TILE_SIZE
            if (isColumnEmpty(level, bx, bz) == false) solidBeside++
        }
        if (solidBeside * 2 > BESIDE.size) return LINK_JOIN
        if (midEmpty) return LINK_GAP
        return if (isDoorSealed(level, axisE, tx, tz)) LINK_CLOSED_DOOR else LINK_OPEN_DOOR
    }

    private fun isColumnEmpty(level: ClientLevel, x: Int, z: Int): Boolean? {
        val chunk = level.chunkSource.getChunk(x shr 4, z shr 4, ChunkStatus.FULL, false) ?: return null
        val lx = x and 15
        val lz = z and 15
        val sections = chunk.sections
        // Dungeon blocks live in sections 0..9 (Y 0..159)
        val minIdx = max(0, chunk.getSectionIndexFromSectionY(0))
        val maxIdx = min(sections.size - 1, chunk.getSectionIndexFromSectionY(9))
        for (si in minIdx..maxIdx) {
            val sec = sections[si]
            if (sec.hasOnlyAir()) continue
            for (ly in 0 until 16) {
                if (!sec.getBlockState(lx, ly, lz).isAir) return false
            }
        }
        return true
    }

    private fun isDoorSealed(level: ClientLevel, axisE: Boolean, tx: Int, tz: Int): Boolean {
        val gapCoord = (if (axisE) tileMin(tx) else tileMin(tz)) + TILE_SIZE
        val baseAlong = (if (axisE) tileMin(tz) else tileMin(tx)) + 14
        for (da in 0 until 3) {
            val along = baseAlong + da
            for (y in 69..72) {
                if (axisE) probePos.set(gapCoord, y, along) else probePos.set(along, y, gapCoord)
                val state = level.getBlockState(probePos)
                if (!state.canOcclude()) return false
            }
        }
        return true
    }

    // --- 3D Portal-Frustum BFS (pure math, zero allocations) ---

    private fun floodRoom(level: ClientLevel, tx: Int, tz: Int, includeUnknown: Boolean, nowMs: Long): Long {
        var set = 1L shl (tz * TILES + tx)
        var top = 0
        roomStack[top++] = tz * TILES + tx
        while (top > 0) {
            val t = roomStack[--top]
            val x = t % TILES
            val z = t / TILES
            for (d in 0 until 4) {
                val nx = x + DX[d]
                val nz = z + DZ[d]
                if (nx !in 0 until TILES || nz !in 0 until TILES) continue
                val slot = slotBetween(x, z, DX[d], DZ[d])
                if (slot < 0) continue
                val lk = getLink(level, slot, nowMs)
                val joined = lk == LINK_JOIN || (includeUnknown && lk == LINK_UNKNOWN)
                if (!joined) continue
                val b = 1L shl (nz * TILES + nx)
                if ((set and b) == 0L) {
                    set = set or b
                    roomStack[top++] = nz * TILES + nx
                }
            }
        }
        return set
    }

    private fun solveVisibleTiles(
        level: ClientLevel,
        cx: Double,
        cy: Double,
        cz: Double,
        yawDeg: Float,
        pitchDeg: Float,
        fovDeg: Float,
        aspect: Float,
        nowMs: Long,
    ): Long {
        val bx = floor(cx).toInt()
        val bz = floor(cz).toInt()
        val t0x = max(0, Math.floorDiv(bx - ORIGIN, PITCH))
        val t1x = min(TILES - 1, Math.floorDiv(bx - ORIGIN + 1, PITCH))
        val t0z = max(0, Math.floorDiv(bz - ORIGIN, PITCH))
        val t1z = min(TILES - 1, Math.floorDiv(bz - ORIGIN + 1, PITCH))
        if (t0x > t1x || t0z > t1z) return 0L

        var cameraMask = 0L
        var startMask = 0L
        for (tz in t0z..t1z) {
            for (tx in t0x..t1x) {
                val joined = floodRoom(level, tx, tz, false, nowMs)
                if (java.lang.Long.bitCount(joined) > MAX_ROOM_TILES) return 0L
                cameraMask = cameraMask or (1L shl (tz * TILES + tx))
                startMask = startMask or floodRoom(level, tx, tz, true, nowMs)
            }
        }
        if (startMask == 0L) return 0L

        var head = 0
        var tail = 0
        var reachedMask = startMask
        var inQueueMask = cameraMask
        for (t in 0 until TILE_COUNT) {
            val bit = 1L shl t
            if ((cameraMask and bit) != 0L) {
                rx0[t] = -1f; ry0[t] = -1f; rx1[t] = 1f; ry1[t] = 1f
                steps[t] = 0
                queue[tail++ and 63] = t
            } else if ((startMask and bit) != 0L) {
                rx0[t] = 1f; ry0[t] = 1f; rx1[t] = -1f; ry1[t] = -1f
                steps[t] = Int.MAX_VALUE
            }
        }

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
            val t = queue[head++ and 63]
            inQueueMask = inQueueMask and (1L shl t).inv()
            val tx = t % TILES
            val tz = t / TILES
            val c0 = rx0[t]; val c1 = ry0[t]; val c2 = rx1[t]; val c3 = ry1[t]
            val curSteps = steps[t]

            for (d in 0 until 4) {
                val nx = tx + DX[d]
                val nz = tz + DZ[d]
                if (nx !in 0 until TILES || nz !in 0 until TILES) continue
                val slot = slotBetween(tx, tz, DX[d], DZ[d])
                if (slot < 0) continue

                val lk = getLink(level, slot, nowMs)
                val isJoin = lk == LINK_JOIN
                val isBroken = !isJoin && brokenWall[slot]
                if (!isJoin) {
                    if (curSteps >= MAX_STEPS) continue
                    if (lk == LINK_GAP && !isBroken) continue
                    if (lk == LINK_CLOSED_DOOR && !isBroken) continue
                }

                var nx0 = c0; var ny0 = c1; var nx1 = c2; var ny1 = c3
                if (lk != LINK_UNKNOWN) {
                    val acrossX = d < 2
                    val gap = (ORIGIN + PITCH * (if (acrossX) min(tx, nx) else min(tz, nz)) + TILE_SIZE).toDouble()
                    val a0 = tileMin(if (acrossX) tz else tx).toDouble()
                    val y0: Double; val y1: Double; val s0: Double; val s1: Double
                    if (isJoin || isBroken) {
                        y0 = 0.0; y1 = 140.0
                        s0 = a0 - MARGIN; s1 = a0 + TILE_SIZE + MARGIN
                    } else {
                        y0 = DOOR_Y_MIN - MARGIN; y1 = DOOR_Y_MAX + MARGIN
                        s0 = a0 + 14.0 - MARGIN; s1 = a0 + 17.0 + MARGIN
                    }
                    val ok = if (acrossX) {
                        projectBox(cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, tanX, tanY,
                            gap - 1.0 - MARGIN, y0, s0, gap + 2.0 + MARGIN, y1, s1, c0, c1, c2, c3)
                    } else {
                        projectBox(cx, cy, cz, fx, fy, fz, rx, rz, ux, uy, uz, tanX, tanY,
                            s0, y0, gap - 1.0 - MARGIN, s1, y1, gap + 2.0 + MARGIN, c0, c1, c2, c3)
                    }
                    if (!ok) continue
                    nx0 = projOut[0]; ny0 = projOut[1]; nx1 = projOut[2]; ny1 = projOut[3]
                }

                val nt = nz * TILES + nx
                val nBit = 1L shl nt
                val nextSteps = if (isJoin) curSteps else curSteps + 1
                val firstVisit = (reachedMask and nBit) == 0L
                val expanded = if (firstVisit) {
                    rx0[nt] = nx0; ry0[nt] = ny0; rx1[nt] = nx1; ry1[nt] = ny1
                    steps[nt] = nextSteps
                    reachedMask = reachedMask or nBit
                    true
                } else {
                    var grew = false
                    if (nx0 < rx0[nt] - 1e-3f) { rx0[nt] = nx0; grew = true }
                    if (ny0 < ry0[nt] - 1e-3f) { ry0[nt] = ny0; grew = true }
                    if (nx1 > rx1[nt] + 1e-3f) { rx1[nt] = nx1; grew = true }
                    if (ny1 > ry1[nt] + 1e-3f) { ry1[nt] = ny1; grew = true }
                    if (nextSteps < steps[nt]) { steps[nt] = nextSteps; grew = true }
                    grew
                }
                if (expanded && (inQueueMask and nBit) == 0L) {
                    inQueueMask = inQueueMask or nBit
                    queue[tail++ and 63] = nt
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
        clip0: Float, clip1: Float, clip2: Float, clip3: Float,
    ): Boolean {
        if (cx in x0..x1 && cy in y0..y1 && cz in z0..z1) {
            projOut[0] = clip0; projOut[1] = clip1; projOut[2] = clip2; projOut[3] = clip3
            return true
        }
        var minX = Float.POSITIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var anyFront = false
        var anyBehind = false

        for (i in 0 until 8) {
            val px = (if ((i and 1) == 0) x0 else x1) - cx
            val py = (if ((i and 2) == 0) y0 else y1) - cy
            val pz = (if ((i and 4) == 0) z0 else z1) - cz
            val vz = px * fx + py * fy + pz * fz
            if (vz <= 0.15) {
                anyBehind = true
                continue
            }
            anyFront = true
            val vx = px * rx + pz * rz
            val vy = px * ux + py * uy + pz * uz
            val ndcX = (vx / (vz * tanX)).toFloat()
            val ndcY = (vy / (vz * tanY)).toFloat()
            if (ndcX < minX) minX = ndcX
            if (ndcY < minY) minY = ndcY
            if (ndcX > maxX) maxX = ndcX
            if (ndcY > maxY) maxY = ndcY
        }
        if (!anyFront) return false
        if (anyBehind) {
            // Box straddles near plane -> conservatively keep parent clip rect
            projOut[0] = clip0; projOut[1] = clip1; projOut[2] = clip2; projOut[3] = clip3
            return true
        }
        val o0 = max(clip0, minX)
        val o1 = max(clip1, minY)
        val o2 = min(clip2, maxX)
        val o3 = min(clip3, maxY)
        if (o0 >= o2 || o1 >= o3) return false
        projOut[0] = o0; projOut[1] = o1; projOut[2] = o2; projOut[3] = o3
        return true
    }
}
