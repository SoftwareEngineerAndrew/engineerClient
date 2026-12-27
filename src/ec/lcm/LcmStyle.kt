package com.engineerclient.lcm

import com.engineerclient.EngineerClient
import com.engineerclient.mappred.MapPrediction
import adm.ec.AdmMod.mc
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.features.impl.dungeon.map.DungeonMap
import adm.ec.features.map.DungeonMap as RealDungeonMap
import adm.ec.features.map.RoomTextOption
import adm.ec.skyblock.DungeonScan
import adm.ec.features.impl.dungeon.map.selfArrow
import adm.ec.features.impl.dungeon.map.SpecialColumn
import adm.ec.features.impl.dungeon.map.buildExampleDoors
import adm.ec.features.impl.dungeon.map.buildExampleRooms
import adm.ec.features.impl.dungeon.map.fillRoom
import adm.ec.skyblock.DoorRotation
import adm.ec.skyblock.DoorType
import adm.ec.skyblock.DungeonDoor
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.DungeonTile
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomShape
import adm.ec.skyblock.RoomType
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.ec.skyblock.DungeonClass
import adm.ec.skyblock.DungeonUtils
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.gui.screens.Screen
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.resources.Identifier
import net.minecraft.world.entity.player.PlayerSkin
import java.util.IdentityHashMap

// LCM look over ADM Dungeon Map's rooms/guesses/names.
// Visual style credit: "LCM Style" map look inspired by dtMap (DTM) by rice.who (ricedotwho, github.com/ricedotwho/dtMap), overlaid on the dungeon map layout inspired by Odin by odtheking (github.com/odtheking/Odin). Clean-room implementation.
object LcmStyle {

    private val style = BooleanSetting("LCM Style", false,
        desc = "Draws the map like LCM's map: its doors, room text, Prince crowns and player heads, in the colors below.")

    internal val borderWidth = NumberSetting("Outline Width", 1, 1..5, 1, desc = "How thick the map's outline is in LCM Style.").withDependency { style.value }
    private val princeCrowns = BooleanSetting("Prince Crowns", true, desc = "Crowns on opened rooms that can still have a Prince.").withDependency { style.value }
    private val lockedChests = BooleanSetting("Locked Chests", true, desc = "A lock on rooms where someone found a locked chest.").withDependency { style.value }
    internal val ownMarkerColor = ColorSetting("Own Marker Color", Color(0xFFFFFFFF.toInt()), true, desc = "Your own marker on the map, when it isn't your head.")

    private const val ROOM = 16
    private const val TILE = 20
    private val PAD: Int get() = com.engineerclient.mapicons.MapSizes.padding() ?: 5
    private const val DOOR = 9
    private const val DARKEN = 0.4f

    internal val BACKGROUND: Int = 0x80000000.toInt()
    internal val BACKGROUND_OUTLINE: Int = 0xFF000000.toInt()
    internal const val TEXT_SCALING: Float = 0.7f
    val UNOPENED: Int = 0xFF404040.toInt()
    val BLOOD: Int = 0xFFFF0000.toInt()
    val NORMAL: Int = 0xFF6B3E26.toInt()
    val PUZZLE: Int = 0xFFB24CD8.toInt()
    val CHAMPION: Int = 0xFFE5E533.toInt()
    val TRAP: Int = 0xFFD87F33.toInt()
    private val ENTRANCE: Int = 0xFF00AA00.toInt()
    val FAIRY: Int = 0xFFF27FA5.toInt()
    val RARE: Int = 0xFFBF6E2A.toInt()
    const val WITHER = 0xFF000000.toInt()
    private const val NO_CLASS = 0xB2000000.toInt()

    private const val TEXT_GREEN = 0xFF00FF00.toInt()
    private const val TEXT_WHITE = 0xFFFFFFFF.toInt()
    private const val TEXT_GREY = 0xFF646464.toInt()
    private const val TEXT_RED = 0xFFFF0000.toInt()

    private val crown = Identifier.fromNamespaceAndPath("engineerclient", "map/prince_crown.png")

