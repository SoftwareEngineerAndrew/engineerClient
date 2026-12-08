package com.engineerclient.lcm

import com.adm.AdmMod.mc
import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.render.roundedRectOutlined
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.dungeon.ClearInfo
import com.engineerclient.hud.EngineerHudCache
import com.engineerclient.mappred.FloorRules
import com.engineerclient.pov.PoseShare
import com.engineerclient.terminals.TermDoneWarning
import net.minecraft.client.gui.GuiGraphicsExtractor
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

object PaulScore {
    enum class Mode(private val label: String) {
        AUTO("Auto"), ON("On"), OFF("Off");
        override fun toString() = label
    }
    @JvmStatic fun label(): String = ClearInfo.paulScore.toString()
    private val paulField by lazy { runCatching { Class.forName("com.adm.utils.skyblock.dungeon.DungeonListener").getDeclaredField("paul").apply { isAccessible = true } }.getOrNull() }
    @JvmStatic fun real(): Boolean? = runCatching { paulField?.getBoolean(null) }.getOrNull()
    @JvmStatic fun forced(): Boolean? = when (ClearInfo.paulScore) { Mode.ON -> true; Mode.OFF -> false; else -> null }
}

object LockedChests {
    const val LOCKED = 3
    private const val LINE = "That chest is locked!"
    private val rooms = ConcurrentHashMap.newKeySet<Int>()
    private fun key(x: Int, z: Int) = x * 8 + z
    private fun last(room: DungeonRoom) = room.tiles.maxByOrNull { it.x * 1000 + it.z }
    fun has(room: DungeonRoom): Boolean = rooms.isNotEmpty() && last(room)?.let { key(it.x, it.z) in rooms } == true
    fun heard(b: ByteBuffer) { if (b.remaining() == 2) { val x = b.get().toInt(); val z = b.get().toInt(); if (x in 0..5 && z in 0..5) rooms.add(key(x, z)) } }
    fun install() {
        on<MessageEvent.Chat>(priority = 1000, ignoreCancelled = true) {
            if (message != LINE || !DungeonUtils.inClear) return@on
            val t = DungeonUtils.currentRoom?.let(::last) ?: return@on
            if (t.x in 0..5 && t.z in 0..5 && rooms.add(key(t.x, t.z))) {
                EngineerClient.safely("locked chest") { PoseShare.shareReliable(byteArrayOf(TermDoneWarning.KIND.toByte(), LOCKED.toByte(), t.x.toByte(), t.z.toByte())) }
            }
        }
        on<LevelEvent.Load> { rooms.clear() }
        EventBus.subscribe(this)
    }
}

object LcmMapInfo {
    private val EXAMPLE = listOf("§b10§7-§e49§7-§c55     §a300", "§7D: §c1  §7M: §c✖  §7P: §c✖  §7B: §c✖  §c0§7/§a5")
    private val NONE = 0 to 0; private const val STATE_SIZE = 12
    private var failed = false; private val state = IntArray(STATE_SIZE); private val built = IntArray(STATE_SIZE) { Int.MIN_VALUE }
    private var lines: List<String> = emptyList(); private var size = NONE
    private fun shown() = DungeonUtils.inDungeons

    val hash = EngineerHudCache.oncePerTick {
        if (!shown()) 0L else {
            readState(); var h = 1L
            for (n in state) h = EngineerHudCache.mix(h, n); h
        }
    }

    fun render(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (!example && !shown()) return NONE
        return try {
            if (example) draw(g, EXAMPLE, 2, LcmStyle.mapWidth(true))
            else { readState(); if (!state.contentEquals(built)) rebuild(); draw(g, lines, 0, LcmStyle.mapWidth(false)) }
        } catch (t: Throwable) { if (!failed) { failed = true; EngineerClient.logger.error("[ec] Map Info failed", t) }; NONE }
    }

    private fun draw(g: GuiGraphicsExtractor, text: List<String>, gap: Int, width: Int): Pair<Int, Int> {
        val step = mc.font.lineHeight + gap
        for (i in text.indices) g.centeredText(mc.font, text[i], width / 2, i * step, -1)
        val height = text.size * step - gap
        if (size.first != width || size.second != height) size = width to height; return size
    }

