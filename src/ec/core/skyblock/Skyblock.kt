package adm.ec.skyblock

import adm.ec.utils.IVec2
import adm.ec.utils.noControlCodes
import adm.line.Blessings
import adm.line.BossState
import adm.line.Core
import adm.line.Dungeon
import adm.line.DungeonParty
import adm.line.DungeonScore
import adm.line.Run
import net.minecraft.world.level.chunk.LevelChunk
import java.util.concurrent.CopyOnWriteArrayList

// --- Islands & Location ---

enum class Island(val displayName: String) {
    SinglePlayer("Singleplayer"),
    PrivateIsland("Private Island"),
    Garden("Garden"),
    SpiderDen("Spider's Den"),
    CrimsonIsle("Crimson Isle"),
    TheEnd("The End"),
    GoldMine("Gold Mine"),
    DeepCaverns("Deep Caverns"),
    DwarvenMines("Dwarven Mines"),
    CrystalHollows("Crystal Hollows"),
    FarmingIsland("The Farming Islands"),
    ThePark("The Park"),
    Dungeon("Catacombs"),
    DungeonHub("Dungeon Hub"),
    Hub("Hub"),
    DarkAuction("Dark Auction"),
    JerryWorkshop("Jerry's Workshop"),
    Kuudra("Kuudra"),
    Mineshaft("Mineshaft"),
    Rift("Rift"),
    Unknown("Unknown"),
}

object LocationUtils {
    private var lastRawMode: String? = null
    private var lastIsland: Island = Island.Unknown

    @Volatile var simOverrideArea: Island? = null
    @Volatile var simOverrideSkyblock: Boolean? = null

    fun setSimOverride(area: Island?, skyblock: Boolean?) {
        simOverrideArea = area
        simOverrideSkyblock = skyblock
        adm.ec.events.core.GateState.refresh()
    }

    var currentArea: Island
        get() {
            simOverrideArea?.let { return it }
            val raw = Core.mode
            if (raw != lastRawMode) {
                lastRawMode = raw
                lastIsland = mapMode(raw)
            }
            if (lastIsland != Island.Unknown) return lastIsland
            val local = runCatching { adm.ec.AdmMod.mc.isLocalServer }.getOrDefault(false)
            return if (local) Island.SinglePlayer else Island.Unknown
        }
        set(_) {}

    val isOnHypixel: Boolean get() = Core.server.isNotEmpty()
    val isInSkyblock: Boolean
        get() = simOverrideSkyblock ?: (Core.serverType?.equals("SKYBLOCK", ignoreCase = true) == true && currentArea != Island.Unknown)
    val lobbyId: String get() = Core.server

    fun isCurrentArea(vararg areas: Island): Boolean = currentArea in areas

    private fun mapMode(mode: String?): Island = when (mode?.lowercase()) {
        "dungeon" -> Island.Dungeon
        "dungeon_hub" -> Island.DungeonHub
        "hub" -> Island.Hub
        "dynamic" -> Island.PrivateIsland
        "garden" -> Island.Garden
        "crimson_isle" -> Island.CrimsonIsle
        "kuudra" -> Island.Kuudra
        "combat_3" -> Island.TheEnd
        "combat_1" -> Island.SpiderDen
        "mining_1" -> Island.GoldMine
        "mining_2" -> Island.DeepCaverns
        "mining_3" -> Island.DwarvenMines
        "crystal_hollows" -> Island.CrystalHollows
        "mineshaft" -> Island.Mineshaft
        "farming_1" -> Island.FarmingIsland
        "foraging_1" -> Island.ThePark
        "rift" -> Island.Rift
        "dark_auction" -> Island.DarkAuction
        "winter" -> Island.JerryWorkshop
        else -> Island.Unknown
    }
}

// --- Dungeons enums & models ---

enum class DungeonClass(val colorCode: String, val initial: Char) {
    ARCHER("§6", 'A'),
    BERSERK("§c", 'B'),
    HEALER("§d", 'H'),
    MAGE("§b", 'M'),
    TANK("§a", 'T'),
    EMPTY("§7", '?'),
    UNKNOWN("§7", '?');

