package com.engineerclient.dungeon

import com.adm.AdmMod.mc
import com.adm.events.LevelEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.DoorGraph
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.render.text
import com.adm.utils.skyblock.dungeon.DungeonPlayer
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.utils.skyblock.dungeon.Floor
import com.engineerclient.EngineerClient
import com.engineerclient.clearbreakdown.RoomTracker
import com.engineerclient.hud.EngineerHudCache
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents
import net.minecraft.client.gui.GuiGraphicsExtractor
import kotlin.math.ceil

// Clear Info Skip Counter: secrets left in rooms entered+left vs how many 300 score lets you skip. Secret = 40 pts; each bonus pt (crypts, Mimic, Prince, bats, Paul) skips 1/40 of needed secrets; bonus = planned until run's own higher.
// Room not left while anyone in/past it (further from entrance; they walk back through). Left = nobody past anymore (walked out w/o secrets, or leap). Blood holds nothing open;
// anyone > HOLD_ROOMS past doesn't either: those count until re-entered (someone must return to stack before blood done).
object SkipCounter {
    private val at = HashMap<String, DungeonRoom>()
    private val visited = HashSet<DungeonRoom>()
    private val dropped = HashSet<DungeonRoom>()
    private var open: Set<DungeonRoom> = emptySet()
    private var back: Map<DungeonRoom, DungeonRoom> = emptyMap()
    private var backVersion = -1
    private var moved = false
    private const val HOLD_ROOMS = 3

    fun install() {
        ClientTickEvents.END_CLIENT_TICK.register { if (ClearInfo.enabled) EngineerClient.safely("skip counter") { tick() } }
        on<LevelEvent.Load> { at.clear(); visited.clear(); dropped.clear(); open = emptySet(); back = emptyMap(); backVersion = -1 }
        EventBus.subscribe(this)
    }

    private fun tick() {
        if (!DungeonUtils.inDungeons || DungeonUtils.inBoss) return
        val me = mc.user.name
        for (p in DungeonUtils.dungeonTeammates) {
            if (p.isDead) { if (at.remove(p.name) != null) moved = true; continue }
            val room = (if (p.name == me) DungeonUtils.currentRoom else roomOf(p)) ?: continue
            if (at.put(p.name, room) !== room) moved = true
            visited += room
            dropped -= room
        }
        DoorGraph.links()
        if (DoorGraph.version != backVersion) { backVersion = DoorGraph.version; back = towardEntrance(); moved = true }
        if (moved) { moved = false; open = openNow() }
    }

    private fun roomOf(p: DungeonPlayer): DungeonRoom? {
        p.entity?.let { return RoomTracker.roomAt(it.x, it.z) }
        if (p.mapPos.data == 0L) return null
        val x = ((p.mapPos.x + 128) / 2.0 - DungeonScan.startX) * 32.0 / DungeonScan.roomGap - 200
        val z = ((p.mapPos.z + 128) / 2.0 - DungeonScan.startY) * 32.0 / DungeonScan.roomGap - 200
        return RoomTracker.roomAt(x, z)
    }

    private fun towardEntrance(): Map<DungeonRoom, DungeonRoom> {
        val start = DungeonScan.rooms.firstOrNull { it.type == RoomType.ENTRANCE } ?: return emptyMap()
        val links = DoorGraph.links()
        val back = HashMap<DungeonRoom, DungeonRoom>()
        val queue = ArrayDeque(listOf(start))
        val seen = hashSetOf(start)
        while (queue.isNotEmpty()) {
            val r = queue.removeFirst()
            for (n in links[r].orEmpty()) if (seen.add(n)) { back[n] = r; queue += n }
        }
        return back
    }

    private fun openNow(): Set<DungeonRoom> {
        val near = HashSet<DungeonRoom>()
        val far = HashSet<DungeonRoom>()
        for (r in at.values) {
            near += r
            if (r.type == RoomType.BLOOD) continue
            var p = back[r]
            var steps = 1
            while (p != null) { (if (steps <= HOLD_ROOMS) near else far) += p; p = back[p]; steps++ }
        }
        for (r in far) if (r !in near) dropped += r
        return near - dropped
    }

    private fun shown() = DungeonUtils.inDungeons && !(ClearInfo.skipHideInBoss && DungeonUtils.inBoss)

    val hash = EngineerHudCache.oncePerTick {
        val floor = DungeonUtils.floor
        val total = if (floor == null || !shown()) 0 else total()
        if (floor == null || total <= 0) 0L else EngineerHudCache.mix(skipped() + 1L, allowed(floor, total))
    }

    fun render(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        val line = if (example) line(4, 9) else {
            if (!shown()) return 0 to 0
            val floor = DungeonUtils.floor ?: return 0 to 0
            val total = total()
            if (total <= 0) return 0 to 0
            line(skipped(), allowed(floor, total))
        }
        g.text(line, 1, 1)
        return mc.font.width(line) + 2 to mc.font.lineHeight + 1
    }

    private fun line(skipped: Int, allowed: Int): String {
        val left = allowed - skipped
        val colour = when { left < 0 -> "§c"; left <= 1 -> "§e"; else -> "§a" }
        return "§7Skipped: $colour$skipped§7/§f$allowed" + if (left < 0) " §c(${-left} over)" else " §7($colour$left§7 left)"
    }

    // tab list count once present, else sum of map rooms once all known
    private fun total(): Int {
        DungeonUtils.totalSecrets.takeIf { it > 0 }?.let { return it }
        val rooms = DungeonScan.rooms
        if (rooms.isEmpty() || rooms.any { it.data == null }) return 0
        return rooms.sumOf { it.data?.maxSecrets ?: 0 }
    }

    // unfound secrets in left rooms; solo: only cleared ones (uncleared = coming back)
    private fun skipped(): Int {
        val solo = DungeonUtils.dungeonTeammates.size <= 1
        val here = DungeonUtils.currentRoom
        return DungeonScan.rooms.sumOf { room ->
            val max = room.data?.maxSecrets ?: 0
            val left = if (solo) room.checkmark == MapCheckmark.WHITE else room in visited || room.walkedInto || room.playerWalkedInto
            if (room in open || room === here || max == 0 || !left) 0
            else (max - (room.foundSecrets ?: 0)).coerceAtLeast(0)
        }
    }

    private fun allowed(floor: Floor, total: Int): Int {
        val paul = if (DungeonUtils.isPaul) 10 else 0
        val planned = (if (floor.isMM && floor.floorNumber >= 6) ClearInfo.skipBonusM67 else ClearInfo.skipBonusOther).toInt()
        val bonus = maxOf(planned, DungeonUtils.getBonusScore - paul) + paul
        val deaths = (DungeonUtils.deathCount * 2 - 1).coerceAtLeast(0)
        val needed = ceil(total * floor.requiredPercentage * (40 - bonus + deaths) / 40.0).toInt().coerceAtLeast(0)
        return (total - needed).coerceAtLeast(0)
    }
}