    internal val princeRooms = setOf("Big Red Flag", "Chambers", "Doors", "Flags", "Grass Ruin", "Leaves", "Market",
        "Pirate", "Quartz Knight", "Red Blue", "Skull", "Sloth", "Supertall", "Waterfall", "Withermancer")

    private val leapMenus = setOf("Spirit Leap", "Teleport to Player")

    private val exampleRooms by lazy { buildExampleRooms() }
    private val exampleDoors by lazy { buildExampleDoors() }

    private var failed = false

    fun install() {
        DungeonMap.registerSetting(style)
        for (s in listOf(borderWidth, princeCrowns, lockedChests, ownMarkerColor)) DungeonMap.registerSetting(s)
    }

    fun warmTextures() {
        mc.textureManager.getTexture(crown)
    }

    @JvmStatic
    fun active(): Boolean = style.value

    // Called by DungeonMap HUD instead of ADM draw. Returns size; null -> ADM draws this frame.
    @JvmStatic
    fun render(g: GuiGraphicsExtractor, example: Boolean): Pair<Int, Int>? {
        if (!example && !DungeonUtils.inDungeons) return NONE
        if (failed) return null
        val width = mapWidth(example)
        val height = rows(example) * TILE - (TILE - ROOM) + PAD * 2
        g.pose().pushMatrix()
        try {
            g.fill(0, 0, width, height, BACKGROUND)
            border(g, width, height)
            g.pose().translate(PAD.toFloat(), PAD.toFloat())
            if (example) drawMap(g, exampleRooms, exampleDoors, emptyList(), true)
            else {
                drawMap(g, DungeonScan.rooms, DungeonScan.doors, emptyList(), false)
                if (!DungeonUtils.inBoss) {
                    if (io.github.aeterna.gui.RetainedHudCache.capturingLayer() == io.github.aeterna.gui.RetainedHudCache.LAYER_ENGINEER_HUDS) {
                        com.engineerclient.hud.EngineerHudCache.recordLiveMapPlayersPose(g.pose(), lcmStyle = true)
                    } else {
                        drawPlayers(g)
                    }
                }
            }
        } catch (t: Throwable) {
            // CME: ADM fills rooms from map packets live; half-drawn capture is thrown away (HUD live this frame).
            if (t is ConcurrentModificationException) {
                io.github.aeterna.gui.RetainedHudCache.discardCapture()
            } else {
                failed = true
                EngineerClient.logger.error("[ec] LCM Style failed, ADM draws the map", t)
            }
            return width to height
        } finally {
            g.pose().popMatrix()
        }
        if (size.first != width || size.second != height) size = width to height
        return size
    }

    private val NONE = 0 to 0
    private var size = NONE

    internal fun mapWidth(example: Boolean): Int = cols(example) * TILE - (TILE - ROOM) + PAD * 2

    internal fun mapSize(example: Boolean): Pair<Int, Int> = cols(example) to rows(example)

    internal fun cols(example: Boolean): Int = if (example) 6 else when (DungeonUtils.floor?.floorNumber) {
        0, 1 -> 4
        2, 3 -> 5
        else -> if (DungeonScan.startX == 5) 6 else 5
    }

    internal fun rows(example: Boolean): Int = if (example) 6 else when (DungeonUtils.floor?.floorNumber) {
        0 -> 4
        1, 2, 3 -> 5
        else -> if (DungeonScan.startY == 5) 6 else 5
    }

    private fun drawMap(g: GuiGraphicsExtractor, rooms: Collection<DungeonRoom>, doors: Collection<DungeonDoor>, hints: Collection<DungeonTile>, example: Boolean) {
        for (room in rooms) {
            if (!room.isViewable) continue
            val color = com.engineerclient.mimic.MimicFinder.roomColor(room)?.rgba ?: if (room.checkmark == MapCheckmark.UNEXPLORED) (if (room.type == RoomType.BLOOD) darker(BLOOD) else UNOPENED) else roomColor(room.type)
            if (room.tiles.isEmpty()) fillRoom(g, room) else fillTiles(g, room, color)
            val crowned = princeCrowns.value && opened(room) && room.shouldShowName && room.name in princeRooms && !DungeonUtils.princeKilled
            if (crowned) drawCrown(g, room)
            if (lockedChests.value && !example && LockedChests.has(room)) drawLock(g, room, crowned)
        }
        if (!example && !MapPrediction.render(g, lcm = true)) drawUnopened(g, hints)
        for (door in doors) drawDoor(g, door, example)
        for (room in rooms) drawName(g, room)
    }