    val hexCode: String
        get() = when (this) {
            ARCHER -> "FFAA00"
            BERSERK -> "FF5555"
            HEALER -> "FF55FF"
            MAGE -> "55FFFF"
            TANK -> "55FF55"
            else -> "AAAAAA"
        }

    companion object {
        fun fromName(name: String): DungeonClass = when (name.trim().lowercase()) {
            "archer", "a" -> ARCHER
            "berserk", "berserker", "b" -> BERSERK
            "healer", "h" -> HEALER
            "mage", "m" -> MAGE
            "tank", "t" -> TANK
            else -> UNKNOWN
        }
    }
}

data class DungeonPlayer(
    val name: String,
    val clazz: DungeonClass = DungeonClass.UNKNOWN,
    val clazzLvl: Int = 0,
    var isDead: Boolean = false,
    var mapPos: IVec2 = IVec2(0, 0),
    var yaw: Float = 0f,
    var isSelf: Boolean = false,
    var entity: net.minecraft.world.entity.player.Player? = null,
    var playerSkin: net.minecraft.world.entity.player.PlayerSkin? = null,
)

enum class Floor(val floorNumber: Int, val isInMM: Boolean = false) {
    E(0, false),
    F1(1, false), F2(2, false), F3(3, false), F4(4, false), F5(5, false), F6(6, false), F7(7, false),
    M1(1, true), M2(2, true), M3(3, true), M4(4, true), M5(5, true), M6(6, true), M7(7, true);

    val isMM: Boolean get() = isInMM
    val requiredPercentage: Int
        get() = when (floorNumber) {
            0 -> 30
            1 -> 30
            2 -> 40
            3 -> 50
            4 -> 60
            5 -> 70
            6 -> 85
            else -> 100
        }

    fun isFloor(vararg numbers: Int): Boolean = floorNumber in numbers

    companion object {
        fun fromCode(code: String): Floor? = entries.firstOrNull { it.name.equals(code.trim(), ignoreCase = true) }
    }
}

enum class M7Phases {
    Unknown, P1, P2, P3, P4, P5;
}

enum class PuzzleStatus {
    Incomplete,
    Completed,
    Failed,
}

data class Puzzle(
    val displayName: String,
    var status: PuzzleStatus = PuzzleStatus.Incomplete,
    var roomName: String = "",
)

enum class Blessing {
    POWER, LIFE, WISDOM, STONE, TIME;

    val level: Int
        get() = when (this) {
            POWER -> Blessings.power
            LIFE -> Blessings.life
            WISDOM -> Blessings.wisdom
            STONE -> Blessings.stone
            TIME -> Blessings.time
        }
}

// --- Dungeon Map tile/room/door types ---

enum class RoomType {
    BLOOD, CHAMPION, ENTRANCE, FAIRY, NORMAL, PUZZLE, RARE, TRAP, UNKNOWN,
}

enum class RoomShape(val tileAmount: Int = 1) {
    SHAPE_1X1(1), SHAPE_1X2(2), SHAPE_1X3(3), SHAPE_1X4(4), SHAPE_2X2(4), SHAPE_L(3), UNKNOWN(1);

    companion object {
        val OneByOne = SHAPE_1X1
        val OneByTwo = SHAPE_1X2
        val OneByThree = SHAPE_1X3
        val OneByFour = SHAPE_1X4
        val TwoByTwo = SHAPE_2X2
        val LShape = SHAPE_L
    }
}

enum class RoomRotation(val degrees: Int) {
    SOUTH(0), WEST(90), NORTH(180), EAST(270), UNKNOWN(0);

    companion object {
        val NONE = SOUTH
        val DEG90 = WEST
        val DEG180 = NORTH
        val DEG270 = EAST

        fun fromTurn(turn: Int): RoomRotation = when (turn and 3) {
            0 -> SOUTH
            1 -> WEST
            2 -> NORTH
            else -> EAST
        }
    }
}

enum class DoorType {
    BLOOD, ENTRANCE, NORMAL, WITHER, UNKNOWN,
}

enum class DoorRotation {
    VERTICAL, HORIZONTAL,
}

