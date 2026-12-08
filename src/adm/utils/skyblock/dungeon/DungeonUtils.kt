package com.adm.utils.skyblock.dungeon

import com.adm.AdmMod.mc; import com.adm.AdmMod.scope; import com.adm.events.*; import com.adm.events.core.*
import com.adm.features.impl.dungeon.*; import com.adm.features.impl.dungeon.LeapMenu.coreSorting
import com.adm.features.impl.dungeon.map.DungeonScan; import com.adm.features.impl.dungeon.map.WorldScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom; import com.adm.utils.*
import com.adm.utils.network.WebUtils.hasBonusPaulScore; import com.adm.utils.skyblock.Island; import com.adm.utils.skyblock.LocationUtils
import kotlinx.coroutines.Dispatchers; import kotlinx.coroutines.launch
import net.minecraft.core.BlockPos; import net.minecraft.network.protocol.game.*
import net.minecraft.world.entity.EntityTypes; import net.minecraft.world.entity.monster.zombie.Zombie
import net.minecraft.world.entity.player.Player; import net.minecraft.world.entity.player.PlayerSkin
import net.minecraft.world.level.block.*; import net.minecraft.world.level.block.entity.SkullBlockEntity; import net.minecraft.world.level.block.state.BlockState
import kotlin.jvm.optionals.getOrNull; import kotlin.math.*

data class DungeonPlayer(
    val name: String, var clazz: DungeonClass, var clazzLvl: Int, val playerSkin: PlayerSkin?,
    var entity: Player? = null, var isDead: Boolean = false, var deaths: Int = 0, var mapPos: IVec2 = IVec2(0, 0), var yaw: Float = 0f,
) { val renderYaw get() = entity?.getYRot(mc.deltaTracker.getGameTimeDeltaPartialTick(true)) ?: yaw }

enum class Puzzle(val displayName: String, val timeToBeat: Int, var status: PuzzleStatus? = null, var player: String? = null) {
    UNKNOWN("???", 0), BLAZE("Higher Or Lower", 6), BEAMS("Creeper Beams", 6), WEIRDOS("Three Weirdos", 2),
    TTT("Tic Tac Toe", 0), WATER_BOARD("Water Board", 10), TP_MAZE("Teleport Maze", 6), BOULDER("Boulder", 6),
    ICE_FILL("Ice Fill", 10), ICE_PATH("Ice Path", 0), QUIZ("Quiz", 10);
}
enum class PuzzleStatus { Completed, Failed, Incomplete }
enum class DungeonClass(val defaultQuadrant: Int, var priority: Int) {
    ARCHER(0, 2), BERSERK(1, 0), HEALER(2, 2), MAGE(3, 2), TANK(3, 1), EMPTY(0, 0);
    val color: Color get() = ClassColors.color(this); val colorCode: Char get() = ClassColors.code(this); val hexCode: String get() = ClassColors.hexCode(this)
}
enum class Blessing(var regex: Regex, val displayString: String, var current: Int = 0) {
    POWER(Regex("Blessing of Power (X{0,3}(IX|IV|V?I{0,3}))"), "Power"), LIFE(Regex("Blessing of Life (X{0,3}(IX|IV|V?I{0,3}))"), "Life"),
    WISDOM(Regex("Blessing of Wisdom (X{0,3}(IX|IV|V?I{0,3}))"), "Wisdom"), STONE(Regex("Blessing of Stone (X{0,3}(IX|IV|V?I{0,3}))"), "Stone"),
    TIME(Regex("Blessing of Time (V)"), "Time");
    fun reset() { current = 0 }
}
enum class Floor(val requiredPercentage: Float = 1f) {
    E(0.3f), F1(0.3f), F2(0.4f), F3(0.5f), F4(0.6f), F5(0.7f), F6(0.85f), F7, M1, M2, M3, M4, M5, M6, M7;
    inline val floorNumber: Int get() = when (this) { E -> 0; F1, M1 -> 1; F2, M2 -> 2; F3, M3 -> 3; F4, M4 -> 4; F5, M5 -> 5; F6, M6 -> 6; F7, M7 -> 7 }
    inline val isMM: Boolean get() = ordinal >= M1.ordinal
}
enum class M7Phases(val displayName: String) { P1("P1"), P2("P2"), P3("P3"), P4("P4"), P5("P5"), Unknown("Unknown") }

