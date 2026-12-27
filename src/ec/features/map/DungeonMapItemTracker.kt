package adm.ec.features.map

import adm.ec.AdmMod.mc
import adm.ec.events.LevelEvent
import adm.ec.events.core.on
import adm.ec.events.core.onReceive
import adm.ec.skyblock.DungeonListener
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomType
import adm.line.Core
import adm.line.Dungeon
import adm.line.DungeonParty
import net.minecraft.core.component.DataComponents
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket
import net.minecraft.world.level.saveddata.maps.MapDecoration
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes
import net.minecraft.world.level.saveddata.maps.MapItemSavedData
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.hypot

/**
 * Reads Hypixel's hotbar slot 8 dungeon map item (`MapItemSavedData.colors` & decorations) to track:
 * - Which grid cells are visible on the map (`onMap`) and explored (`explored`)
 * - Room checkmark states (`WHITE`, `GREEN`, `FAILED`, `UNEXPLORED`)
 * - Which doors are visible on the map (`doorOnMap`)
 * - Remote teammate positions/yaws from map decorations when entities are outside client tracking distance
 *
 * Syncs these states onto `DungeonScan.rooms` so `DungeonMap`, `DoorHighlight`,
 * `SecretWaypoints`, and `BrWaypoints2` all share a single legit map visibility source.
 */
object DungeonMapItemTracker {
    data class TrackedTeammate(val name: String, val worldX: Double, val worldZ: Double, val yaw: Float)
    internal data class RawDecoration(val x: Int, val y: Int, val rot: Int, val isSelfFrame: Boolean)

    private const val LIVE_MATCH_RANGE = 28.0
    private const val LAST_MATCH_RANGE = 48.0
    private const val REMOTE_POS_DEADBAND = 0.45
    private const val REMOTE_YAW_DEADBAND = 5.0f
    private const val UNDISCOVERED_GRAY = 85
    private const val UNDISCOVERED_QUESTION_BLACK = 119

    @Volatile var hasMapData: Boolean = false
        private set
    @Volatile var version: Int = 0
        private set
    @Volatile var decorationsVersion: Int = 0
        private set

    // Indexed by cell = i * 6 + j (matching adm.line.Dungeon)
    private val cellOnMap = BooleanArray(36)
    private val cellExplored = BooleanArray(36)
    private val cellCheckmark = Array(36) { MapCheckmark.NONE }
    private val cellColor = IntArray(36)

    // Indexed by edge = (i * 6 + j) * 2 + (1 if east else 0) (matching adm.line.Dungeon.doors)
    private val doorOnMap = BooleanArray(72)
    private val doorColor = IntArray(72)

    private val trackedByName = ConcurrentHashMap<String, TrackedTeammate>()
    private val targetByName = ConcurrentHashMap<String, TrackedTeammate>()
    private val livePositions = ConcurrentHashMap<String, Pair<Double, Double>>()
    private val liveTimestamps = ConcurrentHashMap<String, Long>()
    private val lastKnownPositions = ConcurrentHashMap<String, Pair<Double, Double>>()
    private val mapColorBuffer = ByteArray(128 * 128)
    private var lastSmoothMs = 0L

    private const val LIVE_STALE_MS = 500L

    @Volatile private var trackedMapId: Int? = null
    private var startX = -1
    private var startZ = -1
    private var roomSize = 16
    private var entrancePixelX = -1
    private var entrancePixelZ = -1
    private var calibrated = false
    private var calibratedWithEntrance = false
    private var lastTick = -1
    private var installed = false

    internal val currentStartX: Int get() = startX
    internal val currentStartZ: Int get() = startZ
    internal val currentRoomSize: Int get() = roomSize