enum class MapCheckmark {
    NONE, UNEXPLORED, WHITE, GREEN, FAILED,
}

data class RoomData(
    val name: String,
    val type: RoomType,
    val secrets: Int = 0,
    val crypts: Int = 0,
    val shape: RoomShape = RoomShape.UNKNOWN,
    val cores: List<Int> = emptyList(),
) {
    val maxSecrets: Int get() = secrets
}

class DungeonRoom(
    val name: String,
    val data: RoomData,
    var rotation: RoomRotation = RoomRotation.UNKNOWN,
    var checkmark: MapCheckmark = MapCheckmark.NONE,
    val components: MutableList<IVec2> = ArrayList(),
    var isExplored: Boolean = false,
) {
    val type: RoomType get() = data.type
    val secrets: Int get() = data.secrets
    val shape: RoomShape get() = data.shape
    val gridTiles: MutableList<IVec2> = ArrayList()
    val tiles: List<IVec2> get() = gridTiles
    var foundSecrets: Int = 0
    var isViewable: Boolean = true
    var shouldShowName: Boolean = true
    var walkedInto: Boolean = false
    var onMap: Boolean = false
    val clayPos: net.minecraft.core.BlockPos
        get() {
            if (gridTiles.isEmpty()) {
                return components.firstOrNull()?.let { net.minecraft.core.BlockPos(it.x, 69, it.z) }
                    ?: net.minecraft.core.BlockPos.ZERO
            }
            val minI = gridTiles.minOf { it.x }
            val maxI = gridTiles.maxOf { it.x }
            val minJ = gridTiles.minOf { it.z }
            val maxJ = gridTiles.maxOf { it.z }
            val minX = -200 + 32 * minI
            val maxX = -200 + 32 * maxI + 30
            val minZ = -200 + 32 * minJ
            val maxZ = -200 + 32 * maxJ + 30
            return when (rotation) {
                RoomRotation.WEST -> net.minecraft.core.BlockPos(maxX, 69, minZ)
                RoomRotation.NORTH -> net.minecraft.core.BlockPos(maxX, 69, maxZ)
                RoomRotation.EAST -> net.minecraft.core.BlockPos(minX, 69, maxZ)
                else -> net.minecraft.core.BlockPos(minX, 69, minZ)
            }
        }

    fun getRelativeCoords(pos: net.minecraft.core.BlockPos): net.minecraft.core.BlockPos {
        val cp = clayPos
        val dx = pos.x - cp.x
        val dz = pos.z - cp.z
        return when (rotation) {
            RoomRotation.SOUTH -> net.minecraft.core.BlockPos(dx, pos.y, dz)
            RoomRotation.WEST -> net.minecraft.core.BlockPos(dz, pos.y, -dx)
            RoomRotation.NORTH -> net.minecraft.core.BlockPos(-dx, pos.y, -dz)
            RoomRotation.EAST -> net.minecraft.core.BlockPos(-dz, pos.y, dx)
            RoomRotation.UNKNOWN -> net.minecraft.core.BlockPos(dx, pos.y, dz)
        }
    }

    fun getRealCoords(pos: net.minecraft.core.BlockPos): net.minecraft.core.BlockPos {
        val cp = clayPos
        return when (rotation) {
            RoomRotation.SOUTH -> net.minecraft.core.BlockPos(cp.x + pos.x, pos.y, cp.z + pos.z)
            RoomRotation.WEST -> net.minecraft.core.BlockPos(cp.x - pos.z, pos.y, cp.z + pos.x)
            RoomRotation.NORTH -> net.minecraft.core.BlockPos(cp.x - pos.x, pos.y, cp.z - pos.z)
            RoomRotation.EAST -> net.minecraft.core.BlockPos(cp.x + pos.z, pos.y, cp.z - pos.x)
            RoomRotation.UNKNOWN -> net.minecraft.core.BlockPos(cp.x + pos.x, pos.y, cp.z + pos.z)
        }
    }

    fun getRelativeCoords(pos: net.minecraft.world.phys.Vec3): net.minecraft.world.phys.Vec3 {
        val cp = clayPos
        val dx = pos.x - cp.x
        val dz = pos.z - cp.z
        return when (rotation) {
            RoomRotation.SOUTH -> net.minecraft.world.phys.Vec3(dx, pos.y, dz)
            RoomRotation.WEST -> net.minecraft.world.phys.Vec3(dz, pos.y, -dx)
            RoomRotation.NORTH -> net.minecraft.world.phys.Vec3(-dx, pos.y, -dz)
            RoomRotation.EAST -> net.minecraft.world.phys.Vec3(-dz, pos.y, dx)
            RoomRotation.UNKNOWN -> net.minecraft.world.phys.Vec3(dx, pos.y, dz)
        }
    }

    fun getRealCoords(pos: net.minecraft.world.phys.Vec3): net.minecraft.world.phys.Vec3 {
        val cp = clayPos
        return when (rotation) {
            RoomRotation.SOUTH -> net.minecraft.world.phys.Vec3(cp.x + pos.x, pos.y, cp.z + pos.z)
            RoomRotation.WEST -> net.minecraft.world.phys.Vec3(cp.x - pos.z, pos.y, cp.z + pos.x)
            RoomRotation.NORTH -> net.minecraft.world.phys.Vec3(cp.x - pos.x, pos.y, cp.z - pos.z)
            RoomRotation.EAST -> net.minecraft.world.phys.Vec3(cp.x + pos.z, pos.y, cp.z - pos.x)
            RoomRotation.UNKNOWN -> net.minecraft.world.phys.Vec3(cp.x + pos.x, pos.y, cp.z + pos.z)
        }
    }
}