object DungeonListener {
    var dungeonTeammates: ArrayList<DungeonPlayer> = ArrayList(5); var dungeonTeammatesNoSelf: List<DungeonPlayer> = ArrayList(4); var leapTeammates: List<DungeonPlayer> = ArrayList(4)
    private var watcherTick = -1; private var bossTick = -1; private var roomsTick = -100; private var clearedTick = -100; private var bossRoomCounted = false
    var roomTotal = 0; private set; val scoreRooms: Int get() = dungeonStats.completedRooms + (if (dungeonStats.bloodDone) 0 else 1) + (if (bossRoomCounted) 0 else 1)
    var dungeonStats = DungeonStats(); var puzzles = ArrayList<Puzzle>(); var floor: Floor? = null; var inBoss = false; var paul = false

    private fun getBoss() = mc.player?.run { when (floor?.floorNumber) { 1 -> x > -71 && z > -39; in 2..4 -> x > -39 && z > -39; in 5..6 -> x > -39 && z > -7; 7 -> x > -7 && z > -7; else -> false } } == true

    init {
        on<TickEvent.End> {
            if (!DungeonUtils.inDungeons) return@on
            if (inBoss && !bossRoomCounted && ServerUtils.serverTicks - bossTick >= 40) { bossRoomCounted = true; dungeonStats.bloodDone = true; DungeonUtils.updateScore() }
            val newInBoss = getBoss(); if (newInBoss == inBoss) return@on
            inBoss = newInBoss; if (newInBoss && bossTick < 0) bossTick = ServerUtils.serverTicks; DungeonUtils.updateScore(); SubscribeWhile.changed()
        }
        on<LevelEvent.Load> {
            Blessing.entries.forEach { it.reset() }; dungeonTeammatesNoSelf = emptyList(); dungeonStats = DungeonStats()
            watcherTick = -1; bossTick = -1; roomsTick = -100; clearedTick = -100; bossRoomCounted = false; roomTotal = 0
            leapTeammates = emptyList(); dungeonTeammates.clear(); puzzles.clear(); Puzzle.entries.forEach { it.status = null; it.player = null }
            inBoss = false; floor = null; paul = false; DungeonUtils.updateScore(); SubscribeWhile.changed()
        }
        on<RoomEnterEvent> { dungeonStats.knownSecrets = DungeonScan.rooms.sumOf { if (it.walkedInto) it.data?.maxSecrets ?: 0 else 0 } }
        onReceive<ClientboundPlayerInfoUpdatePacket> {
            if (!DungeonUtils.inDungeons) return@onReceive
            val tab = entries().mapNotNull { it.displayName?.string }.ifEmpty { return@onReceive }
            mc.execute {
                if (!DungeonUtils.inDungeons) return@execute
                updateDungeonTeammates(tab); val rooms = dungeonStats.completedRooms; updateDungeonStats(tab)
                if (dungeonStats.completedRooms != rooms) {
                    roomsTick = ServerUtils.serverTicks
                    if (dungeonStats.completedRooms > rooms) { if (inBoss) { bossRoomCounted = true; dungeonStats.bloodDone = true } else if (watcherTick >= 0 && roomsTick - watcherTick >= 60) dungeonStats.bloodDone = true }
                    updateRoomTotal()
                }
                getDungeonPuzzles(tab); DungeonUtils.updateScore()
            }
        }
        onReceive<ClientboundSetPlayerTeamPacket> {
            val text = parameters.getOrNull()?.let { (it.playerPrefix.string + it.playerSuffix.string).noControlCodes } ?: return@onReceive
            mc.execute {
                if (floor == null && text.contains("The Catacombs (")) floorRegex.find(text)?.groupValues?.get(1)?.let {
                    scope.launch(Dispatchers.IO) { paul = hasBonusPaulScore() }; Floor.valueOf(it).let { f -> floor = f; FloorEnterEvent(f).postAndCatch() }
                }
                if (!DungeonUtils.inDungeons) return@execute
                if (text.startsWith("Cleared: ")) clearedRegex.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let {
                    if (dungeonStats.percentCleared != it) { dungeonStats.percentCleared = it; clearedTick = ServerUtils.serverTicks; updateRoomTotal() }; DungeonUtils.updateScore()
                } else if (text.startsWith(" Time: ")) dungeonStats.elapsedTime = timeRegex.find(text)?.groupValues?.get(1) ?: dungeonStats.elapsedTime
            }
        }
        onReceive<ClientboundTabListPacket> {
            if (!DungeonUtils.inDungeons) return@onReceive
            val text = footer.string; Blessing.entries.forEach { b -> b.regex.find(text)?.let { b.current = romanToInt(it.groupValues[1]) } }
        }
        on<MessageEvent.Chat> {
            if (!DungeonUtils.inDungeons) return@on
            if (message.startsWith("[BOSS] The Watcher: You have proven yourself") && expectingBloodRegex.matches(message) && watcherTick < 0) watcherTick = ServerUtils.serverTicks
            if (message.contains(" opened a ")) doorOpenRegex.find(message)?.let { dungeonStats.doorOpener = it.groupValues[1] }
            if (message.contains(" and became a ghost")) deathRegex.find(message)?.let { m -> dungeonTeammates.find { it.name == (m.groupValues[1].takeUnless { n -> n == "You" } ?: mc.player?.name?.string) }?.let { it.deaths++ } }
            if (!dungeonStats.mimicKilled && DungeonUtils.isFloor(6, 7) && message.contains("You charmed a Mimic")) { dungeonStats.mimicKilled = true; DungeonUtils.updateScore(); Mimic.announceMimic() }
            if (!dungeonStats.princeKilled && DungeonUtils.inClear && (message == "A Prince falls. +1 Bonus Score" || message.contains("You charmed the Prince"))) { dungeonStats.princeKilled = true; DungeonUtils.updateScore(); Mimic.announcePrince() }
            if (!message.startsWith("Party > ")) return@on
            val m = partyMessageRegex.find(message) ?: return@on
            when (m.groupValues[2].lowercase()) {
                "mimic killed", "mimic slain", "mimic killed!", "mimic dead", "mimic dead!" -> if (DungeonUtils.isFloor(6, 7)) dungeonStats.mimicKilled = true
                "prince killed", "prince slain", "prince killed!", "prince dead", "prince dead!" -> dungeonStats.princeKilled = true
                "bat killed", "bat slain", "bat killed!", "bat dead", "bat dead!" -> if (!Mimic.ownBatCall(m.groupValues[1])) dungeonStats.batKillers.add(m.groupValues[1])
                "blaze done!", "blaze done", "blaze puzzle solved!" -> puzzles.find { it == Puzzle.BLAZE }?.status = PuzzleStatus.Completed
                else -> return@on
            }
            DungeonUtils.updateScore()
        }
        on<EntityEvent.Event> { if (id == 3.toByte() && !dungeonStats.mimicKilled && DungeonUtils.isFloor(6, 7) && DungeonUtils.inClear && (entity as? Zombie)?.isBaby == true) { dungeonStats.mimicKilled = true; DungeonUtils.updateScore(); Mimic.announceMimic() } }
        on<EntityEvent.Remove> { DungeonUtils.dungeonTeammates.forEach { if (entity.id == it.entity?.id) it.entity = null } }
        on<EntityEvent.Add> { if (entity.type == EntityTypes.PLAYER && entity.uuid.version() != 4 && DungeonUtils.inDungeons) DungeonUtils.dungeonTeammates.find { it.entity == null && it.name == entity.name.string }?.entity = entity as? Player }
    }