    private fun readState() {
        val stats = DungeonListener.dungeonStats; val found = stats.secretsFound; val bats = stats.numBatsKilled; val crypts = stats.crypts
        val deaths = stats.deaths; val floorNumber = DungeonUtils.floor?.floorNumber ?: 0; val factor = secretFactor(DungeonUtils.floor)
        val totalSecrets = if (found == 0 || stats.secretsPercent == 0f) 0 else floor(100 / stats.secretsPercent * found + 0.5).toInt()
        val bonus = (if (stats.mimicKilled) 2 else 0) + (if (stats.princeKilled) 1 else 0) + bats.coerceAtMost(5) + crypts.coerceAtMost(5)
        val paul = if (DungeonUtils.isPaul) 10 else 0
        val needed = ceil(totalSecrets * factor * (40 - bonus - paul + DungeonUtils.deathPenalty(deaths)) / 40f).toInt().coerceAtLeast(0)
        val score = DungeonUtils.calcScore(found, totalSecrets, factor, DungeonListener.scoreRooms, DungeonListener.roomTotal, stats.puzzleCount - DungeonListener.puzzles.count { it.status == PuzzleStatus.Completed }, deaths, bonus + paul)
        val batsPossible = DungeonListener.dungeonTeammates.size.let { if (it > 0) it.coerceAtMost(5) else 5 }
        state[0] = found; state[1] = (needed - found).coerceAtLeast(0); state[2] = totalSecrets
        if (totalSecrets != 0) { val unk = (totalSecrets - DungeonScan.rooms.sumOf { if (LcmStyle.knownName(it) != null) it.data?.maxSecrets ?: 0 else 0 }).coerceAtLeast(0); state[3] = unk; state[4] = if (unk >= needed) 1 else 0 }
        else { state[3] = -1; state[4] = 0 }
        state[5] = score; state[6] = deaths; state[7] = if (!stats.mimicKilled && floorNumber >= 6) 1 else 0
        state[8] = if (!stats.princeKilled && princeLeft(floorNumber)) 1 else 0; state[9] = if (bats < batsPossible) bats.coerceAtMost(5) else -1
        state[10] = crypts; state[11] = LcmStyle.mapWidth(false)
    }

    private fun rebuild() {
        state.copyInto(built)
        val secrets = "§b${state[0]}§7-§e${state[1]}§7-§c${state[2]}"; val score = state[5]
        val scoreText = "§${if (score < 270) "c" else if (score < 300) "e" else "a"}$score"
        val unk = if (state[3] >= 0) "${if (state[4] == 1) "§a" else "§6"}${state[3]}   " else ""
        val first = "$secrets   $unk$scoreText"
        val second = buildList {
            if (state[6] > 0) add("§7D: §c${state[6]}"); if (state[7] == 1) add("§7M: §c✖")
            if (state[8] == 1) add("§7P: §c✖"); if (state[9] >= 0) add("§7B: §c${state[9]}")
            if (state[10] < 5) add("§c${state[10]}§7/§a5")
        }.joinToString("   ")
        lines = if (mc.font.width("$first   $second") < state[11]) listOf("$secrets   ${if (second.isNotEmpty()) "$second   " else ""}$unk$scoreText") else listOf(first, second)
    }

    private fun secretFactor(floor: Floor?): Float = when (floor) {
        Floor.E, Floor.F1 -> 0.3f; Floor.F2 -> 0.4f; Floor.F3 -> 0.5f; Floor.F4 -> 0.6f; Floor.F5 -> 0.7f; Floor.F6 -> 0.85f; else -> 1f
    }

    private fun princeLeft(floorNumber: Int): Boolean {
        if (DungeonScan.rooms.any { LcmStyle.opened(it) && it.name in LcmStyle.princeRooms }) return true
        val rules = FloorRules.of(floorNumber) ?: return true
        for (z in 0 until rules.h) for (x in 0 until rules.w) {
            val room = DungeonScan.tiles.getOrNull(z * 6 + x)?.room ?: return true
            if (room.type != RoomType.BLOOD && !LcmStyle.opened(room)) return true
        }
        return false
    }
}