class DungeonDoor(
    val x: Int,
    val z: Int,
    val type: DoorType = DoorType.NORMAL,
    val rotation: DoorRotation = DoorRotation.HORIZONTAL,
    var opened: Boolean = false,
    var originTileIndex: Int = -1,
    var destinationTileIndex: Int = -1,
) {
    val position: net.minecraft.core.BlockPos get() = net.minecraft.core.BlockPos(x, 69, z)
    val color: adm.ec.utils.Color
        get() = when (type) {
            DoorType.WITHER -> adm.ec.utils.Colors.BLACK
            DoorType.BLOOD -> adm.ec.utils.Colors.RED
            DoorType.ENTRANCE -> adm.ec.utils.Colors.GREEN
            else -> adm.ec.utils.Colors.GRAY
        }
}

class DungeonTile(
    val gridX: Int,
    val gridZ: Int,
    var room: DungeonRoom? = null,
    var door: DungeonDoor? = null,
)

// --- DungeonScan & WorldScan (backed by Freshgineer adm.line.Dungeon) ---

val List<DungeonDoor>.values: List<DungeonDoor> get() = this

object DungeonScan {
    const val startX = -185
    const val startY = -185
    const val roomGap = 32

    val tiles: Array<DungeonTile> = Array(36) { idx -> DungeonTile(idx % 6, idx / 6) }
    val rooms: MutableList<DungeonRoom> = ArrayList()
    val doors: MutableList<DungeonDoor> = ArrayList()
    val doorValues: List<DungeonDoor> get() = doors

    private var lastChanges = -1

