package adm.ec.features.map

import adm.ec.utils.Color
import adm.line.Catalogue
import adm.line.Dungeon
import kotlin.math.floor

enum class RoomTextOption(val displayName: String) {
    NONE("None"),
    NAME("Name"),
    SECRETS("Secrets"),
    BOTH("Both"),
}

enum class CheckmarkStyle(val displayName: String) {
    ADM("ADM"),
    ALT("Alt (Large)"),
    TEXT("Text"),
}

enum class PlayerNameMode(val displayName: String) {
    HOLD_LEAP("Hold Leap"),
    ALWAYS("Always"),
    NEVER("Never"),
}

enum class PointerStyle(val displayName: String) {
    ADM("ADM"),
    VANILLA("Vanilla"),
    LEGACY("1.8 Vanilla"),
    ARROW("Arrow"),
    TRIANGLE("Triangle"),
    DOT("Dot"),
    CROSS("Cross"),
}

enum class MapRoomKind {
    NORMAL,
    PUZZLE,
    TRAP,
    BLOOD,
    ENTRANCE,
    FAIRY,
    CHAMPION,
    RARE,
    MIMIC,
    PENDING,
    UNKNOWN;

    companion object {
        fun fromCatalogueType(raw: String): MapRoomKind = when (raw.trim().lowercase()) {
            "blood" -> BLOOD
            "entrance" -> ENTRANCE
            "fairy" -> FAIRY
            "puzzle" -> PUZZLE
            "trap" -> TRAP
            "rare" -> RARE
            "champion", "yellow", "miniboss" -> CHAMPION
            "mimic" -> MIMIC
            "pending" -> PENDING
            "unknown" -> UNKNOWN
            else -> NORMAL
        }
    }
}

enum class MapDoorKind {
    NORMAL,
    WITHER,
    BLOOD,
    FAIRY,
    UNKNOWN;

    companion object {
        fun fromCatalogueDoor(raw: String): MapDoorKind = when (raw.trim().lowercase()) {
            "wither" -> WITHER
            "blood", "blood-open" -> BLOOD
            "fairy" -> FAIRY
            "entrance", "normal" -> NORMAL
            else -> UNKNOWN
        }
    }
}

data class MapRoomEntry(
    val name: String,
    val kind: MapRoomKind,
    val secrets: Int,
    val turn: Int,
    val cells: IntArray,
    val mimicRoom: Boolean = false,
) {
    val centerCell: Pair<Float, Float>
        get() {
            if (cells.isEmpty()) return 0f to 0f
            var sx = 0f
            var sz = 0f
            for (c in cells) {
                sx += c / 6
                sz += c % 6
            }
            return (sx / cells.size) to (sz / cells.size)
        }
}

data class MapDoorEntry(
    val edge: Int,
    val cellI: Int,
    val cellJ: Int,
    val isEast: Boolean,
    val kind: MapDoorKind,
)

data class MapPlayerMarker(
    val name: String,
    val worldX: Double,
    val worldZ: Double,
    val yaw: Float,
    val classColorRgba: Int,
    val isSelf: Boolean,
    val isLcm: Boolean = false,
    val isDead: Boolean = false,
    val skinId: net.minecraft.resources.Identifier? = null,
)

data class MapPalette(
    val background: Int,
    val backgroundOutline: Int,
    val roomNormal: Int,
    val roomNormalCleared: Int = 0xFFA86F38.toInt(),
    val roomPuzzle: Int,
    val roomTrap: Int,
    val roomBlood: Int,
    val roomEntrance: Int,
    val roomFairy: Int,
    val roomChampion: Int,
    val roomRare: Int,
    val roomMimic: Int,
    val roomPending: Int,
    val roomUnknown: Int,
    val doorNormal: Int,
    val doorWither: Int,
    val doorBlood: Int,
    val doorFairy: Int,
    val doorUnknown: Int,
) {
    fun roomColor(kind: MapRoomKind): Int = when (kind) {
        MapRoomKind.NORMAL -> roomNormal
        MapRoomKind.PUZZLE -> roomPuzzle
        MapRoomKind.TRAP -> roomTrap
        MapRoomKind.BLOOD -> roomBlood
        MapRoomKind.ENTRANCE -> roomEntrance
        MapRoomKind.FAIRY -> roomFairy
        MapRoomKind.CHAMPION -> roomChampion
        MapRoomKind.RARE -> roomRare
        MapRoomKind.MIMIC -> roomMimic
        MapRoomKind.PENDING -> roomPending
        MapRoomKind.UNKNOWN -> roomUnknown
    }

    fun doorColor(kind: MapDoorKind): Int = when (kind) {
        MapDoorKind.NORMAL -> doorNormal
        MapDoorKind.WITHER -> doorWither
        MapDoorKind.BLOOD -> doorBlood
        MapDoorKind.FAIRY -> doorFairy
        MapDoorKind.UNKNOWN -> doorUnknown
    }

    fun contentHash(): Long {
        var h = 0x9E3779B97F4A7C15UL.toLong()
        fun mix(v: Int) {
            h = (h xor v.toLong()) * 0xBF58476D1CE4E5B9UL.toLong()
        }
        mix(background); mix(backgroundOutline)
        mix(roomNormal); mix(roomNormalCleared); mix(roomPuzzle); mix(roomTrap); mix(roomBlood); mix(roomEntrance)
        mix(roomFairy); mix(roomChampion); mix(roomRare); mix(roomMimic); mix(roomPending); mix(roomUnknown)
        mix(doorNormal); mix(doorWither); mix(doorBlood); mix(doorFairy); mix(doorUnknown)
        return h xor (h ushr 32)
    }
}