    private fun roomColor(type: RoomType): Int = when (type) {
        RoomType.BLOOD -> BLOOD
        RoomType.NORMAL -> NORMAL
        RoomType.PUZZLE -> PUZZLE
        RoomType.CHAMPION -> CHAMPION
        RoomType.TRAP -> TRAP
        RoomType.ENTRANCE -> ENTRANCE
        RoomType.FAIRY -> FAIRY
        RoomType.RARE -> RARE
        else -> UNOPENED
    }

    private fun typeOf(c: Color): RoomType = when (c.rgba) {
        PUZZLE -> RoomType.PUZZLE
        TRAP -> RoomType.TRAP
        CHAMPION -> RoomType.CHAMPION
        ENTRANCE -> RoomType.ENTRANCE
        BLOOD -> RoomType.BLOOD
        FAIRY -> RoomType.FAIRY
        else -> RoomType.NORMAL
    }

    private fun border(g: GuiGraphicsExtractor, width: Int, height: Int) {
        val c = BACKGROUND_OUTLINE
        if (c ushr 24 == 0) return
        val w = borderWidth.value.coerceIn(1, minOf(width, height) / 2)
        g.fill(0, 0, width, w, c)
        g.fill(0, height - w, width, height, c)
        g.fill(0, w, w, height - w, c)
        g.fill(width - w, w, width, height - w, c)
    }

    fun darker(c: Int, m: Float = DARKEN): Int =
        (c and 0xFF000000.toInt()) or (((c shr 16 and 255) * m).toInt() shl 16) or (((c shr 8 and 255) * m).toInt() shl 8) or ((c and 255) * m).toInt()

    internal fun opened(room: DungeonRoom?): Boolean = room != null && room.isViewable && room.checkmark != MapCheckmark.UNEXPLORED

    // Name once opened, not only once walked in (ADM shouldShowName): ADM knows it from core once scanned, just withholds it.
    internal fun knownName(room: DungeonRoom): String? = room.name?.takeIf { room.shouldShowName || opened(room) }

    // tiles + gaps between neighbouring tiles (2x2 middle too, never L's missing corner)
    private fun fillTiles(g: GuiGraphicsExtractor, room: DungeonRoom, color: Int) {
        val tiles = room.tiles
        for (t in tiles) {
            val x = t.x * TILE; val z = t.z * TILE
            g.fill(x, z, x + ROOM, z + ROOM, color)
            val right = tiles.any { it.x == t.x + 1 && it.z == t.z }
            val down = tiles.any { it.x == t.x && it.z == t.z + 1 }
            if (right) g.fill(x + ROOM, z, x + TILE, z + ROOM, color)
            if (down) g.fill(x, z + ROOM, x + ROOM, z + TILE, color)
            if (right && down && tiles.any { it.x == t.x + 1 && it.z == t.z + 1 }) g.fill(x + ROOM, z + ROOM, x + TILE, z + TILE, color)
        }
    }

    private class Label {
        var option: RoomTextOption? = null
        var known: String? = null
        var found = Int.MIN_VALUE
        var max = -1
        var words: Array<String>? = null

        var tileCount = -1
        var placed = false
        var cx = 0
        var cz = 0
    }

    private val labels = IdentityHashMap<DungeonRoom, Label>()

    private fun labelOf(room: DungeonRoom): Label {
        labels[room]?.let { return it }
        if (labels.size >= 64) labels.clear()
        return Label().also { labels[room] = it }
    }