    private fun updateRoomTotal() { val done = dungeonStats.completedRooms; val cleared = dungeonStats.percentCleared; if (done != 0 && cleared != 0 && abs(roomsTick - clearedTick) <= 1) roomTotal = floor(done / (cleared * 0.01).toFloat() + 0.4).toInt() }

    private fun getDungeonPuzzles(tabList: List<String>) {
        for (entry in tabList) {
            val (name, status, player) = puzzleRegex.find(entry)?.destructured ?: continue
            val puzzle = Puzzle.entries.find { it.displayName == name }?.takeIf { it != Puzzle.UNKNOWN } ?: continue
            if (puzzle !in puzzles) puzzles.add(puzzle); if (player.isNotEmpty()) puzzle.player = player
            puzzle.status = when (status) { "✖" -> PuzzleStatus.Failed; "✔" -> PuzzleStatus.Completed; "✦" -> PuzzleStatus.Incomplete; else -> continue }
        }
    }

    private fun updateDungeonStats(text: List<String>) = with(dungeonStats) {
        fun num(e: String, r: Regex) = r.find(e)?.groupValues?.get(1)?.toIntOrNull()
        for (e in text) when {
            e.startsWith(" Secrets Found: ") -> if (e.endsWith('%')) secretPercentRegex.find(e)?.groupValues?.get(1)?.toFloatOrNull()?.let { secretsPercent = it } else num(e, secretCountRegex)?.let { secretsFound = it }
            e.startsWith(" Completed Rooms: ") -> num(e, completedRoomsRegex)?.let { completedRooms = it }
            e.startsWith(" Opened Rooms: ") -> num(e, openedRoomsRegex)?.let { openedRooms = it }
            e.startsWith("Puzzles: (") -> num(e, puzzleCountRegex)?.let { puzzleCount = it }
            e.startsWith("Team Deaths: ") -> num(e, deathsRegex)?.let { deaths = it }
            e.startsWith(" Crypts: ") -> num(e, cryptRegex)?.let { crypts = it }
            e.startsWith(" Time: ") -> timeRegex.find(e)?.groupValues?.get(1)?.let { elapsedTime = it }
        }
    }

