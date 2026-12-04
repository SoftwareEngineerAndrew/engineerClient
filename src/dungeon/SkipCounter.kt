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

/**
 * Clear Info's Skip Counter: secrets left behind in rooms you or a teammate went into and left, against how many 300
 * lets you skip. Secrets are 40 points; every bonus point (crypts, Mimic, Prince, bats, Paul) lets a fortieth of the
 * needed secrets go. The bonus counted is the planned one until the run's own is higher.
 *
 * A room isn't left while anyone is in it or past it (further from the entrance, through it): they'll walk back through
 * it to get anywhere else. It is the moment nobody is past it any more: walked back out without its secrets, or a leap.
 * The blood room holds nothing open: nobody walks back from it. Nor does anyone more than [HOLD_ROOMS] rooms past it:
 * those rooms count until someone walks into them again, since someone has to come back and stack them before blood is done.
 */
object SkipCounter {
    /** Each player's room as last placed. */
    private val at = HashMap<String, DungeonRoom>()
    private val visited = HashSet<DungeonRoom>()
    /** Rooms someone got more than [HOLD_ROOMS] past, until someone walks into them again. */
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

    /** Each room's neighbour on the way back to the entrance, by the doors on the map. */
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

    /** The rooms someone is in or past. */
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

    /** Secrets in the run: the tab list's count once there is one, else every room on the map once all are known. */
    private fun total(): Int {
        DungeonUtils.totalSecrets.takeIf { it > 0 }?.let { return it }
        val rooms = DungeonScan.rooms
        if (rooms.isEmpty() || rooms.any { it.data == null }) return 0
        return rooms.sumOf { it.data?.maxSecrets ?: 0 }
    }

    /** Secrets not found in rooms left behind. Solo, only rooms you've cleared: one you left uncleared you're coming back to. */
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
