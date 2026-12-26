package adm.ec.features.map

import adm.ec.AdmMod.mc
import adm.ec.skyblock.DungeonListener
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomType
import net.minecraft.core.component.DataComponents
import net.minecraft.world.level.saveddata.maps.MapItemSavedData

/**
 * Reads Hypixel's hotbar slot 8 dungeon map item (`MapItemSavedData.colors`) to track:
 * - Which grid cells are visible on the map (`onMap`) and explored (`explored`)
 * - Room checkmark states (`WHITE`, `GREEN`, `FAILED`, `UNEXPLORED`)
 * - Which doors are visible on the map (`doorOnMap`)
 *
 * Syncs these states onto `DungeonScan.rooms` so `DungeonMap`, `DoorHighlight`,
 * `SecretWaypoints`, and `BrWaypoints2` all share a single legit map visibility source.
 */
object DungeonMapItemTracker {
    @Volatile var hasMapData: Boolean = false
        private set
    @Volatile var version: Int = 0
        private set

    // Indexed by cell = i * 6 + j (matching adm.line.Dungeon)
    private val cellOnMap = BooleanArray(36)
    private val cellExplored = BooleanArray(36)
    private val cellCheckmark = Array(36) { MapCheckmark.NONE }
    private val cellColor = IntArray(36)

    // Indexed by edge = (i * 6 + j) * 2 + (1 if east else 0) (matching adm.line.Dungeon.doors)
    private val doorOnMap = BooleanArray(72)

    private var startX = -1
    private var startZ = -1
    private var roomSize = 16
    private var calibrated = false
    private var lastTick = -1

    fun reset() {
        hasMapData = false
        calibrated = false
        startX = -1
        startZ = -1
        roomSize = 16
        lastTick = -1
        cellOnMap.fill(false)
        cellExplored.fill(false)
        cellCheckmark.fill(MapCheckmark.NONE)
        cellColor.fill(0)
        doorOnMap.fill(false)
        version++
    }

    fun isCellOnMap(cell: Int): Boolean = cell in 0..35 && cellOnMap[cell]
    fun isCellExplored(cell: Int): Boolean = cell in 0..35 && cellExplored[cell]
    fun checkmarkOfCell(cell: Int): MapCheckmark = if (cell in 0..35) cellCheckmark[cell] else MapCheckmark.NONE
    fun isDoorVisible(edge: Int): Boolean = edge in 0..71 && doorOnMap[edge]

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

    fun updateIfDue(tickCount: Int) {
        if (tickCount == lastTick || tickCount % 4 != 0) return
        lastTick = tickCount
        if (!DungeonUtils.inDungeons) return
        DungeonListener.syncPuzzlesFromScore()
        val data = findMapData() ?: return
        val colors = data.colors
        if (colors.size < 128 * 128) return

        if (!calibrated) {
            if (!calibrate(colors)) return
            calibrated = true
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
                val sampleX = (px + 2).coerceIn(0, 127)
                val sampleZ = (pz + 2).coerceIn(0, 127)
                val col = colors[sampleZ * 128 + sampleX].toInt() and 0xFF
                val onMap = col != 0
                // Color 85 = gray unexplored room ('?') on Hypixel's dungeon map
                val explored = onMap && col != 85

                var cm = when {
                    !onMap -> MapCheckmark.NONE
                    !explored -> MapCheckmark.UNEXPLORED
                    else -> MapCheckmark.NONE
                }

                if (explored) {
                    val cx = (px + roomSize / 2).coerceIn(0, 127)
                    val cz = (pz + roomSize / 2).coerceIn(0, 127)
                    val centerCol = colors[cz * 128 + cx].toInt() and 0xFF
                    // Sample tiny cross at room center for checkmark pixel detection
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

                // Sample east & south doors (inside the 4px gap between rooms)
                if (i < 5) {
                    val edge = cell * 2 + 1
                    val dx = (px + roomSize + 1).coerceIn(0, 127)
                    val dz = (pz + roomSize / 2).coerceIn(0, 127)
                    val dc = colors[dz * 128 + dx].toInt() and 0xFF
                    val dVis = dc != 0
                    if (doorOnMap[edge] != dVis) { doorOnMap[edge] = dVis; changed = true }
                }
                if (j < 5) {
                    val edge = cell * 2
                    val dx = (px + roomSize / 2).coerceIn(0, 127)
                    val dz = (pz + roomSize + 1).coerceIn(0, 127)
                    val dc = colors[dz * 128 + dx].toInt() and 0xFF
                    val dVis = dc != 0
                    if (doorOnMap[edge] != dVis) { doorOnMap[edge] = dVis; changed = true }
                }
            }
        }

        if (changed) {
            version++
            syncToDungeonScan()
        }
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
                    if (hits >= 2) return true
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
            if (room.onMap != onMap || room.isExplored != explored || room.checkmark != bestCm) {
                val oldCm = room.checkmark
                room.onMap = onMap
                room.isExplored = explored
                room.checkmark = bestCm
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
                val midX = runStart + w / 2
                var h = 0
                while (z + h < 128 && (colors[(z + h) * 128 + midX].toInt() and 0xFF) == 30) h++
                if (h !in 14..20) continue
                roomSize = if (w >= 17) 18 else 16
                val stride = roomSize + 4
                startX = runStart % stride
                startZ = z % stride
                return true
            }
        }
        return false
    }
}
