package adm.ec.skyblock

import adm.ec.events.core.on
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
    Galatea("Galatea"),
    BackwaterBayou("Backwater Bayou"),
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
        get() {
            simOverrideSkyblock?.let { return it }
            if (Core.serverType?.equals("SKYBLOCK", ignoreCase = true) == true) return true
            return runCatching {
                val obj = adm.ec.AdmMod.mc.level?.scoreboard?.getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR)
                    ?: return@runCatching false
                obj.displayName.string.noControlCodes.trim().startsWith("SKYBLOCK", ignoreCase = true)
            }.getOrDefault(false)
        }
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
        "foraging_2", "galatea" -> Island.Galatea
        "fishing_1", "bayou", "backwater_bayou" -> Island.BackwaterBayou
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
    var isViewable: Boolean = false
    var shouldShowName: Boolean = false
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
            val isEnt = rType == RoomType.ENTRANCE
            val dr = DungeonRoom(
                lr.kind.name,
                data,
                rot,
                checkmark = prev?.checkmark ?: if (isEnt) MapCheckmark.NONE else MapCheckmark.UNEXPLORED,
                isExplored = prev?.isExplored ?: isEnt,
            )
            if (prev != null) {
                dr.foundSecrets = prev.foundSecrets
                dr.walkedInto = prev.walkedInto
                dr.onMap = prev.onMap
                dr.isViewable = prev.isViewable
                dr.shouldShowName = prev.shouldShowName
            } else {
                dr.isViewable = isEnt
                dr.shouldShowName = isEnt
                dr.onMap = isEnt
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

    @Volatile var lastKnownClass: DungeonClass = DungeonClass.UNKNOWN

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
            val conn = adm.ec.AdmMod.mc.connection
            val onlineByName = conn?.onlinePlayers?.associateBy { it.profile.name.lowercase() }
            val result = DungeonParty.members.values.map { m ->
                val lower = m.name.lowercase()
                val ent = playersByName?.get(lower)
                val clazz = DungeonClass.fromName(m.clazz)
                val isSelf = self.isNotEmpty() && m.name.equals(self, ignoreCase = true)
                if (isSelf && clazz != DungeonClass.UNKNOWN && clazz != DungeonClass.EMPTY) {
                    lastKnownClass = clazz
                }
                val skin = (ent as? net.minecraft.client.player.AbstractClientPlayer)?.skin
                    ?: onlineByName?.get(lower)?.skin
                DungeonPlayer(
                    name = m.name,
                    clazz = clazz,
                    clazzLvl = m.level,
                    isDead = m.dead,
                    yaw = ent?.yRot ?: 0f,
                    isSelf = isSelf,
                    entity = ent,
                    playerSkin = skin,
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
    enum class Stat(val title: String) {
        HEALTH("Health"),
        DEFENSE("Defense"),
        MANA("Mana"),
        VITALITY("Vitality"),
        SECRETS("Secrets"),
        TRUE_DEFENSE("True Defense"),
        ARMOR_STACKS("Armor Stacks"),
        TERMINATOR("Terminator Stage"),
        SKILL_XP("Skill XP"),
        MANA_USE("Mana Use"),
        ESSENCE("Essence"),
        ABILITY("Ability Status"),
        DRILL_FUEL("Drill Fuel"),
        RIFT_TIME("Rift Time"),
        WATER("Water"),
        GECKO_COMBO("Gecko Combo"),
        AURORA_RUNE("Aurora Rune"),
        INVULNERABLE("Invulnerable"),
        COOKIE_BITS("Cookie Bits"),
        ZONE("Zone"),
    }

    data class Piece(val start: Int, val end: Int, val stat: Stat?)

    private const val SHOWN_MS = 3000L
    private const val SKYBLOCK_BAR_TTL_MS = 10_000L
    private const val STACK_ICONS = "⁑ᝐ⚶Ѫ҉"
    private val STATS = Stat.entries

    private val HEALTH_GLYPHS = charArrayOf('\uE010', '❤')
    private val MANA_GLYPHS = charArrayOf('\uE003', '✎')
    private val OVERFLOW_GLYPHS = charArrayOf('\uE017', 'ʬ')
    private val DEFENSE_GLYPHS = charArrayOf('\uE008', '❈')
    private val VITALITY_GLYPHS = charArrayOf('\uE028', '♨')
    private val TRUE_DEF_GLYPHS = charArrayOf('\uE027', '❂')
    private val ZONE_GLYPHS = charArrayOf('\uE067', '⏣')

    private val LEGACY_RGB = intArrayOf(
        0x000000, 0x0000AA, 0x00AA00, 0x00AAAA,
        0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
        0x555555, 0x5555FF, 0x55FF55, 0x55FFFF,
        0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF,
    )
    private const val LEGACY_CODES = "0123456789abcdef"

    @Volatile var currentHealth: Int = 0
        internal set
    @Volatile var maxHealth: Int = 0
        internal set
    @Volatile var currentMana: Int = 0
        internal set
    @Volatile var maxMana: Int = 0
        internal set
    @Volatile var currentDefense: Int = 0
        internal set
    @Volatile var overflowMana: Int = 0
        internal set
    @Volatile var currentSpeed: Int = 0
        internal set
    @Volatile var effectiveHP: Int = 0
        internal set
    @Volatile var currentVitality: Int = 0
        internal set
    @Volatile var maxVitality: Int = 0
        internal set
    @Volatile var isVitalityShown: Boolean = false
        internal set
    @Volatile var trueDefense: Int = 0
        internal set
    @Volatile var armorStacks: Int = 0
        internal set
    @Volatile var currentStack: Int = 0
        internal set
    @Volatile var terminatorStage: Int = 0
        internal set
    @Volatile var secretsFound: Int = 0
        internal set
    @Volatile var secretsTotal: Int = 0
        internal set
    @Volatile var lastLine: String = ""
        internal set
    @Volatile var lastSkyblockBarMs: Long = 0L
        internal set
    @Volatile var version: Int = 0
        internal set

    private val texts = arrayOfNulls<String>(STATS.size)
    private val seenAt = LongArray(STATS.size)
    @Volatile private var lastPieces: List<Piece> = emptyList()
    @Volatile private var lastPlain: String = ""

    fun text(stat: Stat): String? = texts[stat.ordinal]

    fun shown(stat: Stat, nowMs: Long = System.currentTimeMillis()): Boolean {
        val idx = stat.ordinal
        return texts[idx] != null && nowMs - seenAt[idx] < SHOWN_MS
    }

    fun hasRecentSkyblockBar(nowMs: Long = System.currentTimeMillis()): Boolean =
        lastSkyblockBarMs > 0L && nowMs - lastSkyblockBarMs < SKYBLOCK_BAR_TTL_MS

    fun reset() {
        currentHealth = 0
        maxHealth = 0
        currentMana = 0
        maxMana = 0
        currentDefense = 0
        overflowMana = 0
        currentSpeed = 0
        effectiveHP = 0
        currentVitality = 0
        maxVitality = 0
        isVitalityShown = false
        trueDefense = 0
        armorStacks = 0
        currentStack = 0
        terminatorStage = 0
        secretsFound = 0
        secretsTotal = 0
        lastLine = ""
        lastSkyblockBarMs = 0L
        texts.fill(null)
        seenAt.fill(0L)
        lastPieces = emptyList()
        lastPlain = ""
        version++
    }

    fun onWorldLoad() {
        seenAt.fill(0L)
        texts.fill(null)
        isVitalityShown = false
        lastPieces = emptyList()
        lastPlain = ""
        version++
    }

    fun updateSpeedFromPlayer(mc: net.minecraft.client.Minecraft) {
        val p = mc.player ?: return
        val attr = p.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)
        val raw = (attr?.baseValue ?: p.abilities.walkingSpeed.toDouble()) * 1000.0
        val next = kotlin.math.round(raw).toInt().coerceAtLeast(0)
        if (next != currentSpeed) {
            currentSpeed = next
            version++
        }
    }

    fun parseComponent(message: net.minecraft.network.chat.Component, nowMs: Long = System.currentTimeMillis()) {
        val plainSb = StringBuilder()
        val styledSb = StringBuilder()
        message.visit({ style, part ->
            if (part.isNotEmpty()) {
                plainSb.append(part)
                appendStyleCodes(styledSb, style)
                styledSb.append(part)
            }
            java.util.Optional.empty<Unit>()
        }, net.minecraft.network.chat.Style.EMPTY)
        val plain = plainSb.toString().noControlCodes
        if (plain.isEmpty()) return
        val styled = styledSb.toString()
        parsePlain(plain, styled, nowMs)
    }

    fun parsePlain(plain: String, styled: String = plain, nowMs: Long = System.currentTimeMillis()) {
        if (plain.isEmpty()) return
        val prevHp = currentHealth
        val prevMaxHp = maxHealth
        val prevMana = currentMana
        val prevMaxMana = maxMana
        val prevDef = currentDefense
        val prevOv = overflowMana
        val prevVit = currentVitality
        val prevMaxVit = maxVitality
        val prevVitShown = isVitalityShown
        val prevTrueDef = trueDefense
        val prevStacks = armorStacks
        val prevTerm = terminatorStage
        val prevSecF = secretsFound
        val prevSecT = secretsTotal

        val pieces = splitPieces(plain)
        val styledPieces = if (styled === plain || styled.noControlCodes == plain) {
            if (styled === plain) pieces else splitPieces(styled)
        } else {
            emptyList()
        }
        val cleanStyledOk = styledPieces.size == pieces.size

        var sawMana = false
        var sawOverflow = false
        var sawVitality = false
        var sawSkyblock = false
        var anyTextChanged = false
        val newPieces = ArrayList<Piece>(pieces.size)

        for (idx in pieces.indices) {
            val (start, end) = pieces[idx]
            val segPlain = plain.substring(start, end).trim()
            if (segPlain.isEmpty()) {
                newPieces += Piece(start, end, null)
                continue
            }
            val stat = classify(segPlain)
            newPieces += Piece(start, end, stat)
            if (stat == null) continue

            if (stat == Stat.HEALTH || stat == Stat.MANA || stat == Stat.DEFENSE || stat == Stat.VITALITY || stat == Stat.SECRETS) {
                sawSkyblock = true
            }
            seenAt[stat.ordinal] = nowMs
            val displayRaw = if (cleanStyledOk) {
                val (ss, se) = styledPieces[idx]
                styled.substring(ss, se).trim()
            } else {
                segPlain
            }
            if (texts[stat.ordinal] != displayRaw) {
                texts[stat.ordinal] = displayRaw
                anyTextChanged = true
            }

            when (stat) {
                Stat.HEALTH -> {
                    val slash = segPlain.indexOf('/')
                    if (slash >= 0) {
                        val cur = parseIntAt(segPlain, 0)
                        val max = parseIntAt(segPlain, slash + 1)
                        if (cur >= 0) currentHealth = cur
                        if (max >= 0) maxHealth = max
                    }
                }
                Stat.MANA -> {
                    val manaIdx = indexOfAny(segPlain, MANA_GLYPHS)
                    if (manaIdx >= 0) {
                        sawMana = true
                        val slash = segPlain.indexOf('/')
                        if (slash in 0 until manaIdx) {
                            val cur = parseIntAt(segPlain, 0)
                            val max = parseIntAt(segPlain, slash + 1)
                            if (cur >= 0) currentMana = cur
                            if (max >= 0) maxMana = max
                        }
                    }
                    val ovIdx = indexOfAny(segPlain, OVERFLOW_GLYPHS)
                    if (ovIdx >= 0) {
                        sawOverflow = true
                        val ovStart = findNumberStartBefore(segPlain, ovIdx)
                        val ov = if (ovStart >= 0) parseIntAt(segPlain, ovStart) else -1
                        if (ov >= 0) overflowMana = ov
                    }
                }
                Stat.DEFENSE -> {
                    val v = parseIntAt(segPlain, 0)
                    if (v >= 0) currentDefense = v
                }
                Stat.VITALITY -> {
                    sawVitality = true
                    val slash = segPlain.indexOf('/')
                    if (slash >= 0) {
                        val cur = parseIntAt(segPlain, 0)
                        val max = parseIntAt(segPlain, slash + 1)
                        if (cur >= 0) currentVitality = cur
                        if (max >= 0) maxVitality = max
                    } else {
                        val v = parseIntAt(segPlain, 0)
                        if (v >= 0) {
                            currentVitality = v
                            maxVitality = v
                        }
                    }
                }
                Stat.SECRETS -> {
                    val slash = segPlain.indexOf('/')
                    if (slash >= 0) {
                        val f = parseIntAt(segPlain, 0)
                        val t = parseIntAt(segPlain, slash + 1)
                        if (f >= 0) secretsFound = f
                        if (t >= 0) secretsTotal = t
                    }
                }
                Stat.TRUE_DEFENSE -> {
                    val v = parseIntAt(segPlain, 0)
                    if (v >= 0) trueDefense = v
                }
                Stat.ARMOR_STACKS -> {
                    val v = parseIntAt(segPlain, 0)
                    if (v >= 0) {
                        armorStacks = v
                        currentStack = v
                    }
                }
                Stat.TERMINATOR -> {
                    if (segPlain.length >= 2) terminatorStage = segPlain[1] - '0'
                }
                else -> {}
            }
        }

        if (sawMana && !sawOverflow) overflowMana = 0
        if (sawSkyblock) {
            lastSkyblockBarMs = nowMs
            isVitalityShown = sawVitality
            lastLine = plain
        }
        lastPlain = plain
        lastPieces = newPieces

        val nextEhp = if (maxHealth > 0) kotlin.math.round(currentHealth * (1.0 + currentDefense / 100.0)).toInt() else 0
        val prevEhp = effectiveHP
        effectiveHP = nextEhp

        if (anyTextChanged || prevHp != currentHealth || prevMaxHp != maxHealth ||
            prevMana != currentMana || prevMaxMana != maxMana || prevDef != currentDefense ||
            prevOv != overflowMana || prevVit != currentVitality || prevMaxVit != maxVitality ||
            prevVitShown != isVitalityShown || prevTrueDef != trueDefense || prevStacks != armorStacks ||
            prevTerm != terminatorStage || prevSecF != secretsFound || prevSecT != secretsTotal ||
            prevEhp != effectiveHP
        ) {
            version++
        }
    }

    fun extraStatRanges(plain: String, extraHideMask: Int): List<IntRange> {
        if (extraHideMask == 0) return emptyList()
        val pieces = if (plain == lastPlain) lastPieces else splitPieces(plain).map { (s, e) ->
            val seg = plain.substring(s, e).trim()
            Piece(s, e, if (seg.isEmpty()) null else classify(seg))
        }
        val out = ArrayList<IntRange>()
        for (p in pieces) {
            val st = p.stat ?: continue
            if (st < Stat.SECRETS) continue
            if ((extraHideMask and (1 shl st.ordinal)) != 0 && p.end > p.start) {
                out += p.start until p.end
            }
        }
        return out
    }

    private fun splitPieces(s: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>(8)
        val n = s.length
        var start = 0
        var i = 0
        while (i < n) {
            if (s[i] == ' ' && i + 1 < n && s[i + 1] == ' ') {
                if (i > start) out += start to i
                while (i < n && s[i] == ' ') i++
                start = i
            } else {
                i++
            }
        }
        if (start < n) out += start to n
        return out
    }

    private fun classify(p: String): Stat? {
        if (p.isEmpty()) return null
        val last = p[p.lastIndex]
        return when {
            indexOfAny(p, HEALTH_GLYPHS) >= 0 -> Stat.HEALTH
            indexOfAny(p, MANA_GLYPHS) >= 0 || indexOfAny(p, OVERFLOW_GLYPHS) >= 0 -> Stat.MANA
            indexOfAny(p, DEFENSE_GLYPHS) >= 0 -> Stat.DEFENSE
            indexOfAny(p, VITALITY_GLYPHS) >= 0 -> Stat.VITALITY
            indexOfAny(p, TRUE_DEF_GLYPHS) >= 0 -> Stat.TRUE_DEFENSE
            p.endsWith(" Secrets") -> Stat.SECRETS
            STACK_ICONS.indexOf(last) >= 0 -> Stat.ARMOR_STACKS
            p == "T1" || p == "T2" || p == "T3!" -> Stat.TERMINATOR
            p.startsWith("CASTING") || p == "CANCELLED" || p.startsWith("NOT ENOUGH ") -> Stat.ABILITY
            p[0] == '+' && p.endsWith(" Essence") -> Stat.ESSENCE
            p.endsWith(" Bits from Cookie Buff!") -> Stat.COOKIE_BITS
            p[0] == '-' && last == ')' && p.contains(" Mana (") -> Stat.MANA_USE
            p[0] == '+' && last == ')' -> Stat.SKILL_XP
            p.endsWith(" Drill Fuel") -> Stat.DRILL_FUEL
            p.endsWith(" Left") -> Stat.RIFT_TIME
            p.endsWith(" Water") -> Stat.WATER
            p[0] == '[' && last == ']' -> Stat.GECKO_COMBO
            p == "Defender" || p == "Virtuoso" || p == "Mediator" -> Stat.AURORA_RUNE
            p.endsWith("INVULNERABLE") -> Stat.INVULNERABLE
            p[0] == ZONE_GLYPHS[0] || p[0] == ZONE_GLYPHS[1] -> Stat.ZONE
            else -> null
        }
    }

    private fun indexOfAny(s: String, chars: CharArray): Int {
        for (i in s.indices) {
            val c = s[i]
            for (g in chars) if (c == g) return i
        }
        return -1
    }

    private fun findNumberStartBefore(s: String, iconIdx: Int): Int {
        var i = iconIdx - 1
        while (i >= 0 && s[i] == ' ') i--
        val end = i
        while (i >= 0 && (s[i] in '0'..'9' || s[i] == ',')) i--
        return if (end > i) i + 1 else -1
    }

    private fun parseIntAt(s: String, from: Int): Int {
        var i = from
        while (i < s.length && (s[i] == ' ' || s[i] == '+')) i++
        var v = 0L
        var any = false
        while (i < s.length) {
            val c = s[i]
            if (c in '0'..'9') {
                if (v < Int.MAX_VALUE) v = v * 10L + (c - '0')
                any = true
            } else if (c != ',') {
                break
            }
            i++
        }
        return if (any) v.coerceAtMost(Int.MAX_VALUE.toLong()).toInt() else -1
    }

    private fun appendStyleCodes(sb: StringBuilder, style: net.minecraft.network.chat.Style) {
        val tc = style.color
        if (tc != null) {
            val code = nearestLegacyCode(tc.value)
            sb.append('§').append(code)
        }
        if (style.isBold) sb.append("§l")
        if (style.isItalic) sb.append("§o")
        if (style.isUnderlined) sb.append("§n")
        if (style.isStrikethrough) sb.append("§m")
    }

    private fun nearestLegacyCode(rgb: Int): Char {
        val r = (rgb shr 16) and 0xFF
        val g = (rgb shr 8) and 0xFF
        val b = rgb and 0xFF
        var best = 15
        var bestDist = Int.MAX_VALUE
        for (i in LEGACY_RGB.indices) {
            val c = LEGACY_RGB[i]
            val dr = r - ((c shr 16) and 0xFF)
            val dg = g - ((c shr 8) and 0xFF)
            val db = b - (c and 0xFF)
            val d = dr * dr + dg * dg + db * db
            if (d < bestDist) {
                bestDist = d
                best = i
                if (d == 0) break
            }
        }
        return LEGACY_CODES[best]
    }
}

// --- PartyUtils ---

object PartyUtils {
    private val RANK_PREFIX_RE = Regex("""^\[[^]]+]\s*""")
    private val JOINED_OTHER_RE = Regex("""^(?:\[[^]]+]\s+)?(\w{1,16}) joined the party\.$""")
    private val JOINED_SELF_RE = Regex("""^You have joined (?:\[[^]]+]\s+)?(\w{1,16})'s party!$""")
    private val PARTY_WITH_RE = Regex("""^You'll be partying with:\s*(.+)$""")
    private val PARTY_LIST_RE = Regex("""^Party (?:Leader|Moderators|Members):\s*(.+)$""")
    private val LEFT_OTHER_RE = Regex("""^(?:\[[^]]+]\s+)?(\w{1,16}) has (?:left|been removed from) the party\.$""")
    private val TRANSFER_RE = Regex("""^The party was transferred to (?:\[[^]]+]\s+)?(\w{1,16}) (?:by|because)""")
    private val PF_JOIN_RE = Regex("""^Party Finder > (\w{1,16}) joined the dungeon group!""")
    private val CLASS_SELECT_RE = Regex("""selected the (Archer|Berserk|Healer|Mage|Tank) Dungeon Class""", RegexOption.IGNORE_CASE)

    private val lock = Any()
    private val trackedMembers = LinkedHashSet<String>()
    @Volatile private var trackedLeader: String? = null
    @Volatile private var packetInParty: Boolean = false
    @Volatile private var packetMemberCount: Int = 0
    @Volatile private var installed: Boolean = false

    val members: List<String>
        get() = synchronized(lock) {
            if (trackedMembers.isNotEmpty()) return@synchronized trackedMembers.toList()
            DungeonParty.members.keys.toList()
        }

    val memberCount: Int
        get() = synchronized(lock) {
            maxOf(trackedMembers.size, packetMemberCount, if (Core.inDungeon) DungeonParty.members.size else 0)
        }

    val isInParty: Boolean
        get() = packetInParty || memberCount > 1

    val partyLeader: String?
        get() = trackedLeader ?: synchronized(lock) { trackedMembers.firstOrNull() } ?: DungeonParty.members.keys.firstOrNull()

    fun isLeader(name: String): Boolean = partyLeader?.equals(name, ignoreCase = true) == true

    fun init() {
        if (installed) return
        installed = true
        adm.ec.events.core.EventBus.subscribeOwner(this)
        on<adm.ec.events.MessageEvent.Chat> {
            handleChat(text)
        }
    }

    internal fun reset() {
        synchronized(lock) {
            trackedMembers.clear()
        }
        trackedLeader = null
        packetInParty = false
        packetMemberCount = 0
    }

    private fun selfName(): String =
        Core.youName.ifEmpty { runCatching { adm.ec.AdmMod.mc.user.name }.getOrDefault("") }

    private fun cleanName(raw: String): String =
        raw.trim().replace(RANK_PREFIX_RE, "").trim().takeWhile { it.isLetterOrDigit() || it == '_' }

    internal fun handleChat(raw: String, postEvents: Boolean = true) {
        val clean = raw.noControlCodes.trim()
        if (clean.isEmpty()) return

        CLASS_SELECT_RE.find(clean)?.groupValues?.get(1)?.let { cls ->
            val parsed = DungeonClass.fromName(cls)
            if (parsed != DungeonClass.UNKNOWN) DungeonUtils.lastKnownClass = parsed
        }

        val self = selfName()

        JOINED_SELF_RE.matchEntire(clean)?.let { m ->
            val leader = m.groupValues[1]
            synchronized(lock) {
                trackedMembers.clear()
                trackedMembers.add(leader)
                if (self.isNotEmpty()) trackedMembers.add(self)
                packetMemberCount = maxOf(packetMemberCount, trackedMembers.size)
            }
            trackedLeader = leader
            packetInParty = true
            adm.line.Hypixel.requestPartyInfo(force = true)
            return
        }

        PARTY_WITH_RE.matchEntire(clean)?.let { m ->
            val others = m.groupValues[1].split(',').mapNotNull { part ->
                cleanName(part).takeIf { it.isNotEmpty() }
            }
            synchronized(lock) {
                trackedLeader?.let { trackedMembers.add(it) }
                for (o in others) {
                    if (trackedMembers.none { it.equals(o, ignoreCase = true) }) trackedMembers.add(o)
                }
                if (self.isNotEmpty() && trackedMembers.none { it.equals(self, ignoreCase = true) }) {
                    trackedMembers.add(self)
                }
                val expectedTotal = (others.size + 1).coerceIn(1, 5)
                packetMemberCount = maxOf(packetMemberCount, trackedMembers.size, expectedTotal)
            }
            packetInParty = trackedMembers.size > 1 || others.isNotEmpty()
            adm.line.Hypixel.requestPartyInfo()
            return
        }

        PARTY_LIST_RE.matchEntire(clean)?.let { m ->
            val isLeaderLine = clean.startsWith("Party Leader:")
            val names = m.groupValues[1].split('●').mapNotNull { part ->
                cleanName(part).takeIf { it.isNotEmpty() }
            }
            synchronized(lock) {
                if (isLeaderLine && names.isNotEmpty()) {
                    trackedLeader = names.first()
                }
                for (n in names) {
                    if (trackedMembers.none { it.equals(n, ignoreCase = true) }) trackedMembers.add(n)
                }
                packetMemberCount = maxOf(packetMemberCount, trackedMembers.size)
            }
            packetInParty = true
            return
        }

        JOINED_OTHER_RE.matchEntire(clean)?.let { m ->
            val name = m.groupValues[1]
            synchronized(lock) {
                if (self.isNotEmpty() && trackedMembers.none { it.equals(self, ignoreCase = true) }) {
                    trackedMembers.add(self)
                    if (trackedLeader == null) trackedLeader = self
                }
                if (trackedMembers.none { it.equals(name, ignoreCase = true) }) trackedMembers.add(name)
                packetMemberCount = maxOf(packetMemberCount, trackedMembers.size)
            }
            packetInParty = true
            return
        }

        PF_JOIN_RE.find(clean)?.let { m ->
            val name = m.groupValues[1]
            synchronized(lock) {
                if (self.isNotEmpty() && trackedMembers.none { it.equals(self, ignoreCase = true) }) {
                    trackedMembers.add(self)
                }
                if (trackedMembers.none { it.equals(name, ignoreCase = true) }) trackedMembers.add(name)
                packetMemberCount = maxOf(packetMemberCount, trackedMembers.size)
            }
            packetInParty = true
            adm.line.Hypixel.requestPartyInfo()
            return
        }

        TRANSFER_RE.find(clean)?.let { m ->
            val newLeader = m.groupValues[1]
            trackedLeader = newLeader
            synchronized(lock) {
                if (trackedMembers.none { it.equals(newLeader, ignoreCase = true) }) trackedMembers.add(newLeader)
            }
            return
        }

        LEFT_OTHER_RE.matchEntire(clean)?.let { m ->
            val name = m.groupValues[1]
            synchronized(lock) {
                trackedMembers.removeIf { it.equals(name, ignoreCase = true) }
                packetMemberCount = trackedMembers.size
            }
            adm.line.Hypixel.requestPartyInfo()
            if (postEvents) {
                runCatching { adm.ec.events.PartyEvent.Leave(name).postAndCatch() }
            }
            return
        }

        if (clean.equals("You left the party.", ignoreCase = true) ||
            clean.contains("You have been kicked from the party", ignoreCase = true) ||
            clean.contains("has disbanded the party!", ignoreCase = true) ||
            clean.contains("The party was disbanded", ignoreCase = true)
        ) {
            reset()
            if (postEvents) {
                runCatching { adm.ec.events.PartyEvent.Leave(self).postAndCatch() }
            }
        }
    }

    fun onPartyInfo(inParty: Boolean, leaderName: String?, memberNames: Collection<String>, totalCount: Int = memberNames.size) {
        if (!inParty) {
            reset()
            adm.ec.features.dungeon.BetterPartyFinder.syncPartySizeFromApi(0)
            return
        }
        packetInParty = true
        val resolvedCount = totalCount.coerceAtLeast(memberNames.size)
        packetMemberCount = resolvedCount
        if (!leaderName.isNullOrBlank()) trackedLeader = leaderName
        if (memberNames.isNotEmpty()) {
            synchronized(lock) {
                trackedMembers.clear()
                trackedMembers.addAll(memberNames)
            }
        }
        adm.ec.features.dungeon.BetterPartyFinder.syncPartySizeFromApi(resolvedCount)
    }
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
