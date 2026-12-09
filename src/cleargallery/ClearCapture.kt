package com.engineerclient.cleargallery

import com.adm.events.CheckmarkUpdateEvent
import com.adm.events.MessageEvent
import com.adm.events.TickEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.skyblock.LocationUtils
import com.adm.utils.skyblock.dungeon.DungeonListener
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.PuzzleStatus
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
    // an ADR recording will ask verdict(): snapshot only kept for it (begin() .. take())
    private var wanted = false
    private var heat = HeatRecorder()

    fun install() {
        on<TickEvent.End>(gate = com.adm.events.core.GateState.DUNGEON) { // gate: returns at once unless inDungeons
            if (!DungeonUtils.inDungeons) return@on
            if (DungeonUtils.inBoss) reachedBoss = true
            val mates = DungeonUtils.dungeonTeammates
            for (i in mates.indices) players += mates[i].name
            if (lobby == null) lobby = LocationUtils.lobbyId
            // Mort speaks as timer starts -> timer running without him = rejoined run.
            if (!checkedRejoin && !wholeRun && DungeonUtils.dungeonTime != "0s") lobby?.let { id ->
                checkedRejoin = true
                mc.level?.let { ClearStore.takeBack(id, it.gameTime, System.currentTimeMillis()) }
            }
            if (++ticks % 20 == 0 || marked) { if (wanted) refresh() }
            if (wanted && wholeRun && !reachedBoss) mc.player?.let { p ->
                val room = DungeonUtils.currentRoom
                heat.tick(room?.name, room?.foundSecrets, p.x, p.z)
            }
        }
        on<MessageEvent.Chat>(gate = com.adm.events.core.GateState.DUNGEON, chat = com.adm.events.core.ChatKeys.prefix(MORT, "[BOSS] ")) {
            if (!DungeonUtils.inDungeons) return@on
            if (message.startsWith(MORT)) { wholeRun = true; startMs = System.currentTimeMillis() }
            else if (message.startsWith("[BOSS] ") && !message.startsWith("[BOSS] The Watcher")) reachedBoss = true
        }
        on<CheckmarkUpdateEvent> {
            marked = true
            if (checkmark == MapCheckmark.WHITE || checkmark == MapCheckmark.GREEN) lastMark = System.currentTimeMillis()
        }
        EventBus.subscribe(this)
    }

    // Called by RunRecorder init (new ADR recording).
    fun begin() {
        players = LinkedHashSet(); startMs = 0L; wholeRun = false; reachedBoss = false; lastMark = 0L; marked = true
        facts = null; floor = ""; rooms = emptyList(); doors = emptyList(); lobby = null; gameTime = 0L
        checkedRejoin = false; ticks = 0; pending = null; heat = HeatRecorder()
        wanted = true
    }

    // Snapshot kept while dungeon loaded: survives world state reset before ADR finishes.
    private fun refresh() {
        val f = DungeonUtils.floor ?: return
        if (DungeonScan.rooms.isEmpty()) return
        marked = false
        floor = f.name
        gameTime = mc.level?.gameTime ?: gameTime
        val scan = DungeonScan.rooms
        facts = RunFacts(
            floor = f.floorNumber, master = f.isMM, required = f.requiredPercentage,
            totalSecrets = DungeonUtils.totalSecrets, secrets = DungeonUtils.secretCount,
            totalRooms = DungeonUtils.totalRooms, roomsDone = DungeonListener.dungeonStats.completedRooms, bloodDone = DungeonUtils.bloodDone,
            deaths = DungeonUtils.deathCount, crypts = DungeonUtils.cryptCount,
            mimic = DungeonUtils.mimicKilled, prince = DungeonUtils.princeKilled, paul = DungeonUtils.isPaul,
            puzzlesLeft = DungeonUtils.puzzles.filter { it.status != PuzzleStatus.Completed }.map { it.displayName },
            trapLeft = scan.any { it.type == RoomType.TRAP && it.checkmark != MapCheckmark.WHITE && it.checkmark != MapCheckmark.GREEN },
            reachedBoss = false, players = 0, wholeRun = false,
        )
        rooms = scan.filter { it.isViewable }.map { r ->
            SavedRoom(r.name ?: "", r.type.name, r.shape.name, r.rotation?.name ?: "", r.checkmark.name,
                r.tiles.toList().map { listOf(it.x, it.z) }, r.data?.cores?.firstOrNull(), r.foundSecrets)
        }
        doors = DungeonScan.doors.values.map { SavedDoor(it.position.x, it.position.z, it.rotation.name, it.type.name, it.color.rgba) }
    }

    private fun final(): RunFacts? = facts?.copy(reachedBoss = reachedBoss, players = players.size, wholeRun = wholeRun)

    // (isClear, players); decided once as ADR finishes.
    fun verdict(): Pair<Boolean, Int> {
        if (DungeonUtils.inDungeons) refresh()
        val f = final() ?: return false to players.size
        val clear = ClearRules.isClear(f)
        pending = if (!clear) null else Clear(
            recording = "", floor = floor, startMs = startMs, timeMs = (lastMark - startMs).coerceAtLeast(0), paul = f.paul,
            players = players.toList(), skipped = ClearRules.skipped(f), rooms = rooms, doors = doors,
            lobby = lobby, gameTime = gameTime, viewer = null,
            heat = if (players.size == 1) heat.result() else emptyList(),
        )
        return clear to players.size
    }

    // Recording got final name: its clear stored beside it.
    fun saved(recording: Path, clear: Clear?) {
        clear ?: return
        ClearStore.save(clear.copy(recording = recording.fileName.toString()))
    }

    fun take(): Clear? = pending.also { pending = null; wanted = false }

    private const val MORT = "[NPC] Mort: Here, I found this map when I first entered the dungeon."
}