    fun syncFromLine() {
        val ch = Dungeon.changes
        if (ch == lastChanges) return
        lastChanges = ch
        val prevRoomState = HashMap<String, DungeonRoom>(rooms.size)
        for (r in rooms) prevRoomState[r.name] = r
        val prevOpenDoors = HashSet<Long>()
        for (d in doors) {
            if (d.opened) prevOpenDoors.add((d.x.toLong() shl 32) xor (d.z.toLong() and 0xFFFFFFFFL))
        }
        rooms.clear()
        doors.clear()
        for (t in tiles) { t.room = null; t.door = null }
        for (lr in Dungeon.rooms) {
            val rType = when (lr.kind.type.lowercase()) {
                "blood" -> RoomType.BLOOD
                "entrance" -> RoomType.ENTRANCE
                "fairy" -> RoomType.FAIRY
                "puzzle" -> RoomType.PUZZLE
                "trap" -> RoomType.TRAP
                "rare" -> RoomType.RARE
                "champion", "miniboss" -> RoomType.CHAMPION
                else -> RoomType.NORMAL
            }
            val shape = inferShape(lr.cells)
            val data = RoomData(lr.kind.name, rType, lr.kind.secrets.coerceAtLeast(0), shape = shape)
            val rot = RoomRotation.fromTurn(lr.turn)
            val prev = prevRoomState[lr.kind.name]
            val dr = DungeonRoom(
                lr.kind.name,
                data,
                rot,
                checkmark = prev?.checkmark ?: MapCheckmark.NONE,
                isExplored = prev?.isExplored ?: false,
            )
            if (prev != null) {
                dr.foundSecrets = prev.foundSecrets
                dr.walkedInto = prev.walkedInto
                dr.onMap = prev.onMap
            }
            for (cell in lr.cells) {
                val i = cell / 6
                val j = cell % 6
                dr.components += IVec2(startX + i * roomGap, startY + j * roomGap)
                dr.gridTiles += IVec2(i, j)
                val ti = j * 6 + i
                if (ti in tiles.indices) tiles[ti].room = dr
            }
            rooms += dr
        }
        val dArr = Dungeon.doors
        for (edge in dArr.indices) {
            val stamp = dArr[edge]
            if (stamp < 0) continue
            val cell = edge ushr 1
            val east = (edge and 1) != 0
            val i = cell / 6
            val j = cell % 6
            if (i !in 0..5 || j !in 0..5) continue
            val kindName = runCatching { adm.line.Catalogue.door(stamp) }.getOrNull().orEmpty().lowercase()
            val isOpen = kindName.endsWith("-open") || kindName == "opening"
            val dType = when {
                kindName.contains("wither") -> DoorType.WITHER
                kindName.contains("blood") -> DoorType.BLOOD
                kindName.contains("entrance") -> DoorType.ENTRANCE
                kindName.contains("opening") || kindName.contains("normal") -> DoorType.NORMAL
                else -> DoorType.UNKNOWN
            }
            val dx = startX + i * roomGap + if (east) 16 else 0
            val dz = startY + j * roomGap + if (east) 0 else 16
            val dRot = if (east) DoorRotation.VERTICAL else DoorRotation.HORIZONTAL
            val originTi = j * 6 + i
            val destTi = if (east) {
                if (i + 1 < 6) j * 6 + (i + 1) else -1
            } else {
                if (j + 1 < 6) (j + 1) * 6 + i else -1
            }
            val dKey = (dx.toLong() shl 32) xor (dz.toLong() and 0xFFFFFFFFL)
            val door = DungeonDoor(dx, dz, dType, dRot, opened = isOpen || dKey in prevOpenDoors, originTileIndex = originTi, destinationTileIndex = destTi)
            doors += door
            if (originTi in tiles.indices && tiles[originTi].door == null) {
                tiles[originTi].door = door
            }
        }
    }

    private fun inferShape(cells: IntArray): RoomShape = when (cells.size) {
        1 -> RoomShape.SHAPE_1X1
        2 -> RoomShape.SHAPE_1X2
        3 -> {
            val xs = cells.map { it / 6 }.distinct()
            val zs = cells.map { it % 6 }.distinct()
            if (xs.size == 1 || zs.size == 1) RoomShape.SHAPE_1X3 else RoomShape.SHAPE_L
        }
        4 -> {
            val xs = cells.map { it / 6 }
            val zs = cells.map { it % 6 }
            val spanX = (xs.maxOrNull() ?: 0) - (xs.minOrNull() ?: 0)
            val spanZ = (zs.maxOrNull() ?: 0) - (zs.minOrNull() ?: 0)
            if (spanX == 1 && spanZ == 1) RoomShape.SHAPE_2X2 else RoomShape.SHAPE_1X4
        }
        else -> RoomShape.UNKNOWN
    }

    fun preloadRoomCores() {}

    fun reset() {
        lastChanges = -1
        rooms.clear()
        doors.clear()
        for (t in tiles) { t.room = null; t.door = null }
    }
}

object WorldScan {
    fun getRoomCore(chunk: LevelChunk, pos: IVec2): Pair<Int, Int> {
        return 0 to 0
    }
}