    fun install() {
        if (installed) return
        installed = true
        on<LevelEvent.Load> { reset() }
        onReceive<ClientboundMapItemDataPacket> {
            if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@onReceive
            val id = mapId().id
            val marks = decorations().orElse(null)
            val patchObj = colorPatch().orElse(null)
            val patchData = if (patchObj != null && patchObj.width() > 0 && patchObj.height() > 0) {
                val raw = patchObj.mapColors()
                if (raw.size >= patchObj.width() * patchObj.height()) {
                    Triple(patchObj.startX(), patchObj.startY(), Pair(patchObj.width(), patchObj.height()) to raw.copyOf())
                } else null
            } else null
            if (marks == null && patchData == null) return@onReceive
            val rawMarks = marks?.let { extractRawDecorations(it) }
            mc.execute {
                if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return@execute
                var pinned = trackedMapId
                if (pinned == null) {
                    val slot8Id = mc.player?.inventory?.getItem(8)?.get(DataComponents.MAP_ID)?.id
                    if (slot8Id != null && id == slot8Id) {
                        pinned = id
                        trackedMapId = id
                    }
                }
                if (pinned != null && id != pinned) return@execute
                if (patchData != null) {
                    val (sx, sy, dimAndRaw) = patchData
                    val (pw, ph) = dimAndRaw.first
                    val raw = dimAndRaw.second
                    if (pinned == null) {
                        if (!(pw == 128 && ph == 128 && sx == 0 && sy == 0 && (raw[0].toInt() and 0xFF) == 0)) return@execute
                        if (!calibrate(raw)) return@execute
                        calibrated = true
                        trackedMapId = id
                        System.arraycopy(raw, 0, mapColorBuffer, 0, 128 * 128)
                    } else if (pw == 128 && ph == 128 && sx == 0 && sy == 0) {
                        System.arraycopy(raw, 0, mapColorBuffer, 0, 128 * 128)
                    } else {
                        for (dy in 0 until ph) {
                            val dstY = sy + dy
                            if (dstY !in 0 until 128) continue
                            for (dx in 0 until pw) {
                                val dstX = sx + dx
                                if (dstX !in 0 until 128) continue
                                mapColorBuffer[dstY * 128 + dstX] = raw[dy * pw + dx]
                            }
                        }
                    }
                    processPixels(mapColorBuffer)
                }
                if (rawMarks != null && calibrated && trackedMapId == id) applyDecorations(rawMarks)
            }
        }
    }

    fun reset() {
        hasMapData = false
        trackedMapId = null
        calibrated = false
        calibratedWithEntrance = false
        startX = -1
        startZ = -1
        roomSize = 16
        entrancePixelX = -1
        entrancePixelZ = -1
        lastTick = -1
        cellOnMap.fill(false)
        cellExplored.fill(false)
        cellCheckmark.fill(MapCheckmark.NONE)
        cellColor.fill(0)
        doorOnMap.fill(false)
        doorColor.fill(0)
        trackedByName.clear()
        targetByName.clear()
        livePositions.clear()
        liveTimestamps.clear()
        lastKnownPositions.clear()
        mapColorBuffer.fill(0)
        lastSmoothMs = 0L
        version++
        decorationsVersion++
    }

    fun isCellOnMap(cell: Int): Boolean = cell in 0..35 && cellOnMap[cell]
    fun isCellExplored(cell: Int): Boolean = cell in 0..35 && cellExplored[cell]
    fun checkmarkOfCell(cell: Int): MapCheckmark = if (cell in 0..35) cellCheckmark[cell] else MapCheckmark.NONE
    fun isDoorVisible(edge: Int): Boolean = edge in 0..71 && doorOnMap[edge]
    fun doorMapColor(edge: Int): Int = if (edge in 0..71) doorColor[edge] else 0

    internal fun isOpenedRoomColor(col: Int): Boolean =
        col == 30 || col == 82 || col == 63 || col == 18 || col == 74 || col == 66 || col == 62

    internal fun isUnopenedRoomColor(col: Int): Boolean =
        col in 84..87 || col == UNDISCOVERED_QUESTION_BLACK

    private fun pixel(colors: ByteArray, x: Int, z: Int): Int =
        colors[z * 128 + x].toInt() and 0xFF