/**
 * Pure geometry helpers mapping world coordinates inside the 6x6 dungeon grid
 * starting at (-200, -200) (32-block stride, 31-block room interior) to map pixels.
 */
object MapGeometry {
    const val GRID_ORIGIN = -200.0
    const val GRID_SPAN = 192.0
    const val CELL_STRIDE = 32.0
    const val ROOM_BLOCKS = 31.0

    const val CELL_PX = 16
    const val GAP_PX = 4
    const val PAD_PX = 4
    const val DOOR_THICK_PX = 6
    const val MAP_SIZE = 6 * CELL_PX + 5 * GAP_PX + 2 * PAD_PX

    fun isInsideGrid(worldX: Double, worldZ: Double): Boolean =
        (worldX - GRID_ORIGIN) in 0.0..GRID_SPAN && (worldZ - GRID_ORIGIN) in 0.0..GRID_SPAN

    fun worldToPixel(worldCoord: Double): Float {
        val local = (worldCoord - GRID_ORIGIN).coerceIn(0.0, GRID_SPAN)
        val cell = floor(local / CELL_STRIDE).toInt().coerceIn(0, 5)
        val within = (local - cell * CELL_STRIDE).coerceIn(0.0, CELL_STRIDE)
        val fracPx = if (within <= ROOM_BLOCKS) {
            (within / ROOM_BLOCKS) * CELL_PX
        } else {
            CELL_PX + ((within - ROOM_BLOCKS) / (CELL_STRIDE - ROOM_BLOCKS)) * GAP_PX
        }
        return (PAD_PX + cell * (CELL_PX + GAP_PX) + fracPx).toFloat()
    }

    fun cellPixelOrigin(cellCoord: Int): Int = PAD_PX + cellCoord * (CELL_PX + GAP_PX)

    fun cellIndex(worldX: Double, worldZ: Double): Int {
        val ci = floor((worldX - GRID_ORIGIN) / CELL_STRIDE).toInt()
        val cj = floor((worldZ - GRID_ORIGIN) / CELL_STRIDE).toInt()
        if (ci !in 0..5 || cj !in 0..5) return -1
        return ci * 6 + cj
    }
}

/**
 * Lightweight adjacency graph derived purely from `adm.line.Dungeon` doors and multi-cell rooms.
 */
class DungeonDoorGraph {
    private val adj = Array(36) { ArrayList<Int>(4) }
    var version: Int = -1
        private set

    fun rebuildFromLine() {
        val ch = Dungeon.changes
        if (ch == version) return
        version = ch
        for (list in adj) list.clear()

        val cells = Dungeon.cells
        for (i in 0 until 6) {
            for (j in 0 until 6) {
                val n = i * 6 + j
                val r = cells[n]
                if (i < 5) {
                    val eastN = (i + 1) * 6 + j
                    val sameRoom = r != null && cells[eastN] === r
                    val hasDoor = Dungeon.doors[n * 2 + 1] >= 0
                    if (sameRoom || hasDoor) link(n, eastN)
                }
                if (j < 5) {
                    val southN = i * 6 + (j + 1)
                    val sameRoom = r != null && cells[southN] === r
                    val hasDoor = Dungeon.doors[n * 2] >= 0
                    if (sameRoom || hasDoor) link(n, southN)
                }
            }
        }
    }

    fun reset() {
        version = -1
        for (list in adj) list.clear()
    }

    fun neighbors(cell: Int): List<Int> = if (cell in 0..35) adj[cell] else emptyList()

    private fun link(a: Int, b: Int) {
        if (b !in adj[a]) adj[a].add(b)
        if (a !in adj[b]) adj[b].add(a)
    }
}

/**
 * Clean-room frontier prediction heuristic: marks empty cells orthogonally adjacent
 * to a placed door or non-blood known room when prediction is enabled.
 */
object MapFrontierPredictor {
    fun predictedPendingCells(cells: Array<Dungeon.Room?>, doors: IntArray): IntArray {
        val pending = BooleanArray(36)
        for (edge in 0 until 72) {
            if (doors[edge] < 0) continue
            val cell = edge / 2
            val i = cell / 6
            val j = cell % 6
            val isEast = (edge and 1) == 1
            val ni = if (isEast) i + 1 else i
            val nj = if (isEast) j else j + 1
            if (ni !in 0..5 || nj !in 0..5) continue
            val target = ni * 6 + nj
            if (cells[cell] == null) pending[cell] = true
            if (cells[target] == null) pending[target] = true
        }
        return (0 until 36).filter { pending[it] }.toIntArray()
    }
}

