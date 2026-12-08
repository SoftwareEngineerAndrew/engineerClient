package com.adm.features.impl.dungeon.map

import com.adm.AdmMod.mc
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.render.*
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.lcm.LcmStyle
import com.engineerclient.mapicons.*
import com.engineerclient.mappred.MapPrediction
import com.engineerclient.mimic.MimicFinder
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.*

private const val GRID = 20
private val questionIcon = Identifier.fromNamespaceAndPath("engineerclient", "map/question.png")
private val lcmSelfMarker = Identifier.fromNamespaceAndPath("engineerclient", "dtmap/self_marker.png")
private val greyText = Color(100, 100, 100).rgba
private val fallbackRoomColor = Color(60, 60, 60)

internal class RoomLabel(val mode: DungeonMap.RoomTextOption, val data: RoomData?, val found: Int, val lines: List<String>)

fun GuiGraphicsExtractor.fillRoom(room: DungeonRoom, color: Int) {
    val s = MapSizes.room(); val x = room.topLeft.x * GRID; val y = room.topLeft.z * GRID; val two = GRID + s
    when (room.shape) {
        RoomShape.OneByOne -> fill(x, y, x + s, y + s, color); RoomShape.TwoByTwo -> fill(x, y, x + two, y + two, color)
        RoomShape.L -> when (room.rotation) {
            RoomRotation.WEST -> { fill(x, y, x + two, y + s, color); fill(x, y + s, x + s, y + two, color) }
            RoomRotation.NORTH -> { fill(x, y, x + two, y + s, color); fill(x + GRID, y + s, x + two, y + two, color) }
            else -> { fill(x, y, x + s, y + two, color); fill(x + s, y + GRID, x + two, y + two, color) }
        }
        else -> { val long = (room.shape.tileAmount - 1) * GRID + s; if (room.rotation == RoomRotation.SOUTH) fill(x, y, x + long, y + s, color) else fill(x, y, x + s, y + long, color) }
    }
}

