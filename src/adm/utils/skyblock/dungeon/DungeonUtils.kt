package com.adm.utils.skyblock.dungeon

import com.adm.AdmMod.mc
import com.adm.events.ScoreUpdateEvent
import com.adm.features.impl.dungeon.map.WorldScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.utils.equalsOneOf
import com.adm.utils.romanToInt
import com.adm.utils.skyblock.Island
import com.adm.utils.skyblock.LocationUtils
import net.minecraft.core.BlockPos
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.SkullBlock
import net.minecraft.world.level.block.entity.SkullBlockEntity
import net.minecraft.world.level.block.state.BlockState
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

object DungeonUtils {

    inline val inDungeons: Boolean
        get() = LocationUtils.isCurrentArea(Island.Dungeon)

    inline val inClear: Boolean
        get() = inDungeons && !inBoss

    inline val inBoss: Boolean
        get() = DungeonListener.inBoss

    inline val floor: Floor?
        get() = DungeonListener.floor

    inline val secretCount: Int
        get() = DungeonListener.dungeonStats.secretsFound

    inline val knownSecrets: Int
        get() = DungeonListener.dungeonStats.knownSecrets

    inline val secretPercentage: Float
        get() = DungeonListener.dungeonStats.secretsPercent

    inline val totalSecrets: Int
        get() = if (secretCount == 0 || secretPercentage == 0f) 0 else floor(100 / secretPercentage * secretCount + 0.5).toInt()

    inline val deathCount: Int
        get() = DungeonListener.dungeonStats.deaths

    inline val cryptCount: Int
        get() = DungeonListener.dungeonStats.crypts

    inline val percentCleared: Int
        get() = DungeonListener.dungeonStats.percentCleared

    inline val totalRooms: Int
        get() = DungeonListener.roomTotal

    inline val puzzles: List<Puzzle>
        get() = DungeonListener.puzzles.toList()

    inline val puzzleCount: Int
        get() = DungeonListener.dungeonStats.puzzleCount

    inline val dungeonTime: String
        get() = DungeonListener.dungeonStats.elapsedTime

    /** The tab list's clock has counted: the run is under way. */
    val clockRunning: Boolean
        get() = dungeonTime.any { it in '1'..'9' }

    inline val currentRoomName: String
        get() = WorldScan.currentRoom?.data?.name ?: "Unknown"

    inline val dungeonTeammates: List<DungeonPlayer>
        get() = DungeonListener.dungeonTeammates

    inline val dungeonTeammatesNoSelf: List<DungeonPlayer>
        get() = DungeonListener.dungeonTeammatesNoSelf

    inline val leapTeammates: List<DungeonPlayer>
        get() = DungeonListener.leapTeammates

    inline val currentDungeonPlayer: DungeonPlayer
        get() {
            val me = mc.player?.name?.string
            return dungeonTeammates.find { it.name == me } ?: DungeonPlayer(me ?: "Unknown", DungeonClass.EMPTY, 0, null)
        }

    inline val doorOpener: String
        get() = DungeonListener.dungeonStats.doorOpener

    inline val mimicKilled: Boolean
        get() = DungeonListener.dungeonStats.mimicKilled

    inline val princeKilled: Boolean
        get() = DungeonListener.dungeonStats.princeKilled
    inline val batKilled: Boolean
        get() = DungeonListener.dungeonStats.batKilled
    inline val numBatsKilled: Int
        get() = DungeonListener.dungeonStats.numBatsKilled

    inline val currentRoom: DungeonRoom?
        get() = WorldScan.currentRoom

    var paulOverride: Boolean? = null

    inline val isPaul: Boolean
        get() = paulOverride ?: DungeonListener.paul

    inline val getBonusScore: Int
        get() {
            var score = cryptCount.coerceAtMost(5)
            if (mimicKilled) score += 2
            if (princeKilled) score += 1
            score += numBatsKilled
            if (isPaul) score += 10
            return score
        }

    inline val bloodDone: Boolean
        get() = DungeonListener.dungeonStats.bloodDone

    var score: Int = 0
        private set

    // a Spirit pet waives the first death's extra point; who has one isn't known, so it's always assumed
    fun deathPenalty(deaths: Int): Int = (deaths * 2 - 1).coerceAtLeast(0)

    // required is the floor's secret percentage; null (no floor) scores no exploration.
    fun calcScore(secrets: Int, totalSecrets: Int, required: Float?, rooms: Int, totalRooms: Int, puzzlesLeft: Int, deaths: Int, bonus: Int): Int {
        val total = if (totalRooms != 0) totalRooms else 36
        val exploration = required?.let {
            val secretScore = if (totalSecrets > 0) floor(secrets.toDouble() / (totalSecrets.toDouble() * it) * 40.0).toInt().coerceIn(0, 40) else 0
            secretScore + floor(rooms.toFloat() / total * 60f).coerceIn(0f, 60f).toInt()
        } ?: 0
        val skillRooms = floor(rooms.toFloat() / total * 80f).coerceIn(0f, 80f).toInt()
        val skill = (20 + skillRooms - puzzlesLeft * 10 - deathPenalty(deaths)).coerceIn(20, 100)
        return exploration + skill + bonus + 100
    }

