package com.engineerclient.lcm

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.*
import com.adm.features.impl.dungeon.map.*
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import com.adm.utils.skyblock.dungeon.*
import com.engineerclient.EngineerClient
import com.engineerclient.mappred.MapPrediction
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.PlayerSkin
import java.util.IdentityHashMap

object LcmStyle {
    private val style = BooleanSetting("LCM Style", false, desc = "Draws the map like LCM's map: its doors, room text, Prince crowns and player heads, in the colors below.")
    internal val borderWidth = NumberSetting("Outline Width", 1, 1..5, 1, desc = "How thick the map's outline is in LCM Style.").withDependency { style.value }
    private val princeCrowns = BooleanSetting("Prince Crowns", true, desc = "Crowns on opened rooms that can still have a Prince.").withDependency { style.value }
    private val lockedChests = BooleanSetting("Locked Chests", true, desc = "A lock on rooms where someone found a locked chest.").withDependency { style.value }
    internal val ownMarkerColor = ColorSetting("Own Marker Color", Color(0xFFFFFFFF.toInt()), true, desc = "Your own marker on the map, when it isn't your head.")

    private const val ROOM = 16; private const val TILE = 20; private const val DOOR = 9; private const val DARKEN = 0.4f
    private val PAD: Int get() = com.engineerclient.mapicons.MapSizes.padding() ?: 5
    private val BACKGROUND: Int get() = DungeonMap.backgroundColor.rgba
    val UNOPENED: Int get() = DungeonMap.unknownRoomColor.rgba; val BLOOD: Int get() = DungeonMap.bloodRoomColor.rgba
    val NORMAL: Int get() = DungeonMap.normalRoomColor.rgba; val PUZZLE: Int get() = DungeonMap.puzzleRoomColor.rgba
    val CHAMPION: Int get() = DungeonMap.championRoomColor.rgba; val TRAP: Int get() = DungeonMap.trapRoomColor.rgba
    private val ENTRANCE: Int get() = DungeonMap.entranceRoomColor.rgba
    val FAIRY: Int get() = DungeonMap.fairyRoomColor.rgba; val RARE: Int get() = DungeonMap.rareRoomColor.rgba
    const val WITHER = 0xFF000000.toInt(); private const val NO_CLASS = 0xB2000000.toInt()

    private val crown = Identifier.fromNamespaceAndPath("engineerclient", "dtmap/prince_crown_ziyno.png")
    internal val princeRooms = setOf("Big Red Flag", "Chambers", "Doors", "Flags", "Grass Ruin", "Leaves", "Market", "Pirate", "Quartz Knight", "Red Blue", "Skull", "Sloth", "Supertall", "Waterfall", "Withermancer")
    private val leapMenus = setOf("Spirit Leap", "Teleport to Player")
    private val exampleRooms by lazy { buildExampleRooms() }; private val exampleDoors by lazy { buildExampleDoors() }
    private var failed = false; private val NONE = 0 to 0; private var size = NONE
    private val disableBoss by lazy { DungeonMap.settings["Disable in Boss"] as? BooleanSetting }

    fun install() { listOf(style, borderWidth, princeCrowns, lockedChests, ownMarkerColor).forEach(DungeonMap::registerSetting) }
    @JvmStatic fun active(): Boolean = style.value
    internal fun disableInBoss(): Boolean = disableBoss?.value ?: true
    internal fun mapWidth(example: Boolean): Int = cols(example) * TILE - (TILE - ROOM) + PAD * 2
    internal fun mapSize(example: Boolean): Pair<Int, Int> = cols(example) to rows(example)
    internal fun cols(example: Boolean): Int = if (example) 6 else when (DungeonUtils.floor?.floorNumber) { 0, 1 -> 4; 2, 3 -> 5; else -> if (DungeonScan.startX == 5) 6 else 5 }
    internal fun rows(example: Boolean): Int = if (example) 6 else when (DungeonUtils.floor?.floorNumber) { 0 -> 4; 1, 2, 3 -> 5; else -> if (DungeonScan.startY == 5) 6 else 5 }