    private fun updateDungeonTeammates(tabList: List<String>) = mc.execute {
        dungeonTeammates = DungeonUtils.getDungeonTeammates(dungeonTeammates, tabList)
        val me = mc.player?.name?.string; dungeonTeammatesNoSelf = dungeonTeammates.filter { it.name != me }
        leapTeammates = when (LeapMenu.type) {
            LeapMenu.Sorting.DEFAULT -> coreSorting(dungeonTeammatesNoSelf.sortedBy { it.clazz.priority }).toList()
            LeapMenu.Sorting.CLASS -> dungeonTeammatesNoSelf.sortedWith(compareBy({ it.clazz.ordinal }, { it.name }))
            LeapMenu.Sorting.NAME -> dungeonTeammatesNoSelf.sortedBy { it.name }
            LeapMenu.Sorting.CUSTOM -> dungeonTeammatesNoSelf.sortedBy { DungeonUtils.customLeapOrder.indexOf(it.name.lowercase()).takeIf { i -> i != -1 } ?: Int.MAX_VALUE }
            LeapMenu.Sorting.NONE -> dungeonTeammatesNoSelf
        }
    }

    private val puzzleRegex = Regex("^ (\\w+(?: \\w+)*|\\?\\?\\?): \\[([✖✔✦])] ?(?:\\((\\w+)\\))?$")
    private val expectingBloodRegex = Regex("^\\[BOSS] The Watcher: You have proven yourself. You may pass.")
    private val doorOpenRegex = Regex("^(?:\\[\\w+] )?(\\w+) opened a (?:WITHER|Blood) door!")
    private val secretPercentRegex = Regex("^ Secrets Found: ([\\d.]+)%$"); private val deathRegex = Regex("☠ (\\w{1,16}) .* and became a ghost\\.")
    private val timeRegex = Regex("^ Time: ((?:\\d+h ?)?(?:\\d+m ?)?\\d+s)$"); private val completedRoomsRegex = Regex("^ Completed Rooms: (\\d+)$")
    private val clearedRegex = Regex("^Cleared: (\\d+)% \\(\\d+\\)$"); private val secretCountRegex = Regex("^ Secrets Found: (\\d+)$")
    private val openedRoomsRegex = Regex("^ Opened Rooms: (\\d+)$"); private val floorRegex = Regex("The Catacombs \\((\\w+)\\)$")
    private val partyMessageRegex = Regex("^Party > (?:\\[[^]]+] )*(\\w{1,16}): (.+)$"); private val puzzleCountRegex = Regex("^Puzzles: \\((\\d+)\\)$")
    private val deathsRegex = Regex("^Team Deaths: (\\d+)$"); private val cryptRegex = Regex("^ Crypts: (\\d+)$")