    fun updateScore() {
        val puzzlesLeft = puzzleCount - puzzles.count { it.status == PuzzleStatus.Completed }
        val newScore = calcScore(secretCount, totalSecrets, floor?.requiredPercentage, DungeonListener.scoreRooms, totalRooms, puzzlesLeft, deathCount, getBonusScore)

        if (newScore == score) return
        score = newScore
        ScoreUpdateEvent(newScore).postAndCatch()
    }

    inline val neededSecretsAmount: Int
        get() =
            DungeonListener.floor?.let {
                ceil(
                    (totalSecrets * it.requiredPercentage) * (40 - getBonusScore + deathPenalty(deathCount)) / 40.0
                ).toInt()
            } ?: 0

    /**
     * Checks if the current dungeon floor number matches any of the specified options.
     *
     * @param options The floor number options to compare with the current dungeon floor.
     * @return `true` if the current dungeon floor matches any of the specified options, otherwise `false`.
     */
    fun isFloor(vararg options: Int): Boolean {
        return floor?.floorNumber?.let { it in options } ?: false
    }

    /**
     * Gets the current phase of floor 7 boss.
     *
     * @return The current phase of floor 7 boss, or `null` if the player is not in the boss room.
     */
    fun getF7Phase(): M7Phases {
        if ((floor?.floorNumber != 7 || !inBoss) && !LocationUtils.isCurrentArea(Island.SinglePlayer)) return M7Phases.Unknown

        with(mc.player ?: return M7Phases.Unknown) {
            return when {
                y > 210 -> M7Phases.P1
                y > 155 -> M7Phases.P2
                y > 100 -> M7Phases.P3
                y > 45 -> M7Phases.P4
                else -> M7Phases.P5
            }
        }
    }

    private fun getMageCooldownMultiplier(): Double {
        return if (currentDungeonPlayer.clazz != DungeonClass.MAGE) 1.0
        else 1 - 0.25 - (floor(currentDungeonPlayer.clazzLvl / 2.0) / 100) * if (dungeonTeammates.count { it.clazz == DungeonClass.MAGE } == 1) 2 else 1
    }

    /**
     * Gets the new ability cooldown after mage cooldown reductions.
     * @param baseSeconds The base cooldown of the ability in seconds. Eg 10
     * @return The new time
     */
    fun getAbilityCooldown(baseSeconds: Long): Long {
        return (baseSeconds * getMageCooldownMultiplier()).roundToLong()
    }

    private val tablistRegex = Regex("^\\[(\\d+)] (?:\\[\\w+] )*(\\w+) .*?\\((\\w+)(?: (\\w+))*\\)$")
    var customLeapOrder: List<String> = emptyList()

    fun getDungeonTeammates(previousTeammates: ArrayList<DungeonPlayer>, tabList: List<String>): ArrayList<DungeonPlayer> {
        for (line in tabList) {
            val (_, name, clazz, clazzLevel) = tablistRegex.find(line)?.destructured ?: continue

            previousTeammates.find { it.name == name }?.let { player ->
                // A class picked before the run starts replaces the last; DEAD keeps it.
                val picked = DungeonClass.entries.find { it.name.equals(clazz, ignoreCase = true) }
                if (picked != null && picked != DungeonClass.EMPTY && picked != player.clazz || player.clazz == DungeonClass.EMPTY) {
                    player.clazz = picked ?: DungeonClass.EMPTY
                    player.clazzLvl = if (clazzLevel.isNotEmpty()) romanToInt(clazzLevel) else -1
                }

                player.isDead = clazz == "DEAD"
            } ?: run {
                val player = mc.connection?.getPlayerInfo(name) ?: continue
                previousTeammates.add(
                    DungeonPlayer(
                        name, DungeonClass.entries.find { it.name.equals(clazz, ignoreCase = true) } ?: continue,
                        if (clazzLevel.isEmpty()) -1 else romanToInt(clazzLevel), player.skin,
                        entity = mc.level?.getPlayerByUUID(player.profile.id)
                    )
                )
            }
        }
        return previousTeammates
    }

    private const val WITHER_ESSENCE_ID = "2865274b-3097-394e-8149-ec629c72d850"
    private const val REDSTONE_KEY = "fed95410-aba1-39df-9b95-1d4f361eb66e"

    fun isSecret(state: BlockState, pos: BlockPos): Boolean = when {
        state.block.equalsOneOf(Blocks.CHEST, Blocks.TRAPPED_CHEST, Blocks.LEVER) -> true
        state.block is SkullBlock ->
            (mc.level?.getBlockEntity(pos) as? SkullBlockEntity)?.ownerProfile?.partialProfile()?.id
                ?.toString()?.equalsOneOf(WITHER_ESSENCE_ID, REDSTONE_KEY) ?: false

        else -> false
    }
}