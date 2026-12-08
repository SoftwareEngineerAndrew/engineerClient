package com.adm.features.impl.dungeon.dungeonwaypoints

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.impl.label
import com.adm.events.*
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints.DungeonWaypoint
import com.adm.features.impl.dungeon.dungeonwaypoints.DungeonWaypoints.WaypointType
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.features.impl.render.Etherwarp
import com.adm.utils.*
import com.adm.utils.Color.Companion.withAlpha
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.mojang.blaze3d.platform.InputConstants
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.core.BlockPos
import net.minecraft.world.phys.*

internal object WaypointView {
    private var room: DungeonRoom? = null; private var builtRevision = -1; private var shown: List<DungeonWaypoint> = emptyList()
    private val boxes = BoxBatch(); private var boxesFor: List<DungeonWaypoint>? = null; private var boxesNoDepth = false
    private var labelsFor: List<DungeonWaypoint>? = null; private var labelScale = 0f; private var labelNumbered = false; private var labelCount = 0
    private var labelText = arrayOfNulls<String>(8); private var labelPos = arrayOfNulls<Vec3>(8); private var labelDepth = BooleanArray(8)

    fun visible(room: DungeonRoom): List<DungeonWaypoint> {
        val rev = WaypointStore.revision; if (room === this.room && rev == builtRevision) return shown
        this.room = room; builtRevision = rev; val set = LinkedHashSet<DungeonWaypoint>()
        WaypointStore.roomWaypoints(room)?.mapTo(set) { it.copy(blockPos = room.getRealCoords(it.blockPos), aabb = room.getRealAABB(it.aabb)) }
        room.waypoints = set; return (if (set.isEmpty()) emptyList() else set.toList()).also { shown = it }
    }
    fun render(event: RenderExtractEvent) {
        val room = DungeonUtils.currentRoom ?: return; if (!DungeonUtils.inClear) return; val list = visible(room)
        if (list.isNotEmpty() && !(DungeonWaypoints.hideWhenDone && room.checkmark == MapCheckmark.GREEN)) {
            val noDepth = DungeonWaypoints.disableDepth
            if (boxesFor !== list || boxesNoDepth != noDepth) {
                boxesFor = list; boxesNoDepth = noDepth; boxes.clear()
                for (w in list) if (!w.isClicked && !w.color.isTransparent) { val box = w.aabb.move(w.blockPos); val d = w.depth && !noDepth; if (w.filled) boxes.filled(box, w.color, depth = d) else boxes.outline(box, w.color, depth = d) }
            }
            event.drawBoxes(boxes); val sc = DungeonWaypoints.titleScale; val num = DungeonWaypoints.numberEtherwarps
            if (labelsFor !== list || labelScale != sc || labelNumbered != num) {
                labelsFor = list; labelScale = sc; labelNumbered = num
                if (labelText.size < list.size) { labelText = arrayOfNulls(list.size); labelPos = arrayOfNulls(list.size); labelDepth = BooleanArray(list.size) }
                var n = 0; var warp = 0
                for (w in list) {
                    if (w.type == WaypointType.ETHERWARP) warp++
                    val title = if (num && w.type == WaypointType.ETHERWARP) w.title?.let { "§6$warp §r$it" } ?: "§6$warp" else w.title ?: continue
                    if (!w.isClicked) { labelText[n] = title; labelPos[n] = w.blockPos.center.add(0.0, 0.1 * sc, 0.0); labelDepth[n] = w.depth; n++ }
                }
                labelCount = n
            }
            for (i in 0 until labelCount) event.drawText(labelText[i]!!, labelPos[i]!!, sc, labelDepth[i])
        }
        if (DungeonWaypoints.allowEdits) WaypointEditor.drawCursor(event)
    }
}
internal object WaypointEditor {
    private var cursorBase: Color? = null; private var cursorRgba = 0; private var cursorColor: Color? = null
    fun drawCursor(event: RenderExtractEvent) {
        val pos = target() ?: return; val base = DungeonWaypoints.color
        if (base !== cursorBase || base.rgba != cursorRgba) { cursorBase = base; cursorRgba = base.rgba; cursorColor = base.withAlpha(0.3f) }
        event.drawStyledBox(boxAt(pos).move(pos), cursorColor!!, if (DungeonWaypoints.filled) BoxStyle.FILLED else BoxStyle.OUTLINE, DungeonWaypoints.depthCheck)
    }
    fun onInput(event: InputEvent) {
        val key = event.key; if (key.value != InputConstants.MOUSE_BUTTON_RIGHT || key.type != InputConstants.Type.MOUSE || mc.gui.screen() != null) return
        SecretWaypoints.aimEtherwarp(); if (!DungeonWaypoints.allowEdits) return; val room = DungeonUtils.currentRoom ?: return; val pos = target() ?: return
        val rel = room.getRelativeCoords(pos); val own = WaypointStore.editable(room) ?: return
        if (WaypointView.visible(room).any { it.blockPos == pos } && own.none { it.blockPos == rel }) return modMessage("§eThat waypoint belongs to another active pack. Switch edit packs to change it.")
        if (DungeonWaypoints.allowTextEdit && mc.player?.isCrouching == true) {
            val box = room.getRelativeAABB(boxAt(pos)); mc.setScreenAndShow(TextPromptScreen("Waypoint Name") { text -> own.removeIf { it.blockPos == rel }; own.add(newWaypoint(rel, box, text)); devMessage("Added waypoint with $text at $rel"); WaypointStore.roomEdited(room); mc.gui.setScreen(null) }); return
        }
        if (own.removeIf { it.blockPos == rel }) devMessage("Removed waypoint at $rel") else { own.add(newWaypoint(rel, room.getRelativeAABB(boxAt(pos)))); devMessage("Added waypoint at $rel") }; WaypointStore.roomEdited(room)
    }
    fun target() = when (val hit = mc.hitResult) { is BlockHitResult -> hit.blockPos; else -> if (hit?.type == HitResult.Type.MISS) Etherwarp.getEtherPos(mc.player?.position(), 5.0, returnEnd = true).pos else null }
    private fun newWaypoint(rel: BlockPos, box: AABB, title: String? = null) = DungeonWaypoint(rel, DungeonWaypoints.color.copy(), DungeonWaypoints.filled, DungeonWaypoints.depthCheck, box, title, DungeonWaypoints.waypointType.takeIf { it != WaypointType.NONE })
    private fun boxAt(pos: BlockPos) = with(DungeonWaypoints) { if (useBlockSize) pos.getBlockBounds() ?: AABB(BlockPos.ZERO) else AABB(BlockPos.ZERO).inflate((sizeX - 1.0) / 2.0, (sizeY - 1.0) / 2.0, (sizeZ - 1.0) / 2.0) }
}
internal object EditorHud {
    private val exampleText by lazy { "§fType: §5Normal§7, §r#${Colors.MINECRAFT_RED.hex()}§7, §3Outline§7, §cThrough Walls§7, §2Block Size" }
    private var viewed: DungeonWaypoint? = null; private var viewedText = ""; private var nextType: WaypointType? = null; private var nextRgba = 0
    private var nextFilled = false; private var nextDepth = false; private var nextBlockSize = false; private var nextX = 0.0; private var nextY = 0.0; private var nextZ = 0.0; private var nextText = ""
    private var widthOf: String? = null; private var width = 0
    fun draw(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int> {
        if (example) return g.panel("§fEditing Waypoints §8|§f Placing", exampleText, Colors.MINECRAFT_RED)
        if (!DungeonWaypoints.allowEdits) return 0 to 0; val room = DungeonUtils.currentRoom ?: return 0 to 0; val pos = WaypointEditor.target() ?: return 0 to 0
        val hovered = WaypointView.visible(room).firstOrNull { it.blockPos == pos }
        return if (hovered != null) g.panel("§fEditing Waypoints §8|§f Viewing", describe(hovered), hovered.color) else g.panel("§fEditing Waypoints §8|§f Placing", describeNext(), DungeonWaypoints.color)
    }
    private fun GuiGraphicsExtractor.panel(title: String, body: String, color: Color): Pair<Int, Int> { if (body !== widthOf) { widthOf = body; width = mc.font.width(body) }; text(body, 0, 10, color); centeredText(mc.font, title, width / 2, 0, Colors.WHITE.rgba); return width to 19 }
    private fun formatDesc(type: String, color: Color, filled: Boolean, depth: Boolean, title: String?, blockSize: Boolean, sx: Double, sy: Double, sz: Double) = buildString {
        append("§fType: §5").append(type).append("§7, §r#").append(color.hex()).append("§7"); title?.takeIf(String::isNotBlank)?.let { append(", §fTitle: §a").append(it).append("§7") }
        append(if (filled) ", §2Filled" else ", §3Outline").append(if (depth) "§7, §2Depth Check" else "§7, §cThrough Walls")
        if (blockSize) append("§7, §2Block Size") else append("§7, §3Size: ").append(sx.toFixed(2)).append('x').append(sy.toFixed(2)).append('x').append(sz.toFixed(2))
    }
    private fun describe(w: DungeonWaypoint): String { if (w === viewed) return viewedText; viewed = w; val b = w.aabb; return formatDesc(w.type?.label ?: "None", w.color, w.filled, w.depth, w.title, false, b.maxX - b.minX, b.maxY - b.minY, b.maxZ - b.minZ).also { viewedText = it } }
    private fun describeNext(): String = with(DungeonWaypoints) {
        val rgba = color.rgba; if (waypointType === nextType && rgba == nextRgba && filled == nextFilled && depthCheck == nextDepth && useBlockSize == nextBlockSize && sizeX == nextX && sizeY == nextY && sizeZ == nextZ && nextText.isNotEmpty()) return nextText
        nextType = waypointType; nextRgba = rgba; nextFilled = filled; nextDepth = depthCheck; nextBlockSize = useBlockSize; nextX = sizeX; nextY = sizeY; nextZ = sizeZ
        return formatDesc(waypointType.label, color, filled, depthCheck, null, useBlockSize, sizeX, sizeY, sizeZ).also { nextText = it }
    }
}