    data class DungeonStats(
        var secretsFound: Int = 0, var secretsPercent: Float = 0f, var knownSecrets: Int = 0, var crypts: Int = 0, var openedRooms: Int = 0,
        var completedRooms: Int = 0, var deaths: Int = 0, var percentCleared: Int = 0, var elapsedTime: String = "0s",
        private var _mimicKilled: Boolean = false, var princeKilled: Boolean = false, val batKillers: MutableSet<String> = mutableSetOf(),
        var batKilled: Boolean = false, var doorOpener: String = "Unknown", var bloodDone: Boolean = false, var puzzleCount: Int = 0,
    ) {
        val numBatsKilled: Int get() = maxOf(batKillers.size, if (batKilled) 1 else 0)
        var mimicKilled: Boolean get() = _mimicKilled; set(value) { if (value && !DungeonUtils.isFloor(6, 7)) error("Attempted to set mimicKilled = true on floor that has no mimic"); _mimicKilled = value }
    }
}

object DungeonUtils {
    inline val inDungeons: Boolean get() = LocationUtils.isCurrentArea(Island.Dungeon)
    inline val inClear: Boolean get() = inDungeons && !inBoss; inline val inBoss: Boolean get() = DungeonListener.inBoss; inline val floor: Floor? get() = DungeonListener.floor
    inline val secretCount: Int get() = DungeonListener.dungeonStats.secretsFound; inline val knownSecrets: Int get() = DungeonListener.dungeonStats.knownSecrets
    inline val secretPercentage: Float get() = DungeonListener.dungeonStats.secretsPercent
    inline val totalSecrets: Int get() = if (secretCount == 0 || secretPercentage == 0f) 0 else floor(100 / secretPercentage * secretCount + 0.5).toInt()
    inline val deathCount: Int get() = DungeonListener.dungeonStats.deaths; inline val cryptCount: Int get() = DungeonListener.dungeonStats.crypts
    inline val percentCleared: Int get() = DungeonListener.dungeonStats.percentCleared; inline val totalRooms: Int get() = DungeonListener.roomTotal
    inline val puzzles: List<Puzzle> get() = DungeonListener.puzzles.toList(); inline val puzzleCount: Int get() = DungeonListener.dungeonStats.puzzleCount
    inline val dungeonTime: String get() = DungeonListener.dungeonStats.elapsedTime; val clockRunning: Boolean get() = dungeonTime.any { it in '1'..'9' }
    inline val currentRoomName: String get() = WorldScan.currentRoom?.data?.name ?: "Unknown"
    inline val dungeonTeammates: List<DungeonPlayer> get() = DungeonListener.dungeonTeammates
    inline val dungeonTeammatesNoSelf: List<DungeonPlayer> get() = DungeonListener.dungeonTeammatesNoSelf
    inline val leapTeammates: List<DungeonPlayer> get() = DungeonListener.leapTeammates
    inline val currentDungeonPlayer: DungeonPlayer get() = mc.player?.name?.string.let { me -> dungeonTeammates.find { it.name == me } ?: DungeonPlayer(me ?: "Unknown", DungeonClass.EMPTY, 0, null) }
    inline val doorOpener: String get() = DungeonListener.dungeonStats.doorOpener; inline val mimicKilled: Boolean get() = DungeonListener.dungeonStats.mimicKilled
    inline val princeKilled: Boolean get() = DungeonListener.dungeonStats.princeKilled; inline val batKilled: Boolean get() = DungeonListener.dungeonStats.batKilled
    inline val numBatsKilled: Int get() = DungeonListener.dungeonStats.numBatsKilled; inline val currentRoom: DungeonRoom? get() = WorldScan.currentRoom
    var paulOverride: Boolean? = null; inline val isPaul: Boolean get() = paulOverride ?: DungeonListener.paul
    inline val getBonusScore: Int get() = cryptCount.coerceAtMost(5) + (if (mimicKilled) 2 else 0) + (if (princeKilled) 1 else 0) + numBatsKilled + (if (isPaul) 10 else 0)
    inline val bloodDone: Boolean get() = DungeonListener.dungeonStats.bloodDone; var score = 0; private set

