package com.engineerclient.mapicons

import com.engineerclient.lcm.LcmStyle
import com.engineerclient.EngineerClient
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.NumberSetting
import com.adm.features.impl.dungeon.map.DungeonScan
import com.adm.features.impl.dungeon.map.buildExampleDoors
import com.adm.features.impl.dungeon.map.buildExampleRooms
import com.adm.features.impl.dungeon.map.renderMap
import com.adm.features.impl.dungeon.map.renderPlayers
import com.adm.utils.render.hollowFill
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.adm.features.impl.dungeon.map.DungeonMap
import net.minecraft.client.gui.GuiGraphicsExtractor

// ADM map grid 20 px: room 16 + 4 gap, door 8 across gap. Custom room/door sizes keep grid 20 (bigger room = smaller gap); doors span whole gap. LCM Style keeps ADM sizes (dtMap's).
object MapSizes {
    const val TILE = 20
    const val DEFAULT_ROOM = 16
    const val DEFAULT_DOOR = 8

    private val roomSize = NumberSetting("Room Size", DEFAULT_ROOM, 8..20, 1,
        desc = "How big each room is drawn on the map, out of the 20 each tile takes (ADM's is 16); the rest is the gap the doors sit in. Not in LCM Style. Added by engineerClient.")
    private val doorWidth = NumberSetting("Door Width", DEFAULT_DOOR, 2..20, 1,
        desc = "How wide each door is drawn across the gap between rooms (ADM's is 8), at most the room size. Not in LCM Style. Added by engineerClient.")

    private val customPadding = BooleanSetting("Custom Map Padding", false,
        desc = "Fits the map's background to the dungeon with Map Padding on every side, instead of ADM's square the size of a vanilla map (where the gap depends on the floor). LCM Style uses it too, instead of its 5. Added by engineerClient.")
    private val padding = NumberSetting("Map Padding", 5, 0..30, 1,
        desc = "The gap between the outermost rooms and the edge of the map's background.").withDependency { customPadding.value }

    fun install() {
        for (s in listOf(roomSize, doorWidth, customPadding, padding)) DungeonMap.registerSetting(s)
    }

    @JvmStatic
    fun padding(): Int? = if (customPadding.value) padding.value else null

    /** Zero-alloc primitive accessor for HUD stateHash (returns -1 when custom padding is disabled). */
    @JvmStatic
    fun paddingInt(): Int = if (customPadding.value) padding.value else -1

    private val exampleRooms by lazy { buildExampleRooms() }
    private val exampleDoors by lazy { buildExampleDoors() }
    private var failed = false

    @JvmStatic
    fun renderHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int>? {
        val pad = padding() ?: return null
        if (!example && (!DungeonUtils.inDungeons || (LcmStyle.disableInBoss() && DungeonUtils.inBoss))) return 0 to 0
        val (cols, rows) = LcmStyle.mapSize(example)
        // live map at map item's scale (room = roomSize px per 16); example at 1
        val scale = if (example) 1f else DungeonScan.roomSize / 16f
        val room = room()
        val width = (((cols - 1) * TILE + room) * scale + pad * 2).toInt()
        val height = (((rows - 1) * TILE + room) * scale + pad * 2).toInt()
        g.pose().pushMatrix()
        try {
            g.fill(0, 0, width, height, DungeonMap.backgroundColor.rgba)
            g.hollowFill(0, 0, width, height, 1, DungeonMap.backgroundOutline)
            g.pose().translate(pad.toFloat(), pad.toFloat())
            if (example) g.renderMap(exampleRooms, exampleDoors, emptyList())
            else {
                g.pose().scale(scale)
                g.renderMap(DungeonScan.rooms, DungeonScan.doors.values, DungeonScan.pathHints)
                if (!DungeonUtils.inBoss) {
                    if (io.github.aeterna.gui.RetainedHudCache.capturingLayer() == io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS) {
                        com.engineerclient.hud.EngineerHudCache.recordLiveMapPlayersPose(g.pose(), lcmStyle = false)
                    } else {
                        g.renderPlayers()
                    }
                }
            }
        } catch (t: Throwable) {
            // CME: map packet changed rooms mid-draw; next frame redraws whole, ADM must not draw this one again
            if (t is ConcurrentModificationException) {
                io.github.aeterna.gui.RetainedHudCache.invalidateLayer(io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS)
                return width to height
            }
            if (!failed) {
                failed = true
                EngineerClient.logger.error("[ec] Custom Map Padding failed, ADM draws the map", t)
            }
            return null
        } finally {
            g.pose().popMatrix()
        }
        return width to height
    }

    @JvmStatic
    fun room(): Int = if (LcmStyle.active()) DEFAULT_ROOM else roomSize.value

    @JvmStatic
    fun door(): Int = if (LcmStyle.active()) DEFAULT_DOOR else doorWidth.value.coerceAtMost(room())

    @JvmStatic
    fun shift(): Float = (room() - DEFAULT_ROOM) / 2f
}