    private fun place(label: Label, room: DungeonRoom): Boolean {
        val tiles = room.tiles
        if (tiles.isEmpty()) {
            label.tileCount = 0
            label.placed = false
            return false
        }
        if (label.tileCount == tiles.size) return label.placed
        label.tileCount = tiles.size
        var minX = Int.MAX_VALUE; var maxX = Int.MIN_VALUE
        var minZ = Int.MAX_VALUE; var maxZ = Int.MIN_VALUE
        for (t in tiles) {
            if (t.x < minX) minX = t.x
            if (t.x > maxX) maxX = t.x
            if (t.z < minZ) minZ = t.z
            if (t.z > maxZ) maxZ = t.z
        }
        label.placed = true
        if (tiles.size == 3 && maxX - minX == 1 && maxZ - minZ == 1) {
            val row = if (tiles.count { it.z == minZ } == 2) minZ else maxZ
            label.cx = minX * TILE + TILE / 2 + ROOM / 2
            label.cz = row * TILE + ROOM / 2
        } else {
            label.cx = (minX + maxX) * TILE / 2 + ROOM / 2
            label.cz = (minZ + maxZ) * TILE / 2 + ROOM / 2
        }
        return true
    }

    private fun words(label: Label, room: DungeonRoom): Array<String>? {
        val option = RealDungeonMap.roomText.value
        val known = knownName(room)
        val found = room.foundSecrets
        val max = room.data.maxSecrets
        if (option === label.option && known == label.known && found == label.found && max == label.max) return label.words
        label.option = option; label.known = known; label.found = found; label.max = max
        val count = found.toString()
        val text = when (option) {
            RoomTextOption.NONE -> null
            RoomTextOption.NAME -> known
            RoomTextOption.SECRETS -> if (known != null && max > 0) "$count/$max" else null
            RoomTextOption.BOTH -> known?.let { if (max > 0) "$it $count/$max" else it }
        }
        label.words = text?.split(" ")?.toTypedArray()
        return label.words
    }

    private fun drawCrown(g: GuiGraphicsExtractor, room: DungeonRoom) {
        val last = room.tiles.maxByOrNull { it.x * 1000 + it.z } ?: return
        g.pose().pushMatrix()
        g.pose().translate(last.x * TILE + 9f, last.z * TILE + 10f)
        g.pose().scale(0.7f)
        g.blit(RenderPipelines.GUI_TEXTURED, crown, 0, 0, 0f, 0f, 10, 10, 10, 10)
        g.pose().popMatrix()
    }

    // 7x7 like crown: beside crown if any, else in its corner (room's last tile, bottom right)
    private fun drawLock(g: GuiGraphicsExtractor, room: DungeonRoom, crowned: Boolean) {
        val last = room.tiles.maxByOrNull { it.x * 1000 + it.z } ?: return
        val x = last.x * TILE + if (crowned) 2 else 9
        val y = last.z * TILE + 10
        g.fill(x + 2, y, x + 5, y + 1, LOCK_SHACKLE)
        g.fill(x + 1, y + 1, x + 2, y + 3, LOCK_SHACKLE)
        g.fill(x + 5, y + 1, x + 6, y + 3, LOCK_SHACKLE)
        g.fill(x, y + 3, x + 7, y + 7, LOCK_BODY)
        g.fill(x + 3, y + 4, x + 4, y + 6, LOCK_HOLE)
    }

    private const val LOCK_SHACKLE = 0xFFC8C8C8.toInt()
    private const val LOCK_BODY = 0xFFFFB300.toInt()
    private const val LOCK_HOLE = 0xFF3A2A00.toInt()

    // = ADM renderPathHints restyled: door-target tile of unopened room dark grey, blood dark red, known 1x1 special-column guess;
    // + like ADM, guess on every tile of a known unopened 1x1 not yet behind a door.
    private fun drawUnopened(g: GuiGraphicsExtractor, hints: Collection<DungeonTile>) {
        for (tile in hints) {
            val room = tile.room
            if (room?.walkedInto == true) continue
            val colors = when {
                room?.type == RoomType.BLOOD -> single(darker(BLOOD))
                else -> single(UNOPENED)
            }
            guessTile(g, tile.gridX * TILE, tile.gridZ * TILE, colors)
        }
    }