    fun deathPenalty(deaths: Int) = (deaths * 2 - 1).coerceAtLeast(0)
    fun calcScore(secrets: Int, totalSecrets: Int, required: Float?, rooms: Int, totalRooms: Int, puzzlesLeft: Int, deaths: Int, bonus: Int): Int {
        val total = if (totalRooms != 0) totalRooms else 36
        val exploration = required?.let { (if (totalSecrets > 0) floor(secrets.toDouble() / (totalSecrets.toDouble() * it) * 40.0).toInt().coerceIn(0, 40) else 0) + floor(rooms.toFloat() / total * 60f).coerceIn(0f, 60f).toInt() } ?: 0
        return exploration + (20 + floor(rooms.toFloat() / total * 80f).coerceIn(0f, 80f).toInt() - puzzlesLeft * 10 - deathPenalty(deaths)).coerceIn(20, 100) + bonus + 100
    }
    fun updateScore() {
        val newScore = calcScore(secretCount, totalSecrets, floor?.requiredPercentage, DungeonListener.scoreRooms, totalRooms, puzzleCount - puzzles.count { it.status == PuzzleStatus.Completed }, deathCount, getBonusScore)
        if (newScore != score) { score = newScore; ScoreUpdateEvent(newScore).postAndCatch() }
    }
    inline val neededSecretsAmount: Int get() = DungeonListener.floor?.let { ceil((totalSecrets * it.requiredPercentage) * (40 - getBonusScore + deathPenalty(deathCount)) / 40.0).toInt() } ?: 0
    fun isFloor(vararg options: Int) = floor?.floorNumber?.let { it in options } ?: false

    fun getF7Phase(): M7Phases {
        if ((floor?.floorNumber != 7 || !inBoss) && !LocationUtils.isCurrentArea(Island.SinglePlayer)) return M7Phases.Unknown
        val y = mc.player?.y ?: return M7Phases.Unknown
        return when { y > 210 -> M7Phases.P1; y > 155 -> M7Phases.P2; y > 100 -> M7Phases.P3; y > 45 -> M7Phases.P4; else -> M7Phases.P5 }
    }
    fun getAbilityCooldown(baseSeconds: Long) = (baseSeconds * if (currentDungeonPlayer.clazz != DungeonClass.MAGE) 1.0 else 1 - 0.25 - (floor(currentDungeonPlayer.clazzLvl / 2.0) / 100) * if (dungeonTeammates.count { it.clazz == DungeonClass.MAGE } == 1) 2 else 1).roundToLong()

    private val tablistRegex = Regex("^\\[(\\d+)] (?:\\[\\w+] )*(\\w+) .*?\\((\\w+)(?: (\\w+))*\\)$")
    var customLeapOrder: List<String> = emptyList()

    fun getDungeonTeammates(previousTeammates: ArrayList<DungeonPlayer>, tabList: List<String>): ArrayList<DungeonPlayer> {
        for (line in tabList) {
            val (_, name, clazz, clazzLevel) = tablistRegex.find(line)?.destructured ?: continue
            previousTeammates.find { it.name == name }?.let { player ->
                val picked = DungeonClass.entries.find { it.name.equals(clazz, ignoreCase = true) }
                if (picked != null && picked != DungeonClass.EMPTY && picked != player.clazz || player.clazz == DungeonClass.EMPTY) { player.clazz = picked ?: DungeonClass.EMPTY; player.clazzLvl = if (clazzLevel.isNotEmpty()) romanToInt(clazzLevel) else -1 }
                player.isDead = clazz == "DEAD"
            } ?: run {
                val player = mc.connection?.getPlayerInfo(name) ?: continue
                previousTeammates.add(DungeonPlayer(name, DungeonClass.entries.find { it.name.equals(clazz, ignoreCase = true) } ?: continue, if (clazzLevel.isEmpty()) -1 else romanToInt(clazzLevel), player.skin, entity = mc.level?.getPlayerByUUID(player.profile.id)))
            }
        }
        return previousTeammates
    }

    fun isSecret(state: BlockState, pos: BlockPos) = when {
        state.block.equalsOneOf(Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.LEVER) -> true
        state.block is SkullBlock -> (mc.level?.getBlockEntity(pos) as? SkullBlockEntity)?.ownerProfile?.partialProfile()?.id?.toString()?.equalsOneOf("2865274b-3097-394e-8149-ec629c72d850", "fed95410-aba1-39df-9b95-1d4f361eb66e") ?: false
        else -> false
    }
}