    fun warmTextures() { mc.textureManager.getTexture(crown) }

    @JvmStatic fun render(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int>? {
        if (!example && !DungeonUtils.inDungeons) return NONE
        if (failed) return null
        val width = mapWidth(example); val height = rows(example) * TILE - (TILE - ROOM) + PAD * 2
        g.pose().pushMatrix()
        try {
            g.fill(0, 0, width, height, BACKGROUND); border(g, width, height); g.pose().translate(PAD.toFloat(), PAD.toFloat())
            if (example) drawMap(g, exampleRooms, exampleDoors, emptyList(), true)
            else {
                drawMap(g, DungeonScan.rooms, DungeonScan.doors.values, DungeonScan.pathHints, false)
                if (!DungeonUtils.inBoss) {
                    if (io.github.aeterna.gui.RetainedHudCache.capturingLayer() == io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS) {
                        com.engineerclient.hud.EngineerHudCache.recordLiveMapPlayersPose(g.pose(), lcmStyle = true)
                    } else drawPlayers(g)
                }
            }
        } catch (t: Throwable) {
            if (t is ConcurrentModificationException) io.github.aeterna.gui.RetainedHudCache.invalidateLayer(io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS)
            else { failed = true; EngineerClient.logger.error("[ec] LCM Style failed, ADM draws the map", t) }
            return width to height
        } finally { g.pose().popMatrix() }
        if (size.first != width || size.second != height) size = width to height
        return size
    }


    private fun drawMap(g: GuiGraphicsExtractor, rooms: Collection<DungeonRoom>, doors: Collection<DungeonDoor>, hints: Collection<DungeonTile>, example: Boolean) {
        for (room in rooms) {
            if (!room.isViewable) continue
            val color = com.engineerclient.mimic.MimicFinder.roomColor(room)?.rgba ?: if (room.checkmark == MapCheckmark.QUESTION_MARK) (if (room.type == RoomType.BLOOD) darker(BLOOD) else UNOPENED) else roomColor(room.type)
            if (room.tiles.isEmpty()) g.fillRoom(room, color) else fillTiles(g, room, color)
            val crowned = princeCrowns.value && opened(room) && room.shouldShowName && room.name in princeRooms && !DungeonUtils.princeKilled
            if (crowned) drawCrown(g, room)
            if (lockedChests.value && !example && LockedChests.has(room)) drawLock(g, room, crowned)
        }
        if (!example && !MapPrediction.render(g, lcm = true)) drawUnopened(g, hints)
        for (door in doors) drawDoor(g, door, example)
        for (room in rooms) drawName(g, room)
    }

    private fun roomColor(type: RoomType): Int = when (type) {
        RoomType.BLOOD -> BLOOD; RoomType.NORMAL -> NORMAL; RoomType.PUZZLE -> PUZZLE; RoomType.CHAMPION -> CHAMPION
        RoomType.TRAP -> TRAP; RoomType.ENTRANCE -> ENTRANCE; RoomType.FAIRY -> FAIRY; RoomType.RARE -> RARE; else -> UNOPENED
    }

    private fun typeOf(c: Color): RoomType = when (c.rgba) {
        DungeonMap.puzzleRoomColor.rgba -> RoomType.PUZZLE; DungeonMap.trapRoomColor.rgba -> RoomType.TRAP
        DungeonMap.championRoomColor.rgba -> RoomType.CHAMPION; DungeonMap.entranceRoomColor.rgba -> RoomType.ENTRANCE
        DungeonMap.bloodRoomColor.rgba, DungeonMap.bloodDoorColor.rgba -> RoomType.BLOOD
        DungeonMap.fairyRoomColor.rgba, DungeonMap.fairyDoorColor.rgba -> RoomType.FAIRY; else -> RoomType.NORMAL
    }

    private fun border(g: GuiGraphicsExtractor, width: Int, height: Int) {
        val c = DungeonMap.backgroundOutline.rgba; if (c ushr 24 == 0) return
        val w = borderWidth.value.coerceIn(1, minOf(width, height) / 2)
        g.fill(0, 0, width, w, c); g.fill(0, height - w, width, height, c); g.fill(0, w, w, height - w, c); g.fill(width - w, w, width, height - w, c)
    }

    fun darker(c: Int, m: Float = DARKEN): Int =
        (c and 0xFF000000.toInt()) or (((c shr 16 and 255) * m).toInt() shl 16) or (((c shr 8 and 255) * m).toInt() shl 8) or ((c and 255) * m).toInt()
    internal fun opened(room: DungeonRoom?): Boolean = room != null && room.isViewable && room.checkmark != MapCheckmark.QUESTION_MARK
    internal fun knownName(room: DungeonRoom): String? = room.name?.takeIf { room.shouldShowName || opened(room) }

    private fun fillTiles(g: GuiGraphicsExtractor, room: DungeonRoom, color: Int) {
        var mask = 0L; for (t in room.tiles) if (t.x in 0..5 && t.z in 0..5) mask = mask or (1L shl (t.z * 6 + t.x))
        for (t in room.tiles) {
            val x = t.x * TILE; val z = t.z * TILE; g.fill(x, z, x + ROOM, z + ROOM, color)
            val right = t.x < 5 && t.z in 0..5 && (mask and (1L shl (t.z * 6 + t.x + 1))) != 0L
            val down = t.x in 0..5 && t.z < 5 && (mask and (1L shl ((t.z + 1) * 6 + t.x))) != 0L
            if (right) g.fill(x + ROOM, z, x + TILE, z + ROOM, color)
            if (down) g.fill(x, z + ROOM, x + ROOM, z + TILE, color)
            if (right && down && (mask and (1L shl ((t.z + 1) * 6 + t.x + 1))) != 0L) g.fill(x + ROOM, z + ROOM, x + TILE, z + TILE, color)
        }
    }

    private class Label {
        var option: DungeonMap.RoomTextOption? = null; var known: String? = null; var found = Int.MIN_VALUE; var max = -1
        var words: Array<String>? = null; var tileCount = -1; var placed = false; var cx = 0; var cz = 0
    }
    private val labels = IdentityHashMap<DungeonRoom, Label>()
    private fun labelOf(room: DungeonRoom): Label = labels[room] ?: run { if (labels.size >= 64) labels.clear(); Label().also { labels[room] = it } }

    private fun place(label: Label, room: DungeonRoom): Boolean {
        val tiles = room.tiles
        if (tiles.isEmpty()) { val c = room.center; label.tileCount = 0; label.placed = c != null; if (c != null) { label.cx = c.x; label.cz = c.z }; return label.placed }
        if (label.tileCount == tiles.size) return label.placed
        label.tileCount = tiles.size; label.placed = true
        val minX = tiles.minOf { it.x }; val maxX = tiles.maxOf { it.x }; val minZ = tiles.minOf { it.z }; val maxZ = tiles.maxOf { it.z }
        if (tiles.size == 3 && maxX - minX == 1 && maxZ - minZ == 1) {
            label.cx = minX * TILE + TILE / 2 + ROOM / 2; label.cz = (if (tiles.count { it.z == minZ } == 2) minZ else maxZ) * TILE + ROOM / 2
        } else { label.cx = (minX + maxX) * TILE / 2 + ROOM / 2; label.cz = (minZ + maxZ) * TILE / 2 + ROOM / 2 }
        return true
    }

    private fun words(label: Label, room: DungeonRoom): Array<String>? {
        val option = DungeonMap.roomText; val known = knownName(room); val found = room.foundSecrets ?: Int.MIN_VALUE + 1; val max = room.data?.maxSecrets ?: 0
        if (option === label.option && known == label.known && found == label.found && max == label.max) return label.words
        label.option = option; label.known = known; label.found = found; label.max = max
        val count = if (found == Int.MIN_VALUE + 1) "?" else found.toString()
        val text = when (option) {
            DungeonMap.RoomTextOption.CHECKMARKS -> null; DungeonMap.RoomTextOption.ROOM_NAME -> known
            DungeonMap.RoomTextOption.ROOM_SECRETS -> if (known != null && max > 0) "$count/$max" else null
            DungeonMap.RoomTextOption.BOTH -> known?.let { if (max > 0) "$it $count/$max" else it }
        }
        return text?.split(" ")?.toTypedArray().also { label.words = it }
    }

    private fun drawCrown(g: GuiGraphicsExtractor, room: DungeonRoom) {
        val last = room.tiles.maxByOrNull { it.x * 1000 + it.z } ?: return
        g.pose().pushMatrix(); g.pose().translate(last.x * TILE + 9f, last.z * TILE + 10f); g.pose().scale(0.7f)
        g.blit(RenderPipelines.GUI_TEXTURED, crown, 0, 0, 0f, 0f, 10, 10, 10, 10); g.pose().popMatrix()
    }

    private fun drawLock(g: GuiGraphicsExtractor, room: DungeonRoom, crowned: Boolean) {
        val last = room.tiles.maxByOrNull { it.x * 1000 + it.z } ?: return
        val x = last.x * TILE + if (crowned) 2 else 9; val y = last.z * TILE + 10
        g.fill(x + 2, y, x + 5, y + 1, 0xFFC8C8C8.toInt()); g.fill(x + 1, y + 1, x + 2, y + 3, 0xFFC8C8C8.toInt())
        g.fill(x + 5, y + 1, x + 6, y + 3, 0xFFC8C8C8.toInt()); g.fill(x, y + 3, x + 7, y + 7, 0xFFFFB300.toInt())
        g.fill(x + 3, y + 4, x + 4, y + 6, 0xFF3A2A00.toInt())
    }

    private fun drawUnopened(g: GuiGraphicsExtractor, hints: Collection<DungeonTile>) {
        codeInColumn = -1; codeElsewhere = -1; var hintMask = 0L
        for (hint in hints) {
            val pos = hint.position; if (pos.x in 0..5 && pos.z in 0..5) hintMask = hintMask or (1L shl (pos.z * 6 + pos.x))
            val room = hint.room; if (room?.walkedInto == true) continue
            val colors = when { room?.type == RoomType.BLOOD -> single(darker(BLOOD)); !DungeonMap.disablePred && room?.isKnown1x1 == true -> specialGuess(pos.x); else -> single(UNOPENED) }
            guessTile(g, pos.x * TILE, pos.z * TILE, colors)
        }
        if (DungeonMap.disablePred) return
        for (room in DungeonScan.rooms) if (room.isKnown1x1 && !room.isViewable) for (pos in room.tiles) {
            if (pos.x !in 0..5 || pos.z !in 0..5 || (hintMask and (1L shl (pos.z * 6 + pos.x))) == 0L) guessTile(g, pos.x * TILE, pos.z * TILE, specialGuess(pos.x))
        }
    }

    private val singleColor = IntArray(1); private val guessColors = arrayOf(IntArray(0), IntArray(1), IntArray(2), IntArray(3))
    private val guessTypes = arrayOfNulls<RoomType>(3); private var codeInColumn = -1; private var codeElsewhere = -1
    private fun single(color: Int): IntArray = singleColor.apply { set(0, color) }

    private fun specialGuess(column: Int): IntArray {
        val code = if (column == SpecialColumn.column) { if (codeInColumn < 0) codeInColumn = SpecialColumn.guessCode(true); codeInColumn }
        else { if (codeElsewhere < 0) codeElsewhere = SpecialColumn.guessCode(false); codeElsewhere }
        val n = SpecialColumn.guessCount(code)
        for (i in 0 until n) {
            val type = typeOf(SpecialColumn.kindColor(SpecialColumn.guessKind(code, i))); var j = i
            while (j > 0 && guessRank(guessTypes[j - 1]!!) > guessRank(type)) { guessTypes[j] = guessTypes[j - 1]; j-- }
            guessTypes[j] = type
        }
        return guessColors[n].also { out -> for (i in 0 until n) out[i] = darker(roomColor(guessTypes[i]!!)) }
    }

    private fun guessRank(type: RoomType): Int = when (type) { RoomType.PUZZLE -> 0; RoomType.TRAP -> 1; RoomType.CHAMPION -> 2; else -> 3 }

    fun guessTile(g: GuiGraphicsExtractor, x: Int, z: Int, colors: IntArray) {
        when (colors.size) {
            0 -> {}; 1 -> g.fill(x, z, x + ROOM, z + ROOM, colors[0])
            2 -> { g.fill(x, z, x + ROOM, z + 8, colors[0]); g.fill(x, z + 8, x + ROOM, z + ROOM, colors[1]) }
            else -> {
                g.fill(x, z, x + ROOM, z + 5, colors[0]); g.fill(x, z, x + 5, z + 10, colors[0])
                g.fill(x + 10, z + 5, x + ROOM, z + ROOM, colors[1]); g.fill(x, z + 10, x + ROOM, z + ROOM, colors[1])
                g.fill(x + 5, z + 5, x + 11, z + 11, colors[2])
            }
        }
    }

    private fun tileRoom(index: Int): DungeonRoom? = if (index in 0 until 36) DungeonScan.tiles[index].room else null

    private fun drawDoor(g: GuiGraphicsExtractor, door: DungeonDoor, example: Boolean) {
        val a = if (example) null else tileRoom(door.originTileIndex); val b = if (example) null else tileRoom(door.destinationTileIndex)
        if (!example && !opened(a) && !opened(b)) return
        val color = if (example) when (door.type) { DoorType.Wither -> WITHER; DoorType.Blood -> BLOOD; DoorType.Fairy -> FAIRY; else -> roomColor(typeOf(door.color)) }
        else {
            val noInfo = !opened(a) || !opened(b)
            when (door.type) {
                DoorType.Blood -> if (noInfo) darker(BLOOD) else BLOOD; DoorType.Wither -> WITHER
                DoorType.Fairy -> if (noInfo) WITHER else if (special(a, b, true) == RoomType.FAIRY) FAIRY else NORMAL
                else -> if (noInfo) UNOPENED else special(a, b, false)?.let(::roomColor) ?: NORMAL
            }
        }
        doorAt(g, door.position.x, door.position.z, door.rotation.offset.x == 1, color)
    }

    fun doorAt(g: GuiGraphicsExtractor, x: Int, z: Int, right: Boolean, color: Int) {
        g.pose().pushMatrix()
        if (right) g.pose().translate(x * TILE + ROOM.toFloat(), z * TILE + (ROOM - DOOR) / 2f)
        else g.pose().translate(x * TILE + (ROOM - DOOR) / 2f, z * TILE + ROOM.toFloat())
        g.fill(0, 0, if (right) TILE - ROOM else DOOR, if (right) DOOR else TILE - ROOM, color); g.pose().popMatrix()
    }

    private fun special(a: DungeonRoom?, b: DungeonRoom?, fairy: Boolean): RoomType? =
        listOfNotNull(a, b).firstOrNull { it.type != RoomType.NORMAL && (fairy || it.type != RoomType.FAIRY) }?.type

    private fun drawName(g: GuiGraphicsExtractor, room: DungeonRoom) {
        if (!opened(room) || room.type == RoomType.ENTRANCE || room.type == RoomType.BLOOD || room.type == RoomType.FAIRY || room.type == RoomType.UNDISCOVERED) return
        val label = labelOf(room); if (!place(label, room)) return
        val words = words(label, room) ?: run { com.engineerclient.mapicons.MapIcons.drawCheckmark(g, room.checkmark, label.cx, label.cz); return }
        val color = when (room.checkmark) { MapCheckmark.GREEN -> 0xFF00FF00.toInt(); MapCheckmark.NONE, MapCheckmark.UNDISCOVERED -> 0xFF646464.toInt(); MapCheckmark.RED -> 0xFFFF0000.toInt(); else -> -1 }
        val scale = DungeonMap.textScaling; val lineH = mc.font.lineHeight * scale
        val top = ROOM / 2 - lineH / 2f - ((words.size - 1) / 2.0 * lineH).toInt()
        for (i in words.indices) {
            g.pose().pushMatrix(); g.pose().translate(label.cx.toFloat(), label.cz - ROOM / 2 + i * lineH + top); g.pose().scale(scale)
            g.centeredText(mc.font, words[i], 0, 0, color); g.pose().popMatrix()
        }
    }

    internal fun drawPlayersLive(g: GuiGraphicsExtractor) = drawPlayers(g)
    private var lastScreen: Screen? = null; private var leapScreen = false

    private fun drawPlayers(g: GuiGraphicsExtractor) {
        val self = mc.player ?: return; val screen = mc.gui.screen()
        if (screen !== lastScreen) { lastScreen = screen; leapScreen = screen?.title?.string in leapMenus }
        val names = self.mainHandItem.itemId.let { it == "INFINITE_SPIRIT_LEAP" || it == "SPIRIT_LEAP" } || leapScreen
        val selfName = self.name.string
        var selfClass: DungeonClass? = null
        for (player in DungeonUtils.dungeonTeammates) {
            if (player.isDead) continue
            if (player.name == selfName) { selfClass = player.clazz; continue }
            val entity = player.entity
            val x = if (entity != null) worldX(entity.x) else decorationX(player.mapPos.x)
            val z = if (entity != null) worldX(entity.z) else decorationZ(player.mapPos.z)
            drawHead(g, x, z, player.renderYaw, player.playerSkin, classColor(player.clazz), player.name, names)
        }
        g.nextStratum()
        drawHead(g, worldX(self.x), worldX(self.z), self.yRot, self.skin, classColor(selfClass ?: DungeonUtils.currentDungeonPlayer.clazz), selfName, names, own = true)
    }

    private fun worldX(v: Double): Float = ((v + 201.0) / (32.0 / TILE)).toFloat()
    private fun decorationX(x: Int): Float = ((x + 128) / 2f - DungeonScan.startX) * TILE / DungeonScan.roomGap.toFloat()
    private fun decorationZ(z: Int): Float = ((z + 128) / 2f - DungeonScan.startY) * TILE / DungeonScan.roomGap.toFloat()
    private fun classColor(clazz: DungeonClass): Int = if (clazz == DungeonClass.EMPTY) NO_CLASS else clazz.color.rgba

    private fun drawHead(g: GuiGraphicsExtractor, x: Float, z: Float, yaw: Float, skin: PlayerSkin?, color: Int, name: String, showName: Boolean, own: Boolean = false) {
        g.pose().pushMatrix(); g.pose().translate(x - 2f, z - 2f)
        if (showName) { g.pose().pushMatrix(); g.pose().scale(DungeonMap.playerNamesScaling); g.centeredText(mc.font, name, 0, 8, DungeonMap.playerNameColor.rgba); g.pose().popMatrix() }
        g.pose().rotate(Math.toRadians(180.0 + yaw).toFloat())
        if (own && !DungeonMap.playerHead) g.selfArrow(ownMarkerColor.value.rgba)
        else { val back = if (own) 5 + DungeonMap.playerHeadBackgroundScale else 6; if (own) g.pose().scale(DungeonMap.playerHeadScale); g.fill(-back, -back, back, back, color); if (skin != null) PlayerFaceExtractor.extractRenderState(g, skin, -5, -5, 10) }
        g.pose().popMatrix()
    }
}