    // scratch arrays; guessTile reads them only during the call
    private val singleColor = IntArray(1)

    private fun single(color: Int): IntArray {
        singleColor[0] = color
        return singleColor
    }

    // 1 colour: fill; 2: top/bottom halves; 3: L + opposite corner + middle square
    fun guessTile(g: GuiGraphicsExtractor, x: Int, z: Int, colors: IntArray) {
        when (colors.size) {
            0 -> {}
            1 -> g.fill(x, z, x + ROOM, z + ROOM, colors[0])
            2 -> {
                g.fill(x, z, x + ROOM, z + 8, colors[0])
                g.fill(x, z + 8, x + ROOM, z + ROOM, colors[1])
            }
            else -> {
                g.fill(x, z, x + ROOM, z + 5, colors[0])
                g.fill(x, z, x + 5, z + 10, colors[0])
                g.fill(x + 10, z + 5, x + ROOM, z + ROOM, colors[1])
                g.fill(x, z + 10, x + ROOM, z + ROOM, colors[1])
                g.fill(x + 5, z + 5, x + 11, z + 11, colors[2])
            }
        }
    }

    private fun tileRoom(index: Int): DungeonRoom? = if (index in 0 until 36) DungeonScan.tiles[index].room else null

    private fun drawDoor(g: GuiGraphicsExtractor, door: DungeonDoor, example: Boolean) {
        val a = if (example) null else tileRoom(door.originTileIndex)
        val b = if (example) null else tileRoom(door.destinationTileIndex)
        if (!example && !opened(a) && !opened(b)) return

        val color = if (example) when (door.type) {
            DoorType.WITHER -> WITHER
            DoorType.BLOOD -> BLOOD
            else -> roomColor(typeOf(door.color))
        } else doorColor(door, a, b)

        doorAt(g, door.position.x, door.position.z, door.rotation == DoorRotation.HORIZONTAL, color)
    }

    fun doorAt(g: GuiGraphicsExtractor, x: Int, z: Int, right: Boolean, color: Int) {
        g.pose().pushMatrix()
        if (right) g.pose().translate(x * TILE + ROOM.toFloat(), z * TILE + (ROOM - DOOR) / 2f)
        else g.pose().translate(x * TILE + (ROOM - DOOR) / 2f, z * TILE + ROOM.toFloat())
        g.fill(0, 0, if (right) TILE - ROOM else DOOR, if (right) DOOR else TILE - ROOM, color)
        g.pose().popMatrix()
    }

    private fun doorColor(door: DungeonDoor, a: DungeonRoom?, b: DungeonRoom?): Int {
        val noInfo = !opened(a) || !opened(b)
        return when (door.type) {
            DoorType.BLOOD -> if (noInfo) darker(BLOOD) else BLOOD
            DoorType.WITHER -> WITHER
            // unlocked fairy door: black until room behind open
            DoorType.ENTRANCE -> ENTRANCE
            else -> if (noInfo) UNOPENED else when (special(a, b, fairy = true)) {
                RoomType.ENTRANCE -> ENTRANCE
                RoomType.BLOOD -> BLOOD
                RoomType.CHAMPION -> CHAMPION
                RoomType.PUZZLE -> PUZZLE
                RoomType.RARE -> RARE
                RoomType.TRAP -> TRAP
                else -> NORMAL
            }
        }
    }

    private fun special(a: DungeonRoom?, b: DungeonRoom?, fairy: Boolean): RoomType? {
        if (a != null && a.type != RoomType.NORMAL && (fairy || a.type != RoomType.FAIRY)) return a.type
        if (b != null && b.type != RoomType.NORMAL && (fairy || b.type != RoomType.FAIRY)) return b.type
        return null
    }

