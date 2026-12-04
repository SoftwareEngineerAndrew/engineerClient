package com.engineerclient.dungeon

import com.engineerclient.EngineerClient.mc
import com.engineerclient.hud.EngineerHudCache
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.network.chat.Component
import com.adm.events.CheckmarkUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.skyblock.dungeon.DungeonUtils
import java.util.Collections
import java.util.IdentityHashMap

/** Clear Info's Room Alerts: a title or a vignette when the room you are in is cleared or has all its secrets. */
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
        on<LevelEvent.Load> { marks.clear() }
        SubscribeWhile.add(this, { marks.clear() }) { ClearInfo.roomAlertsOn }
        EngineerHudCache.overlay("room alert vignette", { EngineerHudCache.tickWhile(vignetteLeft() > 0) }, ::drawVignette)
    }

    private fun onMark(room: DungeonRoom, before: MapCheckmark?, mark: MapCheckmark) {
        if (!ClearInfo.roomAlertsOn || !DungeonUtils.inClear || DungeonUtils.currentRoom !== room) return
        if (room.type == RoomType.FAIRY || room.type == RoomType.ENTRANCE) return
        if (ClearInfo.noBlood && room.type == RoomType.BLOOD) return
        val key = keyRoom(room)
        if ((ClearInfo.keyRooms == Rush.ONLY && !key) || (ClearInfo.keyRooms == Rush.NOT && key)) return
        val wasCleared = before == MapCheckmark.WHITE || before == MapCheckmark.GREEN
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
            hud.setTimes(0, (ClearInfo.displayTime * 20).toInt().coerceAtLeast(1), 0)
            hud.setTitle(Component.literal(text).withColor(rgb))
        }
        ClearInfo.roomSound.play()
    }

    private fun vignetteLeft() = vignetteMs - (System.currentTimeMillis() - vignetteStart)

    /** The screen's edges in the alert's color, fading out over the display time. */
    private fun drawVignette(gfx: GuiGraphicsExtractor) {
        val left = vignetteLeft()
        if (left <= 0) return
        com.engineerclient.render.Vignette.draw(gfx, vignetteColor, (140f * left / vignetteMs).toInt())
    }

    private fun keyRoom(room: DungeonRoom) = DungeonScan.doors.values.any { door ->
        (door.type == DoorType.Wither || door.type == DoorType.Blood) &&
            (DungeonScan.tiles.getOrNull(door.originTileIndex)?.room === room || DungeonScan.tiles.getOrNull(door.destinationTileIndex)?.room === room)
    }
}