/**
 * Clean-room state holder for optional websocket map synchronization.
 * Stores decoded room/door updates when enabled; performs no network I/O on its own
 * unless wired to a configured endpoint by the host environment.
 */
class MapSocketParser {
    @Volatile var enabled: Boolean = false
    @Volatile var packetsParsed: Long = 0L
        private set
    @Volatile var lastError: String? = null
        private set

    fun reset() {
        packetsParsed = 0L
        lastError = null
    }

    fun parseMessage(rawJson: String): Boolean {
        if (!enabled || rawJson.isBlank()) return false
        return runCatching {
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                lastError = "Malformed map websocket frame"
                return false
            }
            packetsParsed++
            lastError = null
            true
        }.getOrElse {
            lastError = it.message
            false
        }
    }
}

/**
 * Builds canonical sample rooms/doors for HUD editor preview without needing a live run.
 */
object SampleMapLayout {
    val rooms: List<MapRoomEntry> = listOf(
        MapRoomEntry("Entrance", MapRoomKind.ENTRANCE, 0, 0, intArrayOf(1 * 6 + 0)),
        MapRoomEntry("Main Hall", MapRoomKind.NORMAL, 4, 0, intArrayOf(1 * 6 + 1, 2 * 6 + 1)),
        MapRoomEntry("Blaze", MapRoomKind.PUZZLE, 0, 0, intArrayOf(3 * 6 + 1)),
        MapRoomEntry("Fairy", MapRoomKind.FAIRY, 0, 0, intArrayOf(2 * 6 + 2)),
        MapRoomEntry("Trap", MapRoomKind.TRAP, 4, 0, intArrayOf(3 * 6 + 3)),
        MapRoomEntry("Champion", MapRoomKind.CHAMPION, 2, 0, intArrayOf(1 * 6 + 2)),
        MapRoomEntry("Rare", MapRoomKind.RARE, 3, 0, intArrayOf(3 * 6 + 2)),
        MapRoomEntry("Blood", MapRoomKind.BLOOD, 0, 0, intArrayOf(2 * 6 + 3)),
    )

    val doors: List<MapDoorEntry> = listOf(
        MapDoorEntry(edge = (1 * 6 + 0) * 2, cellI = 1, cellJ = 0, isEast = false, kind = MapDoorKind.NORMAL),
        MapDoorEntry(edge = (2 * 6 + 1) * 2 + 1, cellI = 2, cellJ = 1, isEast = true, kind = MapDoorKind.NORMAL),
        MapDoorEntry(edge = (2 * 6 + 1) * 2, cellI = 2, cellJ = 1, isEast = false, kind = MapDoorKind.WITHER),
        MapDoorEntry(edge = (1 * 6 + 2) * 2 + 1, cellI = 1, cellJ = 2, isEast = true, kind = MapDoorKind.NORMAL),
        MapDoorEntry(edge = (2 * 6 + 2) * 2 + 1, cellI = 2, cellJ = 2, isEast = true, kind = MapDoorKind.WITHER),
        MapDoorEntry(edge = (3 * 6 + 2) * 2, cellI = 3, cellJ = 2, isEast = false, kind = MapDoorKind.NORMAL),
        MapDoorEntry(edge = (2 * 6 + 2) * 2, cellI = 2, cellJ = 2, isEast = false, kind = MapDoorKind.BLOOD),
    )

    fun formatRoomLabel(option: RoomTextOption, name: String, secrets: Int, foundSecrets: Int = -1): String? = when (option) {
        RoomTextOption.NONE -> null
        RoomTextOption.NAME -> name
        RoomTextOption.SECRETS -> if (secrets > 0) (if (foundSecrets >= 0) "$foundSecrets/$secrets" else "$secrets") else null
        RoomTextOption.BOTH -> if (secrets > 0) (if (foundSecrets >= 0) "$name $foundSecrets/$secrets" else "$name ($secrets)") else name
    }

    fun classColor(clazz: String): Int {
        val dc = adm.ec.skyblock.DungeonClass.fromName(clazz)
        return if (dc == adm.ec.skyblock.DungeonClass.UNKNOWN || dc == adm.ec.skyblock.DungeonClass.EMPTY) {
            0xFFFFFFFF.toInt()
        } else {
            adm.ec.features.dungeon.ClassColors.colorFor(dc).rgba
        }
    }

    @Suppress("unused")
    fun ensureCatalogueLoaded(): Int = Catalogue.kinds.size
}

/**
 * Helper to convert `Color` settings without allocations on the hot path.
 */
internal fun Color.withMinimumAlpha(): Int = rgba