// --- DungeonListener & DungeonUtils (backed by Freshgineer adm.line.*) ---

object DungeonListener {
    class DungeonStats {
        var secretsFound: Int get() = DungeonScore.secretsFound; set(_) {}
        var crypts: Int get() = DungeonScore.crypts; set(_) {}
        var deaths: Int get() = DungeonScore.deaths; set(_) {}
        var completedRooms: Int get() = DungeonScore.completedRooms; set(_) {}
        var totalRooms: Int get() = DungeonScore.totalRooms; set(_) {}
        var score: Int get() = DungeonScore.total; set(_) {}
        var batsKilled: Int = 0
        var numBatsKilled: Int get() = batsKilled; set(v) { batsKilled = v }
        var mimicKilled: Boolean get() = DungeonScore.mimicKilled; set(_) {}
        var princeKilled: Boolean get() = DungeonScore.princeKilled; set(_) {}
        var puzzleCount: Int
            get() = DungeonScore.puzzlesTotal.takeIf { it > 0 } ?: puzzles.size
            set(_) {}
        var secretPercentage: Float
            get() = DungeonScore.secretPercent.toFloat()
            set(_) {}
        var bloodDone: Boolean
            get() = Run.reached("blood") || Run.reached("watcher")
            set(_) {}
    }

    val dungeonStats = DungeonStats()
    val puzzles: MutableList<Puzzle> = CopyOnWriteArrayList()

    fun syncPuzzlesFromScore() {
        val map = DungeonScore.puzzleStates
        if (map.isEmpty()) {
            if (puzzles.isNotEmpty()) puzzles.clear()
            return
        }
        puzzles.clear()
        for ((name, state) in map) {
            val status = when (state) {
                1 -> PuzzleStatus.Completed
                -1 -> PuzzleStatus.Failed
                else -> PuzzleStatus.Incomplete
            }
            puzzles += Puzzle(displayName = name, status = status, roomName = name)
        }
    }
    val dungeonTeammates: List<DungeonPlayer> get() = DungeonUtils.dungeonTeammates
    val dungeonTeammatesNoSelf: List<DungeonPlayer> get() = DungeonUtils.dungeonTeammatesNoSelf
    val leapTeammates: List<DungeonPlayer> get() = DungeonUtils.leapTeammates
    @Volatile var leapedAt: Long = 0L

    fun getBatsKilled(): Int = dungeonStats.batsKilled
}

object DungeonUtils {
    val inDungeons: Boolean get() = Core.inDungeon
    val inBoss: Boolean get() = Core.inDungeon && Run.reached("boss")
    val inClear: Boolean get() = Core.inDungeon && !inBoss

    val floor: Floor? get() = Floor.fromCode(Run.floor)

    val secretCount: Int get() = DungeonScore.secretsFound
    val totalSecrets: Int
        get() {
            if (DungeonScore.secretPercent > 0.0 && DungeonScore.secretsFound > 0) {
                return kotlin.math.round(DungeonScore.secretsFound * 100.0 / DungeonScore.secretPercent).toInt()
            }
            DungeonScan.syncFromLine()
            return DungeonScan.rooms.sumOf { it.secrets }
        }
    val cryptCount: Int get() = DungeonScore.crypts
    val deathCount: Int get() = DungeonScore.deaths
    val score: Int get() = DungeonScore.total
    val mimicKilled: Boolean get() = DungeonScore.mimicKilled
    val princeKilled: Boolean get() = DungeonScore.princeKilled
    val isPaul: Boolean get() = DungeonScore.paulBonus
    val openWitherDoors: Int get() = Run.timeline.count { it.what == "door" }

    val puzzles: List<Puzzle> get() = DungeonListener.puzzles

    val passedRooms: Set<DungeonRoom>
        get() {
            DungeonScan.syncFromLine()
            return DungeonScan.rooms.toSet()
        }