    fun isRoomOnMap(cells: IntArray): Boolean = cells.any { isCellOnMap(it) }
    fun isRoomExplored(cells: IntArray): Boolean = cells.any { isCellExplored(it) }

    fun roomCheckmark(cells: IntArray): MapCheckmark {
        var best = MapCheckmark.NONE
        for (c in cells) {
            val cm = checkmarkOfCell(c)
            when (cm) {
                MapCheckmark.FAILED -> return MapCheckmark.FAILED
                MapCheckmark.GREEN -> best = MapCheckmark.GREEN
                MapCheckmark.WHITE -> if (best != MapCheckmark.GREEN) best = MapCheckmark.WHITE
                MapCheckmark.UNEXPLORED -> if (best == MapCheckmark.NONE) best = MapCheckmark.UNEXPLORED
                MapCheckmark.NONE -> {}
            }
        }
        return best
    }

    fun recordLiveTeammate(name: String, worldX: Double, worldZ: Double, yaw: Float) {
        val key = name.lowercase()
        val t = TrackedTeammate(name, worldX, worldZ, yaw)
        livePositions[key] = worldX to worldZ
        liveTimestamps[key] = System.currentTimeMillis()
        lastKnownPositions[key] = worldX to worldZ
        targetByName[key] = t
        trackedByName[key] = t
    }

