package com.engineerclient.mapicons

import com.adm.clickgui.settings.*
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.utils.render.hollowFill
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient
import com.engineerclient.lcm.LcmStyle
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier

object MapIcons {
    private val checkmarks = BooleanSetting("Show Checkmarks", true, desc = "The check marks on rooms (green, white, the red cross for a failed puzzle), in ADM's look and LCM Style. Added by engineerClient.")
    private val style = SelectorSetting("Checkmark Style", Style.ADM, desc = "DTM draws dtMap's own, a little bigger.").withDependency { checkmarks.value }
    private val questionMarks = BooleanSetting("Show Question Marks", true, desc = "The \"?\" on guess tiles (ADM's path hints and Room Prediction's). Added by engineerClient.")
    private enum class Style(val size: Int, prefix: String) {
        ADM(10, ""), DTM(12, "dtm_");
        val green = icon(prefix + "green_check"); val white = icon(prefix + "white_check"); val cross = icon(prefix + "cross")
        private fun icon(name: String) = Identifier.fromNamespaceAndPath("engineerclient", "dtmap/$name.png")
    }
    val showQuestionMarks: Boolean get() = questionMarks.value
    fun drawCheckmark(g: GuiGraphicsExtractor, mark: MapCheckmark, x: Int, z: Int) {
        if (!checkmarks.value) return
        val look = style.value
        val icon = when (mark) { MapCheckmark.GREEN -> look.green; MapCheckmark.WHITE -> look.white; MapCheckmark.RED -> look.cross; else -> return }
        val size = look.size; g.blit(RenderPipelines.GUI_TEXTURED, icon, x - size / 2, z - size / 2, 0f, 0f, size, size, size, size)
    }
    fun install() { listOf(checkmarks, style, questionMarks).forEach(DungeonMap::registerSetting) }
    fun warmTextures() { for (s in Style.entries) { com.adm.AdmMod.mc.textureManager.getTexture(s.green); com.adm.AdmMod.mc.textureManager.getTexture(s.white); com.adm.AdmMod.mc.textureManager.getTexture(s.cross) } }
}

object MapLayout {
    private val look = DropdownSetting("Map Look", desc = "Background, outline and sizes.")
    private val TOP = listOf("Dungeon Map", "Disable in Boss", "LCM Style", "Room Text", "Text Scaling", "Show Checkmarks", "Show Question Marks", "Parse map websocket")
    private val LOOK = listOf("Background Color", "Background Outline", "Outline Width", "Room Size", "Door Width", "Custom Map Padding", "Map Padding")
    private val PLAYERS = listOf("Players", "Player Names Scaling", "Player Name Color", "Own Player Head", "Player Head Scale", "Player Class Color Size", "Player Pointer Scale", "Pointer Style", "Pointer Outline", "LCM Pointer Color", "Own Marker Color")
    fun install() {
        val settings = DungeonMap.settings; DungeonMap.registerSetting(look)
        for (name in LOOK) inside(settings[name], look)
        (settings["Players"] as? DropdownSetting)?.let { inside(settings["Own Marker Color"], it) }
        val order = TOP + listOf("Map Look") + LOOK + settings.keys.filter { it.startsWith("Room Colors") } +
            listOf("Normal Room", "Puzzle Room", "Trap Room", "Blood Room", "Entrance Room", "Fairy Room", "Champion Room", "Rare Room", "Pending Room", "Unknown Room",
                "Door Colors", "Normal Door", "Wither Door", "Blood Door", "Fairy Door", "Unknown Door") + PLAYERS + listOf("Disable Prediction")
        val rebuilt = LinkedHashMap<String, Setting<*>>()
        for (name in order) settings[name]?.let { rebuilt[name] = it }
        for ((k, v) in settings) if (k !in rebuilt) rebuilt[k] = v
        settings.clear(); settings.putAll(rebuilt)
    }
    private fun inside(setting: Setting<*>?, drop: DropdownSetting) {
        val s = setting as? RenderableSetting<*> ?: return; val before = s.visibilityDependency
        s.visibilityDependency = { drop.value && before?.invoke() != false }
    }
}

object MapSizes {
    const val TILE = 20; const val DEFAULT_ROOM = 16; const val DEFAULT_DOOR = 8
    private val roomSize = NumberSetting("Room Size", DEFAULT_ROOM, 8..20, 1, desc = "How big each room is drawn on the map, out of the 20 each tile takes (ADM's is 16); the rest is the gap the doors sit in. Not in LCM Style. Added by engineerClient.")
    private val doorWidth = NumberSetting("Door Width", DEFAULT_DOOR, 2..20, 1, desc = "How wide each door is drawn across the gap between rooms (ADM's is 8), at most the room size. Not in LCM Style. Added by engineerClient.")
    private val customPadding = BooleanSetting("Custom Map Padding", false, desc = "Fits the map's background to the dungeon with Map Padding on every side, instead of ADM's square the size of a vanilla map (where the gap depends on the floor). LCM Style uses it too, instead of its 5. Added by engineerClient.")
    private val padding = NumberSetting("Map Padding", 5, 0..30, 1, desc = "The gap between the outermost rooms and the edge of the map's background.").withDependency { customPadding.value }
    private val exampleRooms by lazy { buildExampleRooms() }; private val exampleDoors by lazy { buildExampleDoors() }; private var failed = false

    fun install() { listOf(roomSize, doorWidth, customPadding, padding).forEach(DungeonMap::registerSetting) }
    @JvmStatic fun padding(): Int? = if (customPadding.value) padding.value else null
    @JvmStatic fun paddingInt(): Int = if (customPadding.value) padding.value else -1
    @JvmStatic fun room(): Int = if (LcmStyle.active()) DEFAULT_ROOM else roomSize.value
    @JvmStatic fun door(): Int = if (LcmStyle.active()) DEFAULT_DOOR else doorWidth.value.coerceAtMost(room())
    @JvmStatic fun shift(): Float = (room() - DEFAULT_ROOM) / 2f

    @JvmStatic fun renderHud(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int>? {
        val pad = padding() ?: return null
        if (!example && !DungeonUtils.inDungeons) return 0 to 0
        val (cols, rows) = LcmStyle.mapSize(example); val scale = if (example) 1f else DungeonScan.roomSize / 16f
        val width = (((cols - 1) * TILE + room()) * scale + pad * 2).toInt()
        val height = (((rows - 1) * TILE + room()) * scale + pad * 2).toInt()
        g.pose().pushMatrix()
        try {
            g.fill(0, 0, width, height, DungeonMap.backgroundColor.rgba); g.hollowFill(0, 0, width, height, 1, DungeonMap.backgroundOutline)
            g.pose().translate(pad.toFloat(), pad.toFloat())
            if (example) g.renderMap(exampleRooms, exampleDoors, emptyList())
            else {
                g.pose().scale(scale); g.renderMap(DungeonScan.rooms, DungeonScan.doors.values, DungeonScan.pathHints)
                if (!DungeonUtils.inBoss) {
                    if (io.github.aeterna.gui.RetainedHudCache.capturingLayer() == io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS) {
                        com.engineerclient.hud.EngineerHudCache.recordLiveMapPlayersPose(g.pose(), lcmStyle = false)
                    } else g.renderPlayers()
                }
            }
        } catch (t: Throwable) {
            if (t is ConcurrentModificationException) { io.github.aeterna.gui.RetainedHudCache.invalidateLayer(io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS); return width to height }
            if (!failed) { failed = true; EngineerClient.logger.error("[ec] Custom Map Padding failed, ADM draws the map", t) }; return null
        } finally { g.pose().popMatrix() }
        return width to height
    }
}