    val currentRoom: DungeonRoom?
        get() {
            DungeonScan.syncFromLine()
            val px: Double
            val pz: Double
            if (adm.line.Pose.known) {
                px = adm.line.Pose.x
                pz = adm.line.Pose.z
            } else {
                val player = adm.ec.AdmMod.mc.player ?: return null
                px = player.x
                pz = player.z
            }
            val i = kotlin.math.floor((px - (DungeonScan.startX - 16)).toDouble() / DungeonScan.roomGap).toInt()
            val j = kotlin.math.floor((pz - (DungeonScan.startY - 16)).toDouble() / DungeonScan.roomGap).toInt()
            if (i !in 0..5 || j !in 0..5) return null
            return DungeonScan.tiles[j * 6 + i].room
        }

    private var cachedTeammatesTick = Int.MIN_VALUE
    private var cachedTeammatesPartySize = -1
    private var cachedTeammatesPlayersSize = -1
    private var cachedTeammates: List<DungeonPlayer> = emptyList()

    val dungeonTeammates: List<DungeonPlayer>
        get() {
            val tick = Core.serverTick
            val partySize = DungeonParty.members.size
            val levelPlayers = adm.ec.AdmMod.mc.level?.players()
            val playersSize = levelPlayers?.size ?: -1
            if (tick == cachedTeammatesTick && partySize == cachedTeammatesPartySize && playersSize == cachedTeammatesPlayersSize) {
                return cachedTeammates
            }
            val self = Core.youName
            val playersByName = levelPlayers?.associateBy { it.name.string.lowercase() }
            val result = DungeonParty.members.values.map { m ->
                val ent = playersByName?.get(m.name.lowercase())
                DungeonPlayer(
                    name = m.name,
                    clazz = DungeonClass.fromName(m.clazz),
                    clazzLvl = m.level,
                    isDead = m.dead,
                    yaw = ent?.yRot ?: 0f,
                    isSelf = self.isNotEmpty() && m.name.equals(self, ignoreCase = true),
                    entity = ent,
                )
            }
            cachedTeammatesTick = tick
            cachedTeammatesPartySize = partySize
            cachedTeammatesPlayersSize = playersSize
            cachedTeammates = result
            return result
        }

    val dungeonTeammatesNoSelf: List<DungeonPlayer>
        get() = dungeonTeammates.filterNot { it.isSelf }

    val currentDungeonPlayer: DungeonPlayer
        get() = dungeonTeammates.firstOrNull { it.isSelf } ?: DungeonPlayer(name = Core.youName, isSelf = true)

    fun getF7Phase(): M7Phases = when (Run.phase) {
        "maxor" -> M7Phases.P1
        "storm" -> M7Phases.P2
        "terms", "goldor" -> M7Phases.P3
        "necron" -> M7Phases.P4
        "dragons" -> M7Phases.P5
        else -> M7Phases.Unknown
    }

    val p3Section: Int get() = BossState.section
    val p3SectionDone: Int get() = BossState.sectionDone
    val p3SectionTotal: Int get() = BossState.sectionTotal
    val gateDestroyed: Boolean get() = BossState.gateDestroyed

    fun isFloor(vararg floors: Int): Boolean = floor?.floorNumber?.let { it in floors } == true
    val leapTeammates: List<DungeonPlayer> get() = dungeonTeammatesNoSelf
    var customLeapOrder: List<String> = emptyList()
    val currentRoomName: String get() = currentRoom?.name ?: "Unknown"
    val dungeonTime: String
        get() {
            val open = Run.timeline.firstOrNull { it.what == "open" } ?: return ""
            val end = Run.timeline.lastOrNull { it.what == "end" }
            val elapsedSec = ((end?.tick ?: Core.serverTick) - open.tick).coerceAtLeast(0) / 20
            return "%02d:%02d".format(elapsedSec / 60, elapsedSec % 60)
        }
    val puzzleCount: Int get() = DungeonListener.dungeonStats.puzzleCount
    val clockRunning: Boolean get() = Core.inDungeon && Run.reached("open") && !Run.over
    val neededSecretsAmount: Int get() = totalSecrets
    private val SECRET_ITEM_NAMES = setOf(
        "healing viii splash potion",
        "healing potion",
        "decoy",
        "dungeon chest key",
        "defuse kit",
        "inflatable jerry",
        "spirit leap",
        "trap",
        "training weights",
        "treasure talisman",
        "architect's first draft",
        "revive stone",
        "superboom tnt",
        "candycomb",
        "wither essence",
    )