fun GuiGraphicsExtractor.renderMap(rooms: Collection<DungeonRoom>, doors: Collection<DungeonDoor>, pathHints: Collection<DungeonTile>, live: Boolean = true) {
    drawDoors(doors)
    for (room in rooms) if (room.isViewable) fillRoom(room, ((if (live) MimicFinder.roomColor(room) else null) ?: if (room.mapSeen || room.type == RoomType.ENTRANCE) roomTypeColor(room.type) else DungeonMap.pendingRoomColor).rgba)
    val shift = MapSizes.shift(); for (room in rooms) drawLabel(room, shift); if (live && !MapPrediction.render(this)) drawUnknowns(pathHints, rooms, shift)
}
private fun GuiGraphicsExtractor.drawDoors(doors: Collection<DungeonDoor>) {
    val s = MapSizes.room(); val gap = GRID - s; if (gap <= 0) return; val width = MapSizes.door(); val inset = (s - width) / 2f; val whole = (s - width) % 2 == 0
    for (door in doors) {
        val x = door.position.x * GRID; val y = door.position.z * GRID; val across = door.rotation == DoorRotation.Horizontal; val w = if (across) gap else width; val h = if (across) width else gap; val rgba = door.color.rgba
        if (whole) { val l = x + if (across) s else inset.toInt(); val t = y + if (across) inset.toInt() else s; fill(l, t, l + w, t + h, rgba) }
        else { pose().pushMatrix(); pose().translate(x + if (across) s.toFloat() else inset, y + if (across) inset else s.toFloat()); fill(0, 0, w, h, rgba); pose().popMatrix() }
    }
}
private fun GuiGraphicsExtractor.drawUnknowns(hints: Collection<DungeonTile>, rooms: Collection<DungeonRoom>, shift: Float) {
    val guessing = !DungeonMap.disablePred; var inCol = -1; var outCol = -1; var hintMask = 0L
    for (hint in hints) {
        val pos = hint.position; if (pos.x in 0..5 && pos.z in 0..5) hintMask = hintMask or (1L shl (pos.z * 6 + pos.x)); val room = hint.room; if (room != null && room.walkedInto) continue
        when {
            room != null && room.type == RoomType.BLOOD -> guessTile(pos, 1, dim(DungeonMap.bloodRoomColor), 0, 0, shift)
            guessing && room != null && room.isKnown1x1 -> { if (inCol < 0) { inCol = SpecialColumn.guessCode(true); outCol = SpecialColumn.guessCode(false) }; guessTile(pos, if (pos.x == SpecialColumn.column) inCol else outCol, shift) }
            else -> guessTile(pos, 1, DungeonMap.unknownRoomColor.rgba, 0, 0, shift)
        }
    }
    if (guessing) for (room in rooms) if (room.isKnown1x1 && !room.isViewable) for (pos in room.tiles) {
        if (pos.x in 0..5 && pos.z in 0..5 && (hintMask and (1L shl (pos.z * 6 + pos.x))) != 0L) continue
        if (inCol < 0) { inCol = SpecialColumn.guessCode(true); outCol = SpecialColumn.guessCode(false) }; guessTile(pos, if (pos.x == SpecialColumn.column) inCol else outCol, shift)
    }
}
private fun GuiGraphicsExtractor.guessTile(pos: IVec2, code: Int, shift: Float) {
    val n = SpecialColumn.guessCount(code); fun shade(i: Int) = SpecialColumn.kindColor(SpecialColumn.guessKind(code, i)).let { if (n == 1) it.rgba else dim(it) }
    guessTile(pos, n, shade(0), if (n > 1) shade(1) else 0, if (n > 2) shade(2) else 0, shift)
}
private fun GuiGraphicsExtractor.guessTile(pos: IVec2, parts: Int, a: Int, b: Int, c: Int, shift: Float) {
    val s = MapSizes.room(); val x = pos.x * GRID; val y = pos.z * GRID
    when (parts) { 1 -> fill(x, y, x + s, y + s, a); 2 -> { val m = x + s / 2; fill(x, y, m, y + s, a); fill(m, y, x + s, y + s, b) }; 3 -> { val t = s / 3; fill(x, y, x + t, y + s, a); fill(x + t, y, x + t * 2, y + s, b); fill(x + t * 2, y, x + s, y + s, c) } }
    if (MapIcons.showQuestionMarks) blit(RenderPipelines.GUI_TEXTURED, questionIcon, x + Math.round(shift) + 2, y + Math.round(shift) + 2, 12f, 12f, 12, 12, 12, 12)
}
private fun GuiGraphicsExtractor.drawLabel(room: DungeonRoom, shift: Float) {
    if (room.type == RoomType.UNDISCOVERED || room.type == RoomType.FAIRY || room.type == RoomType.ENTRANCE || room.type == RoomType.BLOOD) return
    val mode = DungeonMap.roomText; val maxSecrets = room.data?.maxSecrets ?: 0; val center = room.center ?: return
    if (!room.shouldShowName || mode == DungeonMap.RoomTextOption.CHECKMARKS || (mode == DungeonMap.RoomTextOption.ROOM_SECRETS && maxSecrets == 0)) { MapIcons.drawCheckmark(this, room.checkmark, center.x + Math.round(shift), center.z + Math.round(shift)); return }
    val lines = labelLines(room, mode, maxSecrets) ?: return
    val color = when (room.checkmark) { MapCheckmark.GREEN -> Colors.MINECRAFT_GREEN.rgba; MapCheckmark.WHITE -> Colors.WHITE.rgba; MapCheckmark.RED -> Colors.MINECRAFT_RED.rgba; else -> greyText }
    val font = mc.font; val lh = font.lineHeight; val sc = DungeonMap.textScaling; val top = center.z.toFloat() - (lines.size - 1) * lh * sc / 2f
    pose().pushMatrix(); pose().translate(shift, shift); for (i in lines.indices) { pose().pushMatrix(); pose().translate(center.x.toFloat(), top + i * lh * sc); pose().scale(sc); centeredText(font, lines[i], 0, -lh / 2, color); pose().popMatrix() }; pose().popMatrix()
}
private fun labelLines(room: DungeonRoom, mode: DungeonMap.RoomTextOption, maxSecrets: Int): List<String>? {
    val found = room.foundSecrets ?: Int.MIN_VALUE; val cached = room.label; if (cached != null && cached.mode == mode && cached.data === room.data && cached.found == found) return cached.lines.ifEmpty { null }
    val sec = if (maxSecrets > 0) " ${room.foundSecrets ?: "?"}/${room.data?.maxSecrets}" else ""
    val lines = when (mode) { DungeonMap.RoomTextOption.BOTH -> "${room.name}$sec"; DungeonMap.RoomTextOption.ROOM_NAME -> room.name; DungeonMap.RoomTextOption.ROOM_SECRETS -> sec; DungeonMap.RoomTextOption.CHECKMARKS -> null }?.trim()?.split(" ") ?: emptyList()
    return lines.also { room.label = RoomLabel(mode, room.data, found, it) }.ifEmpty { null }
}
private fun dim(c: Color) = with(Color.Companion) { c.darkerRgba(0.5f) }
fun GuiGraphicsExtractor.renderPlayers() {
    val self = mc.player; val held = self?.mainHandItem?.itemId; val showNames = held == "INFINITE_SPIRIT_LEAP" || held == "SPIRIT_LEAP"; val back = 4 + DungeonMap.playerHeadBackgroundScale
    for (mate in DungeonUtils.dungeonTeammatesNoSelf) {
        if (mate.isDead) continue; val e = mate.entity; pose().pushMatrix()
        if (e != null) pose().translate(mapX(e.renderX.toFloat()), mapX(e.renderZ.toFloat())) else pose().translate((mate.mapPos.x + 128) / 2f - DungeonScan.startX, (mate.mapPos.z + 128) / 2f - DungeonScan.startY)
        if (showNames) { pose().pushMatrix(); pose().scale(DungeonMap.playerNamesScaling); centeredText(mc.font, mate.name, 0, 8, DungeonMap.playerNameColor.rgba); pose().popMatrix() }
        pose().rotate(Math.toRadians(180.0 + mate.renderYaw).toFloat())
        val skin = mate.playerSkin; if (skin != null) { pose().scale(DungeonMap.playerHeadScale); fill(-back, -back, back, back, mate.clazz.color.rgba); PlayerFaceExtractor.extractRenderState(this, skin, -4, -4, 8) }; pose().popMatrix()
    }
    nextStratum(); pose().pushMatrix(); val (sx, sz) = playerRenderPosition(self, IVec2(0, 0)); pose().translate(sx, sz); pose().rotate(Math.toRadians(180.0 + (self?.yRot ?: 0f)).toFloat())
    if (DungeonMap.playerHead) { val skin = self?.skin; if (skin != null) { pose().scale(DungeonMap.playerHeadScale); fill(-back, -back, back, back, DungeonUtils.currentDungeonPlayer.clazz.color.rgba); PlayerFaceExtractor.extractRenderState(this, skin, -4, -4, 8) } }
    else { pose().scale(DungeonMap.playerPointerScale); selfArrow(LcmStyle.ownMarkerColor.value.rgba) }
    pose().popMatrix()
}
private val arrowOutlineId = Identifier.fromNamespaceAndPath("engineerclient", "dynamic/map_arrow_outline")
private val arrowFillId = Identifier.fromNamespaceAndPath("engineerclient", "dynamic/map_arrow_fill")
private const val ARROW_TEX_SIZE = 128; private const val ARROW_HALF_EXTENT = 5f; private const val ARROW_OUTLINE_GROW = 0.75f
@Volatile private var arrowTexturesRegistered = false
@Volatile private var precomputedArrowPixels: Pair<IntArray, IntArray>? = null