    fun pruneStaleLive(nowMs: Long = System.currentTimeMillis()) {
        val it = liveTimestamps.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (nowMs - e.value > LIVE_STALE_MS) {
                livePositions.remove(e.key)
                it.remove()
            }
        }
    }

    fun smoothTrackedTeammates(nowMs: Long = System.currentTimeMillis()) {
        val dt = if (lastSmoothMs == 0L) 16f else (nowMs - lastSmoothMs).coerceIn(1L, 250L).toFloat()
        lastSmoothMs = nowMs
        val alpha = (1f - kotlin.math.exp(-dt / 160f)).coerceIn(0.05f, 1f)
        for ((key, target) in targetByName) {
            if (livePositions.containsKey(key)) {
                trackedByName[key] = target
                continue
            }
            val cur = trackedByName[key]
            if (cur == null || hypot(target.worldX - cur.worldX, target.worldZ - cur.worldZ) > 36.0) {
                trackedByName[key] = target
                continue
            }
            val nx = cur.worldX + (target.worldX - cur.worldX) * alpha
            val nz = cur.worldZ + (target.worldZ - cur.worldZ) * alpha
            var dyaw = target.yaw - cur.yaw
            while (dyaw > 180f) dyaw -= 360f
            while (dyaw < -180f) dyaw += 360f
            val nyaw = if (kotlin.math.abs(dyaw) < 0.75f) cur.yaw else cur.yaw + dyaw * alpha
            trackedByName[key] = TrackedTeammate(target.name, nx, nz, nyaw)
        }
    }

    fun trackedTeammate(name: String): TrackedTeammate? = trackedByName[name.lowercase()]

    fun updateIfDue(tickCount: Int) {
        if (tickCount == lastTick) return
        lastTick = tickCount
        if (!DungeonUtils.inDungeons) return
        if (tickCount % 4 == 0) DungeonListener.syncPuzzlesFromScore()
        val data = findMapData() ?: return
        val colors = data.colors
        if (colors.size >= 128 * 128) {
            processPixels(colors)
        }
        if (calibrated) {
            updateDecorations(data.getDecorations())
        }
    }

    internal fun processPixels(colors: ByteArray): Boolean {
        if (colors.size < 128 * 128) return false
        if (pixel(colors, 0, 0) != 0) return false
        if (!calibrated) {
            if (!calibrate(colors)) return false
            calibrated = true
        } else {
            if (entrancePixelX >= 0 && entrancePixelZ >= 0 && pixel(colors, entrancePixelX, entrancePixelZ) != 30) {
                return false
            }
            if (!calibratedWithEntrance) {
                tryAnchorToEntrance()
            }
        }

        hasMapData = true
        val stride = roomSize + 4
        var changed = false

        for (i in 0 until 6) {
            for (j in 0 until 6) {
                val cell = i * 6 + j
                val px = startX + i * stride
                val pz = startZ + j * stride
                if (px !in 0 until 128 || pz !in 0 until 128) continue
                val sx2 = (px + 2).coerceIn(0, 127)
                val sz2 = (pz + 2).coerceIn(0, 127)
                var col = pixel(colors, sx2, sz2)
                if (col == 0 || col == UNDISCOVERED_QUESTION_BLACK) {
                    val sx1 = (px + 1).coerceIn(0, 127)
                    val sz1 = (pz + 1).coerceIn(0, 127)
                    val fallback = pixel(colors, sx1, sz1)
                    if (fallback != 0) col = fallback
                }
                val explored = isOpenedRoomColor(col)
                val onMap = explored || isUnopenedRoomColor(col)

                var cm = when {
                    !onMap -> MapCheckmark.NONE
                    !explored -> MapCheckmark.UNEXPLORED
                    else -> MapCheckmark.NONE
                }

                if (explored) {
                    val cx = (px + roomSize / 2).coerceIn(0, 127)
                    val cz = (pz + roomSize / 2).coerceIn(0, 127)
                    val centerCol = pixel(colors, cx, cz)
                    val hasWhite = hasCheckColor(colors, cx, cz, 34)
                    val hasGreen = col != 30 && hasCheckColor(colors, cx, cz, 30)
                    val hasRed = col != 18 && hasCheckColor(colors, cx, cz, 18)
                    cm = when {
                        hasGreen -> MapCheckmark.GREEN
                        hasWhite -> MapCheckmark.WHITE
                        hasRed && centerCol == 18 -> MapCheckmark.FAILED
                        else -> MapCheckmark.NONE
                    }
                }

                if (cellOnMap[cell] != onMap || cellExplored[cell] != explored || cellCheckmark[cell] != cm || cellColor[cell] != col) {
                    cellOnMap[cell] = onMap
                    cellExplored[cell] = explored
                    cellCheckmark[cell] = cm
                    cellColor[cell] = col
                    changed = true
                }

                // Sample east & south doors (inside the 4px gap between rooms); verify blank ±4px neighbors so multi-cell room interiors aren't counted as doors.
                if (i < 5) {
                    val edge = cell * 2 + 1
                    val dx = (px + roomSize + 1).coerceIn(0, 127)
                    val dz = (pz + roomSize / 2).coerceIn(0, 127)
                    val dc = pixel(colors, dx, dz)
                    val blankSides = pixel(colors, dx, (dz - 4).coerceIn(0, 127)) == 0 &&
                        pixel(colors, dx, (dz + 4).coerceIn(0, 127)) == 0
                    val dVis = dc != 0 && blankSides
                    val dCol = if (dVis) dc else 0
                    if (doorOnMap[edge] != dVis || doorColor[edge] != dCol) {
                        doorOnMap[edge] = dVis
                        doorColor[edge] = dCol
                        changed = true
                    }
                }
                if (j < 5) {
                    val edge = cell * 2
                    val dx = (px + roomSize / 2).coerceIn(0, 127)
                    val dz = (pz + roomSize + 1).coerceIn(0, 127)
                    val dc = pixel(colors, dx, dz)
                    val blankSides = pixel(colors, (dx - 4).coerceIn(0, 127), dz) == 0 &&
                        pixel(colors, (dx + 4).coerceIn(0, 127), dz) == 0
                    val dVis = dc != 0 && blankSides
                    val dCol = if (dVis) dc else 0
                    if (doorOnMap[edge] != dVis || doorColor[edge] != dCol) {
                        doorOnMap[edge] = dVis
                        doorColor[edge] = dCol
                        changed = true
                    }
                }
            }
        }

        if (changed) {
            version++
            syncToDungeonScan()
            runCatching { io.github.aeterna.gui.HudVersions.dataChanged() }
        }
        return true
    }

    private fun extractRawDecorations(decorations: Iterable<MapDecoration>): List<RawDecoration> {
        val frameType = MapDecorationTypes.FRAME.value()
        val out = ArrayList<RawDecoration>(6)
        for (d in decorations) {
            out += RawDecoration(
                x = d.x().toInt(),
                y = d.y().toInt(),
                rot = d.rot().toInt(),
                isSelfFrame = d.type().value() === frameType,
            )
        }
        return out
    }

    fun updateDecorations(decorations: Iterable<MapDecoration>) {
        if (!calibrated) return
        applyDecorations(extractRawDecorations(decorations))
    }

    private fun applyDecorations(rawMarks: List<RawDecoration>) {
        pruneStaleLive()
        val selfName = Core.youName.ifEmpty { runCatching { mc.player?.gameProfile?.name }.getOrNull().orEmpty() }
        val livingMates = DungeonParty.members.values
            .filter { !it.dead && !it.name.equals(selfName, ignoreCase = true) }
            .map { it.name }
        if (livingMates.isEmpty()) return

        val matched = matchDecorationsToParty(
            decorations = rawMarks,
            livingMates = livingMates,
            livePositions = livePositions,
            lastKnown = lastKnownPositions,
            startX = startX,
            startZ = startZ,
            roomSize = roomSize,
        )
        if (matched.isEmpty()) return
        var changed = false
        for ((name, t) in matched) {
            val key = name.lowercase()
            val prev = targetByName[key]
            val stabilized = if (prev != null && !livePositions.containsKey(key)) {
                val dist = hypot(t.worldX - prev.worldX, t.worldZ - prev.worldZ)
                var dyaw = t.yaw - prev.yaw
                while (dyaw > 180f) dyaw -= 360f
                while (dyaw < -180f) dyaw += 360f
                val tx = if (dist < REMOTE_POS_DEADBAND) prev.worldX else t.worldX
                val tz = if (dist < REMOTE_POS_DEADBAND) prev.worldZ else t.worldZ
                val tyaw = if (kotlin.math.abs(dyaw) < REMOTE_YAW_DEADBAND) prev.yaw else t.yaw
                TrackedTeammate(t.name, tx, tz, tyaw)
            } else t
            targetByName[key] = stabilized
            if (!trackedByName.containsKey(key) || livePositions.containsKey(key)) {
                trackedByName[key] = stabilized
            }
            lastKnownPositions[key] = stabilized.worldX to stabilized.worldZ
            if (prev == null || prev.worldX != stabilized.worldX || prev.worldZ != stabilized.worldZ || prev.yaw != stabilized.yaw) {
                changed = true
            }
        }
        if (changed) decorationsVersion++
    }

    internal fun decorationToWorld(
        decX: Int,
        decY: Int,
        decRot: Int,
        startX: Int = this.startX,
        startZ: Int = this.startZ,
        roomSize: Int = this.roomSize,
    ): Triple<Double, Double, Float> {
        val stride = (roomSize + 4).coerceAtLeast(1)
        val mapPxX = (decX + 128) / 2.0
        val mapPxZ = (decY + 128) / 2.0
        val worldX = MapGeometry.GRID_ORIGIN + ((mapPxX - startX) / stride.toDouble()) * MapGeometry.CELL_STRIDE
        val worldZ = MapGeometry.GRID_ORIGIN + ((mapPxZ - startZ) / stride.toDouble()) * MapGeometry.CELL_STRIDE
        val yaw = (decRot and 0xF) * (360f / 16f)
        return Triple(worldX, worldZ, yaw)
    }

    internal fun matchDecorationsToParty(
        decorations: List<RawDecoration>,
        livingMates: List<String>,
        livePositions: Map<String, Pair<Double, Double>>,
        lastKnown: Map<String, Pair<Double, Double>> = emptyMap(),
        startX: Int = this.startX,
        startZ: Int = this.startZ,
        roomSize: Int = this.roomSize,
    ): Map<String, TrackedTeammate> {
        val remoteMarks = decorations
            .filter { !it.isSelfFrame }
            .map { decorationToWorld(it.x, it.y, it.rot, startX, startZ, roomSize) }
        if (remoteMarks.isEmpty() || livingMates.isEmpty()) return emptyMap()

        val result = LinkedHashMap<String, TrackedTeammate>(livingMates.size)
        val usedMarks = BooleanArray(remoteMarks.size)
        val placedMates = HashSet<String>(livingMates.size)

        // 1. Anchor any mate with a live loaded entity to their nearest decoration within 28 blocks.
        var liveMismatch = false
        for (name in livingMates) {
            val live = livePositions[name.lowercase()] ?: continue
            var bestIdx = -1
            var bestDist = LIVE_MATCH_RANGE
            for (i in remoteMarks.indices) {
                if (usedMarks[i]) continue
                val d = hypot(remoteMarks[i].first - live.first, remoteMarks[i].second - live.second)
                if (d < bestDist) {
                    bestDist = d
                    bestIdx = i
                }
            }
            if (bestIdx >= 0) {
                usedMarks[bestIdx] = true
                placedMates += name
                result[name] = TrackedTeammate(name, live.first, live.second, remoteMarks[bestIdx].third)
            } else {
                liveMismatch = true
            }
        }

        val unplacedMates = livingMates.filter { it !in placedMates }
        val freeMarks = remoteMarks.indices.filter { !usedMarks[it] }

        // 2. Greedily match remaining mates to decorations closest to their last known position so teammates never swap
        //    when someone enters/leaves entity tracking range.
        val remMates = ArrayList(unplacedMates)
        val remMarkIndices = ArrayList(freeMarks)
        while (remMates.isNotEmpty() && remMarkIndices.isNotEmpty()) {
            var bestM = -1
            var bestK = -1
            var bestDist = LAST_MATCH_RANGE
            for (mi in remMates.indices) {
                val last = lastKnown[remMates[mi].lowercase()] ?: continue
                for (ki in remMarkIndices.indices) {
                    val mark = remoteMarks[remMarkIndices[ki]]
                    val d = hypot(mark.first - last.first, mark.second - last.second)
                    if (d < bestDist) {
                        bestDist = d
                        bestM = mi
                        bestK = ki
                    }
                }
            }
            if (bestM < 0) break
            val name = remMates.removeAt(bestM)
            val mark = remoteMarks[remMarkIndices.removeAt(bestK)]
            result[name] = TrackedTeammate(name, mark.first, mark.second, mark.third)
        }

        // 3. Assign any still-unplaced living mate (no prior position yet) to any unclaimed decoration.
        val n = minOf(remMates.size, remMarkIndices.size)
        for (i in 0 until n) {
            val name = remMates[i]
            val mark = remoteMarks[remMarkIndices[i]]
            result[name] = TrackedTeammate(name, mark.first, mark.second, mark.third)
        }
        return result
    }

    private fun hasCheckColor(colors: ByteArray, cx: Int, cz: Int, target: Int): Boolean {
        var hits = 0
        for (dx in -2..2) {
            val x = cx + dx
            if (x !in 0 until 128) continue
            for (dz in -2..2) {
                val z = cz + dz
                if (z !in 0 until 128) continue
                if ((colors[z * 128 + x].toInt() and 0xFF) == target) {
                    hits++
                    if (hits >= 4) return true
                }
            }
        }
        return false
    }

    private fun syncToDungeonScan() {
        var anyChanged = false
        for (room in DungeonScan.rooms) {
            if (room.gridTiles.isEmpty()) continue
            var onMap = false
            var explored = false
            var bestCm = MapCheckmark.NONE
            for (t in room.gridTiles) {
                val cell = t.x * 6 + t.z
                if (cell !in 0..35) continue
                if (cellOnMap[cell]) onMap = true
                if (cellExplored[cell]) explored = true
                val cm = cellCheckmark[cell]
                when (cm) {
                    MapCheckmark.FAILED -> bestCm = MapCheckmark.FAILED
                    MapCheckmark.GREEN -> if (bestCm != MapCheckmark.FAILED) bestCm = MapCheckmark.GREEN
                    MapCheckmark.WHITE -> if (bestCm != MapCheckmark.GREEN && bestCm != MapCheckmark.FAILED) bestCm = MapCheckmark.WHITE
                    MapCheckmark.UNEXPLORED -> if (bestCm == MapCheckmark.NONE) bestCm = MapCheckmark.UNEXPLORED
                    MapCheckmark.NONE -> {}
                }
            }
            if (room.type == RoomType.ENTRANCE) {
                onMap = true
                explored = true
            }
            val viewable = explored || room.walkedInto || room.type == RoomType.ENTRANCE
            if (room.onMap != onMap || room.isExplored != explored || room.checkmark != bestCm || room.isViewable != viewable || room.shouldShowName != viewable) {
                val oldCm = room.checkmark
                room.onMap = onMap
                room.isExplored = explored
                room.checkmark = bestCm
                room.isViewable = viewable
                room.shouldShowName = viewable
                anyChanged = true
                if (oldCm != bestCm && adm.ec.events.core.EventBus.hasListeners(adm.ec.events.CheckmarkUpdateEvent::class.java)) {
                    adm.ec.events.core.EventBus.post(adm.ec.events.CheckmarkUpdateEvent(room, oldCm, bestCm))
                }
            }
        }
        if (anyChanged) {
            adm.ec.features.impl.dungeon.map.tile.DungeonRoom.version++
        }
    }

    private fun findMapData(): MapItemSavedData? {
        val player = mc.player ?: return null
        val level = mc.level ?: return null
        val stack = player.inventory.getItem(8)
        if (!stack.isEmpty) {
            val mapId = stack.get(DataComponents.MAP_ID)
            if (mapId != null) {
                level.getMapData(mapId)?.let { return it }
            }
        }
        return null
    }

    private fun tryAnchorToEntrance(): Boolean {
        if (entrancePixelX < 0 || entrancePixelZ < 0) return false
        val ent = Dungeon.rooms.firstOrNull { it.kind.type.equals("entrance", ignoreCase = true) && it.cells.isNotEmpty() }
            ?: return false
        val cell = ent.cells[0]
        val entI = cell / 6
        val entJ = cell % 6
        val stride = roomSize + 4
        val newStartX = entrancePixelX - entI * stride
        val newStartZ = entrancePixelZ - entJ * stride
        if (newStartX in 0..32 && newStartZ in 0..32) {
            startX = newStartX
            startZ = newStartZ
            calibratedWithEntrance = true
            return true
        }
        return false
    }

    internal fun calibrate(colors: ByteArray): Boolean {
        // Find a contiguous 14..20px horizontal run and matching 14..20px height of green (color 30 = Entrance room).
        // Avoids global min/max which gets corrupted when other rooms already have green checkmarks.
        for (z in 0 until 128) {
            val row = z * 128
            var x = 0
            while (x < 128) {
                if ((colors[row + x].toInt() and 0xFF) != 30) {
                    x++
                    continue
                }
                val runStart = x
                while (x < 128 && (colors[row + x].toInt() and 0xFF) == 30) x++
                val w = x - runStart
                if (w !in 14..20) continue
                val sampleX = (runStart + 1).coerceAtMost(127)
                var h = 0
                while (z + h < 128 && (colors[(z + h) * 128 + sampleX].toInt() and 0xFF) == 30) h++
                if (h !in 14..20) continue
                roomSize = if (w >= 17) 18 else 16
                entrancePixelX = runStart
                entrancePixelZ = z
                val stride = roomSize + 4
                if (!tryAnchorToEntrance()) {
                    startX = (runStart % stride).let { if (it == 0) stride else it }
                    startZ = (z % stride).let { if (it == 0) stride else it }
                    calibratedWithEntrance = false
                }
                return true
            }
        }
        return false
    }
}