    fun isSecretBat(entity: net.minecraft.world.entity.Entity?): Boolean {
        val bat = entity as? net.minecraft.world.entity.ambient.Bat ?: return false
        if (!inDungeons || bat.hasCustomName()) return false
        val maxHp = bat.maxHealth
        return maxHp == 100f || maxHp == 200f || maxHp == 6f
    }

    fun isSecretItem(stack: net.minecraft.world.item.ItemStack): Boolean {
        if (stack.isEmpty) return false
        val clean = stack.hoverName.string.noControlCodes.trim().lowercase()
        if (clean in SECRET_ITEM_NAMES) return true
        return SECRET_ITEM_NAMES.any { clean.endsWith(it) || clean.contains(it) }
    }
    fun calcScore(): Int = score
    fun calcScore(
        secrets: Int,
        totalSecrets: Int,
        required: Int,
        roomsDone: Int,
        totalRooms: Int,
        puzzlesLeft: Int = 0,
        deaths: Int = 0,
        bonus: Int = 0,
    ): Int {
        val secretPct = if (totalSecrets > 0 && required > 0) (secrets.toDouble() / totalSecrets.toDouble() * 100.0 / required.toDouble()).coerceIn(0.0, 1.0) else 0.0
        val skill = (20 + (if (totalRooms > 0) roomsDone.toDouble() / totalRooms.toDouble() * 80.0 else 0.0) - deaths * 2 - puzzlesLeft * 10).coerceIn(20.0, 100.0)
        val explore = (secretPct * 40.0 + (if (totalRooms > 0) roomsDone.toDouble() / totalRooms.toDouble() * 60.0 else 0.0)).coerceIn(0.0, 100.0)
        return (skill + explore + 100 + bonus).toInt()
    }

    fun getRelativeCoords(pos: IVec2, room: DungeonRoom): IVec2 {
        val bp = room.getRelativeCoords(net.minecraft.core.BlockPos(pos.x, 69, pos.z))
        return IVec2(bp.x, bp.z)
    }
}

// --- ActionBarListener & shared regex ---

val MORT_REGEX = Regex(".*")

object ActionBarListener {
    @Volatile var currentHealth: Int = 0
    @Volatile var maxHealth: Int = 0
    @Volatile var currentMana: Int = 0
    @Volatile var maxMana: Int = 0
    @Volatile var currentDefense: Int = 0
    @Volatile var overflowMana: Int = 0
    @Volatile var currentStack: Int = 0
    @Volatile var lastLine: String = ""
}

// --- PartyUtils ---

object PartyUtils {
    val members: List<String>
        get() = DungeonParty.members.keys.toList()

    val isInParty: Boolean get() = members.size > 1
    val partyLeader: String? get() = members.firstOrNull()

    fun isLeader(name: String): Boolean = members.firstOrNull()?.equals(name, ignoreCase = true) == true
}

// --- SplitsManager ---

data class SplitsGroup(
    val name: String,
    val splits: List<String>,
)

object SplitsManager {
    val dungeonSplits = SplitsGroup("Dungeon", listOf("Blood Open", "Watcher Clear", "Portal", "Boss Entry", "Clear"))
    val floor7SplitGroup = SplitsGroup("Floor 7", listOf("Maxor", "Storm", "Terminals", "Goldor", "Necron", "Dragons"))
    val kuudraSplitsGroup = SplitsGroup("Kuudra", listOf("Supplies", "Build", "Eaten", "Stun", "DPS"))
    val kuudraT5SplitsGroup = SplitsGroup("Kuudra T5", listOf("Supplies", "Build", "Eaten", "Stun", "DPS", "Skip"))

    fun currentSplits(): Map<String, Long> {
        val open = Run.timeline.firstOrNull { it.what == "open" } ?: return emptyMap()
        val out = LinkedHashMap<String, Long>()
        for (m in Run.timeline) {
            out[m.what] = (m.ms - open.ms).coerceAtLeast(0L)
        }
        return out
    }
}