private fun pointInArrowPoly(x: Float, y: Float, poly: Array<FloatArray>): Boolean {
    var inside = false; var j = poly.size - 1
    for (i in poly.indices) {
        val xi = poly[i][0]; val yi = poly[i][1]; val xj = poly[j][0]; val yj = poly[j][1]
        if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside; j = i
    }
    return inside
}
private fun distToSegmentSq(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
    val abx = bx - ax; val aby = by - ay; val lenSq = abx * abx + aby * aby
    if (lenSq <= 1e-8f) return (px - ax) * (px - ax) + (py - ay) * (py - ay)
    val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
    val dx = px - (ax + t * abx); val dy = py - (ay + t * aby); return dx * dx + dy * dy
}
private fun computeArrowPixels(): Pair<IntArray, IntArray> {
    val poly = arrayOf(floatArrayOf(0f, -4.25f), floatArrayOf(3.25f, 3.75f), floatArrayOf(0f, 1.75f), floatArrayOf(-3.25f, 3.75f))
    val growSq = ARROW_OUTLINE_GROW * ARROW_OUTLINE_GROW; val outline = IntArray(ARROW_TEX_SIZE * ARROW_TEX_SIZE); val fill = IntArray(ARROW_TEX_SIZE * ARROW_TEX_SIZE)
    val scale = (ARROW_HALF_EXTENT * 2f) / ARROW_TEX_SIZE
    for (py in 0 until ARROW_TEX_SIZE) {
        val row = py * ARROW_TEX_SIZE
        for (px in 0 until ARROW_TEX_SIZE) {
            var fillHits = 0; var outlineHits = 0
            for (sy in 0 until 4) {
                val y = -ARROW_HALF_EXTENT + (py + (sy + 0.5f) * 0.25f) * scale
                for (sx in 0 until 4) {
                    val x = -ARROW_HALF_EXTENT + (px + (sx + 0.5f) * 0.25f) * scale
                    if (pointInArrowPoly(x, y, poly)) { fillHits++; outlineHits++ }
                    else for (i in poly.indices) { val a = poly[i]; val b = poly[(i + 1) % poly.size]; if (distToSegmentSq(x, y, a[0], a[1], b[0], b[1]) <= growSq) { outlineHits++; break } }
                }
            }
            if (fillHits > 0) fill[row + px] = 0x00FFFFFF or (Math.round(fillHits * (255f / 16f)).coerceIn(0, 255) shl 24)
            if (outlineHits > 0) outline[row + px] = 0x00FFFFFF or (Math.round(outlineHits * (255f / 16f)).coerceIn(0, 255) shl 24)
        }
    }
    return outline to fill
}
fun precomputeMapArrowPixels() { if (precomputedArrowPixels == null) precomputedArrowPixels = computeArrowPixels() }
fun warmDungeonMapTextures() { ensureArrowTextures(); mc.textureManager.getTexture(questionIcon); mc.textureManager.getTexture(lcmSelfMarker); MapIcons.warmTextures(); LcmStyle.warmTextures() }
private fun ensureArrowTextures() {
    if (arrowTexturesRegistered) return; arrowTexturesRegistered = true
    val (outline, fill) = precomputedArrowPixels ?: computeArrowPixels().also { precomputedArrowPixels = it }
    val imgOutline = NativeImage(ARROW_TEX_SIZE, ARROW_TEX_SIZE, true); val imgFill = NativeImage(ARROW_TEX_SIZE, ARROW_TEX_SIZE, true)
    for (py in 0 until ARROW_TEX_SIZE) { val row = py * ARROW_TEX_SIZE; for (px in 0 until ARROW_TEX_SIZE) {
        val o = outline[row + px]; if (o != 0) imgOutline.setPixel(px, py, o); val f = fill[row + px]; if (f != 0) imgFill.setPixel(px, py, f)
    } }
    mc.textureManager.register(arrowOutlineId, DynamicTexture({ "ec_map_arrow_outline" }, imgOutline)); mc.textureManager.register(arrowFillId, DynamicTexture({ "ec_map_arrow_fill" }, imgFill))
}
private val vanillaMarker = arrayOf("....1...", "...1b1..", "...1e1..", "..1efe1.", "..1fff1.", "..1efe1.", "..1beb1.", "...111..")
private val legacyMarker = arrayOf("....1...", "...1b1..", "..1beb1.", "..1efe1.", "..1efe1.", "..1beb1.", "...111..", "........")
private fun GuiGraphicsExtractor.pixelMarker(rows: Array<String>, color: Int) {
    for (y in rows.indices) for (x in 0..7) {
        val shade = when (rows[y][x]) { 'b' -> 0xBC; 'e' -> 0xE0; 'f' -> 0xFF; '1' -> 0; else -> continue }
        val c = if (shade == 0) 0xFF000000.toInt() else (color and 0xFF000000.toInt()) or (((color shr 16 and 0xFF) * shade / 255) shl 16) or (((color shr 8 and 0xFF) * shade / 255) shl 8) or ((color and 0xFF) * shade / 255)
        fill(x - 4, y - 4, x - 3, y - 3, c)
    }
}
fun GuiGraphicsExtractor.selfArrow(color: Int) {
    when (DungeonMap.pointerStyle) {
        DungeonMap.PointerStyle.VANILLA -> return pixelMarker(vanillaMarker, color); DungeonMap.PointerStyle.LEGACY -> return pixelMarker(legacyMarker, color)
        DungeonMap.PointerStyle.LCM -> return blit(RenderPipelines.GUI_TEXTURED, lcmSelfMarker, 5, 5, 10f, 10f, -10, -10, 10, 10, DungeonMap.lcmPointerColor.rgba)
        DungeonMap.PointerStyle.ADM -> {}
    }
    ensureArrowTextures(); blit(RenderPipelines.GUI_TEXTURED, arrowOutlineId, -5, -5, 0f, 0f, 10, 10, 10, 10, DungeonMap.pointerOutline.rgba); blit(RenderPipelines.GUI_TEXTURED, arrowFillId, -5, -5, 0f, 0f, 10, 10, 10, 10, color)
}
private fun playerRenderPosition(entity: Player?, mapPos: IVec2) = if (entity != null) mapX(entity.renderX.toFloat()) to mapX(entity.renderZ.toFloat()) else (mapPos.x + 128) / 2f - DungeonScan.startX to (mapPos.z + 128) / 2f - DungeonScan.startY
private fun mapX(world: Float) = (world + 200f) * GRID / 32f
fun buildExampleRooms(): List<DungeonRoom> {
    val n = MapCheckmark.NONE; val w = MapCheckmark.WHITE; val g = MapCheckmark.GREEN; val N = RoomRotation.NORTH; val S = RoomRotation.SOUTH; val E = RoomRotation.EAST; val W = RoomRotation.WEST
    fun r(t: RoomType, x: Int, z: Int, rot: RoomRotation, m: MapCheckmark, ent: Boolean, core: Int? = null) = DungeonRoom(t, IVec2(x, z), core?.let(RoomData::getRoomData)).apply { data?.let { shape = it.shape }; rotation = rot; checkmark = m; walkedInto = ent; mapSeen = true }
    return listOf(r(RoomType.ENTRANCE, 2, 0, N, g, true), r(RoomType.NORMAL, 0, 0, W, n, true, 1051405699), r(RoomType.PUZZLE, 1, 0, N, n, true, 379499781), r(RoomType.NORMAL, 3, 0, W, w, true, 90256084), r(RoomType.NORMAL, 4, 0, S, n, true, 1024359556), r(RoomType.NORMAL, 1, 1, S, w, true, 1250712883), r(RoomType.NORMAL, 4, 1, S, n, true, 950592972), r(RoomType.NORMAL, 1, 3, N, w, true, -333637832), r(RoomType.FAIRY, 2, 3, S, g, true), r(RoomType.CHAMPION, 4, 3, S, g, false, -1334473473), r(RoomType.TRAP, 5, 3, N, g, false, 1590699551), r(RoomType.PUZZLE, 0, 4, W, n, true, 799715466), r(RoomType.NORMAL, 1, 4, E, w, true, 1484939648), r(RoomType.NORMAL, 2, 4, W, w, true, -1764045332), r(RoomType.NORMAL, 3, 4, N, n, false, 76347246), r(RoomType.NORMAL, 4, 4, W, n, false, -1899702429), r(RoomType.NORMAL, 5, 4, W, w, false, -151940807), r(RoomType.NORMAL, 0, 5, S, w, true, 259768244), r(RoomType.BLOOD, 2, 5, E, n, true), r(RoomType.NORMAL, 3, 5, S, n, false, 222124420))
}
fun buildExampleDoors(): List<DungeonDoor> {
    val h = DoorRotation.Horizontal; val v = DoorRotation.Vertical; val p = DungeonMap.normalDoorColor; fun d(x: Int, z: Int, rot: DoorRotation, c: Color, t: DoorType = DoorType.Normal) = DungeonDoor(IVec2(x, z), rot, t, c)
    return listOf(d(2, 0, v, DungeonMap.entranceRoomColor), d(1, 0, v, DungeonMap.puzzleRoomColor), d(0, 1, h, p), d(2, 2, h, p), d(1, 2, v, p), d(4, 0, v, p), d(3, 1, h, p), d(3, 3, v, p), d(1, 3, h, DungeonMap.fairyDoorColor, DoorType.Fairy), d(2, 3, v, p), d(4, 3, v, DungeonMap.championRoomColor), d(5, 3, v, DungeonMap.trapRoomColor), d(0, 4, h, DungeonMap.puzzleRoomColor), d(1, 4, h, p), d(1, 4, v, p), d(3, 4, h, p), d(3, 4, v, p), d(5, 4, v, p), d(1, 5, h, DungeonMap.bloodDoorColor, DoorType.Blood))
}
internal fun roomTypeColor(type: RoomType) = when (type) { RoomType.NORMAL -> DungeonMap.normalRoomColor; RoomType.PUZZLE -> DungeonMap.puzzleRoomColor; RoomType.TRAP -> DungeonMap.trapRoomColor; RoomType.BLOOD -> DungeonMap.bloodRoomColor; RoomType.ENTRANCE -> DungeonMap.entranceRoomColor; RoomType.FAIRY -> DungeonMap.fairyRoomColor; RoomType.CHAMPION -> DungeonMap.championRoomColor; RoomType.RARE -> DungeonMap.rareRoomColor; else -> fallbackRoomColor }
