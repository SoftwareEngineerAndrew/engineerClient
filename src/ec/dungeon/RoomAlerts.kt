package com.engineerclient.dungeon

import com.engineerclient.EngineerClient.mc
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import adm.ec.events.CheckmarkUpdateEvent
import adm.ec.events.LevelEvent
import adm.ec.events.RoomEnterEvent
import adm.ec.events.core.SubscribeWhile
import adm.ec.events.core.on
import adm.ec.skyblock.DungeonScan
import adm.ec.skyblock.DoorType
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomType
import adm.ec.skyblock.DungeonUtils
import java.util.Collections
import java.util.IdentityHashMap

object RoomAlerts {
    enum class Style(private val label: String) {
        TITLE("Title"), VIGNETTE("Vignette");
        override fun toString() = label
    }

    private var vignetteColor = 0
    private var vignetteStart = 0L
    private var vignetteMs = 0L

    enum class Rush(private val label: String) {
        ANY("Always"), ONLY("Only Key Rooms"), NOT("Not Key Rooms");
        override fun toString() = label
    }

    private val marks: MutableMap<DungeonRoom, MapCheckmark> = Collections.synchronizedMap(IdentityHashMap())

    fun install() {
        on<CheckmarkUpdateEvent> {
            val room = room; val mark = checkmark
            val before = marks.put(room, mark)
            mc.execute { onMark(room, before, mark) }
        }
        on<RoomEnterEvent> {
            val r = room ?: return@on
            marks.putIfAbsent(r, r.checkmark)
        }
        on<LevelEvent.Load> { marks.clear() }
        SubscribeWhile.add(this, { marks.clear() }) { ClearInfo.roomAlertsOn }
        EngineerHudCache.overlay("room alert vignette", { EngineerHudCache.tickWhile(vignetteLeft() > 0) }, ::drawVignette)
    }

    private fun onMark(room: DungeonRoom, before: MapCheckmark?, mark: MapCheckmark) {
        val cur = DungeonUtils.currentRoom
        if (!ClearInfo.roomAlertsOn || !DungeonUtils.inClear || cur == null) return
        if (cur !== room && (cur.name.isEmpty() || cur.name != room.name)) return
        if (room.type == RoomType.FAIRY || room.type == RoomType.ENTRANCE) return
        if (ClearInfo.noBlood && room.type == RoomType.BLOOD) return
        val key = keyRoom(room)
        if ((ClearInfo.keyRooms == Rush.ONLY && !key) || (ClearInfo.keyRooms == Rush.NOT && key)) return
        val wasCleared = before == MapCheckmark.WHITE || before == MapCheckmark.GREEN
        if (before == null && (mark == MapCheckmark.WHITE || mark == MapCheckmark.GREEN)) return
        val (text, color) = when {
            mark == MapCheckmark.WHITE && !wasCleared && ClearInfo.cleared -> "Room Cleared!" to ClearInfo.clearedColor
            mark == MapCheckmark.GREEN && before == MapCheckmark.WHITE && ClearInfo.secretsDone && (room.data?.maxSecrets ?: 0) > 0 -> "Secrets Done!" to ClearInfo.secretsColor
            mark == MapCheckmark.GREEN && !wasCleared && ClearInfo.cleared -> "Room Cleared!" to ClearInfo.allDoneColor
            else -> return
        }
        val rgb = color.rgba and 0xFFFFFF
        if (ClearInfo.alertStyle == Style.VIGNETTE) {
            vignetteColor = rgb
            vignetteStart = System.currentTimeMillis()
            vignetteMs = (ClearInfo.displayTime * 1000).toLong()
        } else {
            val hud = mc.gui.hud
            hud.setTimes(2, (ClearInfo.displayTime * 20).toInt().coerceAtLeast(10), 4)
            hud.setTitle(Component.empty())
            hud.setSubtitle(Component.literal(text).withColor(rgb))
        }
        ClearInfo.roomSound.play()
    }

    private fun vignetteLeft() = vignetteMs - (System.currentTimeMillis() - vignetteStart)

    private fun drawVignette(gfx: GuiGraphicsExtractor) {
        val left = vignetteLeft()
        if (left <= 0) return
        com.engineerclient.render.Vignette.draw(gfx, vignetteColor, (140f * left / vignetteMs).toInt())
    }

    private fun keyRoom(room: DungeonRoom): Boolean = DungeonScan.doors.any { door ->
        (door.type == DoorType.WITHER || door.type == DoorType.BLOOD) &&
            (DungeonScan.tiles.getOrNull(door.originTileIndex)?.room === room || DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room === room)
    }
}
