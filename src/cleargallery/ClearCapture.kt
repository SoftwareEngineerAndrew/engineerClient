package com.engineerclient.cleargallery

import com.adm.events.*
import com.adm.events.core.*
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient.mc
import java.nio.file.Path

object ClearCapture {
    private var players = LinkedHashSet<String>()
    private var startMs = 0L
    private var wholeRun = false
    private var reachedBoss = false
    @Volatile private var lastMark = 0L
    @Volatile private var marked = true
    private var facts: RunFacts? = null
    private var floor = ""
    private var rooms: List<SavedRoom> = emptyList()
    private var doors: List<SavedDoor> = emptyList()
    private var lobby: String? = null
    private var gameTime = 0L
    private var checkedRejoin = false
    private var ticks = 0
    private var pending: Clear? = null

    fun install() {
        on<TickEvent.End> {
            if (!DungeonUtils.inDungeons) return@on
            if (DungeonUtils.inBoss) reachedBoss = true
            for (m in DungeonUtils.dungeonTeammates) players += m.name
            if (lobby == null) lobby = LocationUtils.lobbyId
            if (!checkedRejoin && !wholeRun && DungeonUtils.dungeonTime != "0s") lobby?.let { id ->
                checkedRejoin = true
                mc.level?.let { ClearStore.takeBack(id, it.gameTime, System.currentTimeMillis()) }
            }
            if (++ticks % 20 == 0 || marked) refresh()
        }
        on<MessageEvent.Chat> {
            if (!DungeonUtils.inDungeons) return@on
            if (message.startsWith("[NPC] Mort: Here, I found this map when I first entered the dungeon.")) { wholeRun = true; startMs = System.currentTimeMillis() }
            else if (message.startsWith("[BOSS] ") && !message.startsWith("[BOSS] The Watcher")) reachedBoss = true
        }
        on<CheckmarkUpdateEvent> { marked = true; if (checkmark == MapCheckmark.WHITE || checkmark == MapCheckmark.GREEN) lastMark = System.currentTimeMillis() }
        EventBus.subscribe(this)
    }

    fun begin() {
        players = LinkedHashSet(); startMs = 0L; wholeRun = false; reachedBoss = false; lastMark = 0L; marked = true
        facts = null; floor = ""; rooms = emptyList(); doors = emptyList(); lobby = null; gameTime = 0L; checkedRejoin = false; ticks = 0; pending = null
    }

    private fun refresh() {
        val f = DungeonUtils.floor ?: return
        val scan = DungeonScan.rooms; if (scan.isEmpty()) return
        marked = false; floor = f.name; gameTime = mc.level?.gameTime ?: gameTime
        facts = RunFacts(
            f.floorNumber, f.isMM, f.requiredPercentage, DungeonUtils.totalSecrets, DungeonUtils.secretCount,
            DungeonUtils.totalRooms, DungeonListener.dungeonStats.completedRooms, DungeonUtils.bloodDone,
            DungeonUtils.deathCount, DungeonUtils.cryptCount, DungeonUtils.mimicKilled, DungeonUtils.princeKilled, DungeonUtils.isPaul,
            DungeonUtils.puzzles.filter { it.status != PuzzleStatus.Completed }.map { it.displayName },
            scan.any { it.type == RoomType.TRAP && it.checkmark != MapCheckmark.WHITE && it.checkmark != MapCheckmark.GREEN },
            false, 0, false,
        )
        rooms = scan.filter { it.isViewable }.map { r ->
            SavedRoom(r.name ?: "", r.type.name, r.shape.name, r.rotation?.name ?: "", r.checkmark.name,
                r.tiles.map { listOf(it.x, it.z) }, r.data?.cores?.firstOrNull(), r.foundSecrets)
        }
        doors = DungeonScan.doors.values.map { SavedDoor(it.position.x, it.position.z, it.rotation.name, it.type.name, it.color.rgba) }
    }

    fun verdict(): Pair<Boolean, Int> {
        if (DungeonUtils.inDungeons) refresh()
        val f = facts?.copy(reachedBoss = reachedBoss, players = players.size, wholeRun = wholeRun) ?: return false to players.size
        val clear = ClearRules.isClear(f)
        pending = if (!clear) null else Clear("", floor, startMs, (lastMark - startMs).coerceAtLeast(0), f.paul, players.toList(), ClearRules.skipped(f), rooms, doors, lobby, gameTime, null)
        return clear to players.size
    }

    fun saved(recording: Path, clear: Clear?) { clear?.let { ClearStore.save(it.copy(recording = recording.fileName.toString())) } }
    fun take(): Clear? = pending.also { pending = null }
}