    private fun drawName(g: GuiGraphicsExtractor, room: DungeonRoom) {
        if (!opened(room) || room.type == RoomType.ENTRANCE || room.type == RoomType.BLOOD || room.type == RoomType.FAIRY || room.type == RoomType.UNKNOWN) return
        val label = labelOf(room)
        if (!place(label, room)) return
        val cx = label.cx
        val cz = label.cz
        // as ADM Room Text: checkmark until name known, or when nothing else to show
        val words = words(label, room)
        if (words == null) {
            com.engineerclient.mapicons.MapIcons.drawCheckmark(g, room.checkmark, cx, cz)
            return
        }

        val color = when (room.checkmark) {
            MapCheckmark.GREEN -> TEXT_GREEN
            MapCheckmark.NONE, MapCheckmark.UNEXPLORED -> TEXT_GREY
            MapCheckmark.FAILED -> TEXT_RED
            else -> TEXT_WHITE
        }
        val scale = TEXT_SCALING
        val lineH = mc.font.lineHeight * scale
        val top = ROOM / 2 - lineH / 2f - ((words.size - 1) / 2.0 * lineH).toInt()
        for (i in words.indices) {
            g.pose().pushMatrix()
            g.pose().translate(cx.toFloat(), cz - ROOM / 2 + i * lineH + top)
            g.pose().scale(scale)
            g.centeredText(mc.font, words[i], 0, 0, color)
            g.pose().popMatrix()
        }
    }

    internal fun drawPlayersLive(g: GuiGraphicsExtractor) = drawPlayers(g)

    private fun drawPlayers(g: GuiGraphicsExtractor) {
        val self = mc.player ?: return
        val screen = mc.gui.screen()
        if (screen !== lastScreen) {
            lastScreen = screen
            leapScreen = screen?.title?.string in leapMenus
        }
        val names = self.mainHandItem.itemId.let { it == "INFINITE_SPIRIT_LEAP" || it == "SPIRIT_LEAP" } || leapScreen
        val selfName = self.name.string
        var selfClass: DungeonClass? = null

        for (player in DungeonUtils.dungeonTeammates) {
            if (player.isDead) continue
            if (player.name == selfName) {
                selfClass = player.clazz
                continue
            }
            val entity = player.entity
            val x = if (entity != null) worldX(entity.x) else decorationX(player.mapPos.x)
            val z = if (entity != null) worldX(entity.z) else decorationZ(player.mapPos.z)
            drawHead(g, x, z, player.yaw, player.playerSkin, classColor(player.clazz), player.name, names)
        }
        g.nextStratum()
        drawHead(g, worldX(self.x), worldX(self.z), self.yRot, self.skin, classColor(selfClass ?: DungeonUtils.currentDungeonPlayer.clazz), selfName, names, own = true)
    }

    private var lastScreen: Screen? = null
    private var leapScreen = false

    private fun worldX(v: Double): Float = ((v + 201.0) / (32.0 / TILE)).toFloat()

    // map item decoration coords (players out of render range)
    private fun decorationX(x: Int): Float = ((x + 128) / 2f - DungeonScan.startX) * TILE / DungeonScan.roomGap.toFloat()
    private fun decorationZ(z: Int): Float = ((z + 128) / 2f - DungeonScan.startY) * TILE / DungeonScan.roomGap.toFloat()

    private fun classColor(clazz: DungeonClass): Int = if (clazz == DungeonClass.EMPTY) NO_CLASS else Color(clazz.hexCode).rgba

    private fun drawHead(g: GuiGraphicsExtractor, x: Float, z: Float, yaw: Float, skin: PlayerSkin?, color: Int, name: String, showName: Boolean, own: Boolean = false) {
        g.pose().pushMatrix()
        g.pose().translate(x - 2f, z - 2f)
        if (showName) {
            g.pose().pushMatrix()
            g.pose().scale(0.6f)
            g.centeredText(mc.font, name, 0, 8, Colors.WHITE.rgba)
            g.pose().popMatrix()
        }
        g.pose().rotate(Math.toRadians(180.0 + yaw).toFloat())
        // own: marker w/o class square unless Own Player Head
        if (own) selfArrow(g)
        else {
            val back = 6
            g.fill(-back, -back, back, back, color)
            if (skin != null) PlayerFaceExtractor.extractRenderState(g, skin, -5, -5, 10)
        }
        g.pose().popMatrix()
    }
}
