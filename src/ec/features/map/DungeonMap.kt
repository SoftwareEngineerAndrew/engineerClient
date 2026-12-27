package adm.ec.features.map

import adm.ec.events.LevelEvent
import adm.ec.events.core.on
import adm.ec.features.Category
import adm.ec.features.Module
import adm.ec.settings.RenderableSetting.Companion.withDependency
import adm.ec.settings.impl.BooleanSetting
import adm.ec.settings.impl.ColorSetting
import adm.ec.settings.impl.DropdownSetting
import adm.ec.settings.impl.NumberSetting
import adm.ec.settings.impl.SelectorSetting
import adm.ec.skyblock.DungeonUtils
import adm.ec.skyblock.MapCheckmark
import adm.ec.utils.Color
import adm.ec.utils.Colors
import adm.ec.utils.itemId
import adm.kit.BossPhase
import adm.kit.Feature
import adm.kit.HudElement
import adm.kit.HudEngine
import adm.kit.HudPhase
import adm.kit.menu.Canvas
import adm.line.Core
import adm.line.Dungeon
import adm.line.DungeonParty
import adm.line.DungeonScore
import adm.line.Pose
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import net.minecraft.util.Mth
import kotlin.math.floor
import kotlin.math.roundToInt

// Visual style credit: Classic dungeon map grid layout, checkmark icons, and LCM Style look inspired by Odin (github.com/odtheking/Odin) and dtMap (github.com/ricedotwho/dtMap). Clean-room implementation.
object DungeonMap : Module(
    name = "Dungeon Map",
    category = Category.DUNGEON,
    description = "Classic crisp vector dungeon map with customizable room size, door width, checkmark scale, and strict legit visibility.",
) {
    // --- Top-level appearance ---
    val lcmStyle = +BooleanSetting("LCM Style", false, desc = "Uses LCM-inspired room colors, crisp outline, centered labels, and Prince crowns.")
    val roomText = +SelectorSetting("Room Text", RoomTextOption.BOTH, desc = "Text rendered over discovered rooms.")
    val textScaling = +NumberSetting("Text Scaling", 0.50f, 0.1f..1.5f, 0.05f, desc = "Scale factor for room text labels.")
    val showCheckmarks = +BooleanSetting("Show Checkmarks", true, desc = "Draw white, green, and failed checkmarks on dungeon rooms.")
    val checkmarkScale = +NumberSetting("Checkmark Scale", 1.0f, 0.5f..2.0f, 0.05f, desc = "Scale factor for room checkmarks and '?' icons.").withDependency { showCheckmarks.value }
    val checkmarkStyle = +SelectorSetting("Checkmark Style", CheckmarkStyle.ADM, desc = "Icon style for room checkmarks.").withDependency { showCheckmarks.value }
    val showQuestionMarks = +BooleanSetting("Show Question Marks", true, desc = "Draw '?' icons on unopened map-visible tiles.")

    // --- Map Look group ---
    val mapLookGroup = +DropdownSetting("Map Look", false, desc = "Background, outline, room size, door width, and padding.")
    val backgroundOutline = +ColorSetting("Background Outline", Color(0xFF000000.toInt()), true, desc = "Outline border around the map frame.").withDependency { mapLookGroup.value }
    val backgroundColor = +ColorSetting("Background Color", Color(0x80000000.toInt()), true, desc = "Map background fill color.").withDependency { mapLookGroup.value }
    val outlineWidth = +NumberSetting("Outline Width", 1, 1..5, 1, desc = "Border thickness around the map frame.").withDependency { mapLookGroup.value }
    val roomSize = +NumberSetting("Room Size", 16, 8..20, 1, desc = "Pixel size of each room out of the 20px tile grid; the rest is the door gap.").withDependency { mapLookGroup.value }
    val doorWidth = +NumberSetting("Door Width", 8, 2..20, 1, desc = "Width of doors drawn across the gap between rooms (clamped to Room Size).").withDependency { mapLookGroup.value }
    val customPadding = +BooleanSetting("Custom Map Padding", false, desc = "Fits the map background tightly to the floor dimensions with custom padding.").withDependency { mapLookGroup.value }
    val mapPadding = +NumberSetting("Map Padding", 5, 0..30, 1, desc = "Gap between outermost rooms and the map border.").withDependency { mapLookGroup.value && customPadding.value }
    val princeCrowns = +BooleanSetting("Prince Crowns", true, desc = "Draws a crown icon on opened rooms that can still have a Prince.").withDependency { mapLookGroup.value }

    // --- Players group ---
    val playersGroup = +DropdownSetting("Players", false, desc = "Player head, pointer, and name settings.")
    val showTeammates = +BooleanSetting("Show Teammates", true, desc = "Show dungeon party teammates on the map.").withDependency { playersGroup.value }
    val playerNameMode = +SelectorSetting("Player Names", PlayerNameMode.HOLD_LEAP, desc = "When to show teammate names on the map.").withDependency { playersGroup.value }
    val playerNamesScaling = +NumberSetting("Player Names Scaling", 0.70f, 0.2f..2.0f, 0.05f, desc = "Scale of teammate name tags on the map.").withDependency { playersGroup.value }
    val playerNameColor = +ColorSetting("Player Name Color", Colors.WHITE, true, desc = "Color used for teammate names on the map.").withDependency { playersGroup.value }
    val ownPlayerHead = +BooleanSetting("Own Player Head", false, desc = "Render your own player head instead of a pointer.").withDependency { playersGroup.value }
    val playerHeadScale = +NumberSetting("Player Head Scale", 1.0f, 0.5f..2.0f, 0.05f, desc = "Scale factor for player head icons.").withDependency { playersGroup.value }
    val playerClassColorSize = +NumberSetting("Player Class Color Size", 1.0f, 0.0f..3.0f, 0.25f, desc = "Border width around player icons tinted by dungeon class.").withDependency { playersGroup.value }
    val playerPointerScale = +NumberSetting("Player Pointer Scale", 1.0f, 0.5f..2.5f, 0.05f, desc = "Scale factor for your map pointer.").withDependency { playersGroup.value }
    val pointerStyle = +SelectorSetting("Pointer Style", PointerStyle.ADM, desc = "Shape of your directional pointer.").withDependency { playersGroup.value }
    val pointerOutline = +ColorSetting("Pointer Outline", Color(0xFF000000.toInt()), true, desc = "Outline color drawn around pointers.").withDependency { playersGroup.value }
    val ownMarkerColor = +ColorSetting("Own Marker Color", Colors.WHITE, true, desc = "Color of your own map pointer.").withDependency { playersGroup.value }
    val lcmPointerColor = +ColorSetting("LCM Pointer Color", Color(0xFF55FFFF.toInt()), true, desc = "Highlight pointer color for LCM players.").withDependency { playersGroup.value }

    // --- Room Colors group ---
    val roomColorsGroup = +DropdownSetting("Room Colors", false, desc = "Colors for each dungeon room type.")
    val normalRoomColor = +ColorSetting("Normal Room (Uncleared)", Color(0xFF6B3A11.toInt()), true, desc = "Dark brown color for uncleared normal rooms.").withDependency { roomColorsGroup.value }
    val clearedNormalRoomColor = +ColorSetting("Normal Room (Cleared)", Color(0xFFA86F38.toInt()), true, desc = "Light brown color for cleared normal rooms.").withDependency { roomColorsGroup.value }
    val puzzleRoomColor = +ColorSetting("Puzzle Room", Color(0xFF750085.toInt()), true, desc = "Color for puzzle rooms.").withDependency { roomColorsGroup.value }
    val trapRoomColor = +ColorSetting("Trap Room", Color(0xFFD87F33.toInt()), true, desc = "Color for trap rooms.").withDependency { roomColorsGroup.value }
    val bloodRoomColor = +ColorSetting("Blood Room", Color(0xFFFF0000.toInt()), true, desc = "Color for the Watcher (Blood) room.").withDependency { roomColorsGroup.value }
    val entranceRoomColor = +ColorSetting("Entrance Room", Color(0xFF148500.toInt()), true, desc = "Color for the dungeon entrance room.").withDependency { roomColorsGroup.value }
    val fairyRoomColor = +ColorSetting("Fairy Room", Color(0xFFE000FF.toInt()), true, desc = "Color for the Fairy room.").withDependency { roomColorsGroup.value }
    val championRoomColor = +ColorSetting("Champion Room", Color(0xFFFEDF00.toInt()), true, desc = "Color for Champion (Yellow) miniboss rooms.").withDependency { roomColorsGroup.value }
    val rareRoomColor = +ColorSetting("Rare Room", Color(0xFFFFCB59.toInt()), true, desc = "Color for rare dungeon rooms.").withDependency { roomColorsGroup.value }
    val mimicRoomColor = +ColorSetting("Mimic Room", Color(0xFFBA4234.toInt()), true, desc = "Color for the room containing the Mimic.").withDependency { roomColorsGroup.value }
    val pendingRoomColor = +ColorSetting("Pending Room", Color(0xFF37415A.toInt()), true, desc = "Color for rooms you just entered before map scan reports them.").withDependency { roomColorsGroup.value }
    val unknownRoomColor = +ColorSetting("Unknown Room", Color(0xFF282828.toInt()), true, desc = "Color for unopened '?' rooms visible on the dungeon map.").withDependency { roomColorsGroup.value }

    /** Replaces legacy bright cyan (#4ADCF8) imported pending room colors with neutral slate gray. */
    fun sanitizeLegacyPendingColor() {
        val c = pendingRoomColor.value.rgba
        if ((c and 0x00FFFFFF) == 0x004ADCF8) {
            pendingRoomColor.value = Color(0xFF37415A.toInt())
        }
    }

    // --- Door Colors group ---
    val doorColorsGroup = +DropdownSetting("Door Colors", false, desc = "Colors for each dungeon door type.")
    val normalDoorColor = +ColorSetting("Normal Door", Color(0xFF6B3A11.toInt()), true, desc = "Color for normal unlocked doors.").withDependency { doorColorsGroup.value }
    val witherDoorColor = +ColorSetting("Wither Door", Color(0xFF000000.toInt()), true, desc = "Color for locked Wither doors.").withDependency { doorColorsGroup.value }
    val bloodDoorColor = +ColorSetting("Blood Door", Color(0xFFFF0000.toInt()), true, desc = "Color for the Blood door.").withDependency { doorColorsGroup.value }
    val fairyDoorColor = +ColorSetting("Fairy Door", Color(0xFFE000FF.toInt()), true, desc = "Color for the Fairy door.").withDependency { doorColorsGroup.value }
    val unknownDoorColor = +ColorSetting("Unknown Door", Color(0xFF282828.toInt()), true, desc = "Color for unknown doors.").withDependency { doorColorsGroup.value }

    // --- Extra toggles ---
    val showMapInfo = +BooleanSetting("Show Map Info", false, desc = "Show score, secrets, crypts, deaths, and mimic below the map.")
    val hideInBoss = +BooleanSetting("Hide In Boss", true, desc = "Hide the dungeon map during the boss fight.")
    val parseMapWebsocket = +BooleanSetting("Parse map websocket", false, desc = "Accept and parse optional map websocket sync packets.")

    val doorGraph = DungeonDoorGraph()
    val socketParser = MapSocketParser()

    private const val GRID = 20
    private const val SIDE = 128
    private const val INFO_FOOTER_H = 22
    private const val DEFAULT_PAD = 5
    private const val ARROW_TEX_SIZE = 128
    private const val ARROW_HALF_EXTENT = 5.0f
    private const val ARROW_OUTLINE_GROW = 0.75f

    private val PRINCE_ROOMS = setOf(
        "Big Red Flag", "Chambers", "Doors", "Flags", "Grass Ruin", "Leaves", "Market",
        "Pirate", "Quartz Knight", "Red Blue", "Skull", "Sloth", "Supertall", "Waterfall", "Withermancer",
    )
    private val LEAP_TITLES = setOf("Spirit Leap", "Teleport to Player")

    private val arrowOutlineId = Identifier.fromNamespaceAndPath("engineerclient", "dynamic/ec_map_arrow_outline")
    private val arrowFillId = Identifier.fromNamespaceAndPath("engineerclient", "dynamic/ec_map_arrow_fill")
    private var arrowTexturesReady = false

    private val walkedIntoCells = BooleanArray(36)
    @Volatile private var walkedIntoVersion = 0
    private var lastDoorChanges = -1
    private val playerMarkers = ArrayList<MapPlayerMarker>(8)
    private val skinCache = HashMap<String, Identifier>(8)
    private var mimicCell = -1
    private var hudRegistered = false

    private val hudFeature = object : Feature("ec_dungeon_map_hud", enabled) {}

    // Crisp classic 1.8 & vanilla 8x8 player marker sprites
    private val vanillaMarker = arrayOf(
        "....1...", "...1b1..", "...1e1..", "..1efe1.", "..1fff1.", "..1efe1.", "..1beb1.", "...111..",
    )
    private val legacyMarker = arrayOf(
        "....1...", "...1b1..", "..1beb1.", "..1efe1.", "..1efe1.", "..1beb1.", "...111..", "........",
    )

    init {
        DungeonMapItemTracker.install()
        on<LevelEvent.Load> { reset() }
        on<LevelEvent.Unload> { reset() }
        onToggle { on ->
            hudFeature.enabled = on
            if (!on) reset()
            socketParser.enabled = on && parseMapWebsocket.value
        }
        registerHud()
    }

    private fun livePlayerPos(): Pair<Double, Double>? {
        mc.player?.let { return it.x to it.z }
        if (Pose.known) return Pose.x to Pose.z
        return null
    }

    private fun effectiveRoomSize(): Int = if (lcmStyle.value) 16 else roomSize.value.coerceIn(8, 20)
    private fun effectiveDoorWidth(): Int = if (lcmStyle.value) 8 else doorWidth.value.coerceIn(2, 20).coerceAtMost(effectiveRoomSize())
    private fun effectivePad(): Int = if (customPadding.value) mapPadding.value.coerceIn(0, 30) else DEFAULT_PAD

    private fun floorCols(example: Boolean): Int = if (example) 6 else when (DungeonUtils.floor?.floorNumber) {
        0, 1 -> 4
        2, 3 -> 5
        else -> 6
    }

    private fun floorRows(example: Boolean): Int = if (example) 6 else when (DungeonUtils.floor?.floorNumber) {
        0 -> 4
        1, 2, 3 -> 5
        else -> 6
    }

    private fun mapDims(example: Boolean): Pair<Int, Int> {
        val rs = effectiveRoomSize()
        val pad = effectivePad()
        val w: Int
        val h: Int
        if (customPadding.value || lcmStyle.value) {
            val cols = floorCols(example)
            val rows = floorRows(example)
            w = (cols - 1) * GRID + rs + pad * 2
            h = (rows - 1) * GRID + rs + pad * 2
        } else {
            val fullGrid = 5 * GRID + rs + pad * 2
            w = maxOf(SIDE, fullGrid)
            h = maxOf(SIDE, fullGrid)
        }
        return w to (h + if (showMapInfo.value) INFO_FOOTER_H else 0)
    }

    private fun visualHash(): Long {
        var h = currentPalette().contentHash()
        h = h * 31L + effectiveRoomSize()
        h = h * 31L + effectiveDoorWidth()
        h = h * 31L + effectivePad()
        h = h * 31L + outlineWidth.value
        h = h * 31L + if (lcmStyle.value) 1 else 0
        h = h * 31L + if (customPadding.value) 1 else 0
        h = h * 31L + if (showCheckmarks.value) 1 else 0
        h = h * 31L + checkmarkStyle.value.ordinal
        h = h * 31L + java.lang.Float.floatToRawIntBits(checkmarkScale.value)
        h = h * 31L + if (showQuestionMarks.value) 1 else 0
        h = h * 31L + roomText.value.ordinal
        h = h * 31L + java.lang.Float.floatToRawIntBits(textScaling.value)
        h = h * 31L + if (princeCrowns.value) 1 else 0
        h = h * 31L + if (showMapInfo.value) 1 else 0
        return h
    }

    fun registerHud() {
        if (hudRegistered) return
        hudRegistered = true
        val kitHud = HudElement(
            feature = hudFeature,
            id = "ec_dungeon_map",
            label = "EC Dungeon Map",
            phase = HudPhase.BOTH,
            defaultX = 10,
            defaultY = 10,
            defaultScale = 1f,
            bossPhase = BossPhase.ALL,
            defaultSlot = null,
            enabledWhen = { enabled },
            stateHash = {
                if (!enabled || !Core.inDungeon || (hideInBoss.value && DungeonUtils.inBoss) || Dungeon.rooms.isEmpty()) 0L
                else {
                    val pos = livePlayerPos() ?: return@HudElement 0L
                    if (!MapGeometry.isInsideGrid(pos.first, pos.second)) 0L
                    else HudEngine.mix(
                        HudEngine.mix(visualHash(), Dungeon.changes * 31 + walkedIntoVersion),
                        DungeonMapItemTracker.version * 31 + DungeonScore.version,
                    )
                }
            },
            bake = { canvas, example ->
                val (w, h) = mapDims(example)
                if (example) drawExample(canvas, w, h - if (showMapInfo.value) INFO_FOOTER_H else 0)
                w to h
            },
            live = { g, kh -> drawLive(g, kh) },
        )
        runCatching { HudEngine.register(kitHud) }
    }

    fun reset() {
        walkedIntoCells.fill(false)
        walkedIntoVersion = 0
        lastDoorChanges = -1
        mimicCell = -1
        playerMarkers.clear()
        skinCache.clear()
        doorGraph.reset()
        socketParser.reset()
        DungeonMapItemTracker.reset()
    }

    fun markWalkedInto(room: adm.ec.skyblock.DungeonRoom) {
        var added = false
        for (t in room.gridTiles) {
            val cell = t.x * 6 + t.z
            if (cell in 0..35 && !walkedIntoCells[cell]) {
                walkedIntoCells[cell] = true
                added = true
            }
        }
        if (added) {
            walkedIntoVersion++
            runCatching { io.github.aeterna.gui.HudVersions.dataChanged() }
        }
    }

    fun updatePlayerCell(worldX: Double, worldZ: Double): Boolean {
        val ci = floor((worldX - MapGeometry.GRID_ORIGIN) / MapGeometry.CELL_STRIDE).toInt()
        val cj = floor((worldZ - MapGeometry.GRID_ORIGIN) / MapGeometry.CELL_STRIDE).toInt()
        if (ci !in 0..5 || cj !in 0..5) return false
        val cell = ci * 6 + cj
        var added = false
        if (!walkedIntoCells[cell]) {
            walkedIntoCells[cell] = true
            added = true
        }
        val room = Dungeon.cells.getOrNull(cell)
        if (room != null) {
            for (c in room.cells) {
                if (c in 0..35 && !walkedIntoCells[c]) {
                    walkedIntoCells[c] = true
                    added = true
                }
            }
        }
        if (added) {
            walkedIntoVersion++
            runCatching { io.github.aeterna.gui.HudVersions.dataChanged() }
        }
        return added
    }

    internal fun isCellWalkedInto(cell: Int): Boolean = cell in 0..35 && walkedIntoCells[cell]

    private fun isRoomOpened(room: adm.line.Dungeon.Room, hasMap: Boolean): Boolean {
        if (room.kind.type.equals("entrance", ignoreCase = true)) return true
        if (hasMap && DungeonMapItemTracker.isRoomExplored(room.cells)) return true
        return room.cells.any { it in 0..35 && walkedIntoCells[it] }
    }

    fun setMimicRoomCell(cell: Int) {
        if (cell in 0..35 && mimicCell != cell) {
            mimicCell = cell
            walkedIntoVersion++
        }
    }

    fun currentPalette(): MapPalette = MapPalette(
        background = backgroundColor.value.withMinimumAlpha(),
        backgroundOutline = backgroundOutline.value.withMinimumAlpha(),
        roomNormal = normalRoomColor.value.withMinimumAlpha(),
        roomNormalCleared = clearedNormalRoomColor.value.withMinimumAlpha(),
        roomPuzzle = puzzleRoomColor.value.withMinimumAlpha(),
        roomTrap = trapRoomColor.value.withMinimumAlpha(),
        roomBlood = bloodRoomColor.value.withMinimumAlpha(),
        roomEntrance = entranceRoomColor.value.withMinimumAlpha(),
        roomFairy = fairyRoomColor.value.withMinimumAlpha(),
        roomChampion = championRoomColor.value.withMinimumAlpha(),
        roomRare = rareRoomColor.value.withMinimumAlpha(),
        roomMimic = mimicRoomColor.value.withMinimumAlpha(),
        roomPending = pendingRoomColor.value.withMinimumAlpha(),
        roomUnknown = unknownRoomColor.value.withMinimumAlpha(),
        doorNormal = normalDoorColor.value.withMinimumAlpha(),
        doorWither = witherDoorColor.value.withMinimumAlpha(),
        doorBlood = bloodDoorColor.value.withMinimumAlpha(),
        doorFairy = fairyDoorColor.value.withMinimumAlpha(),
        doorUnknown = unknownDoorColor.value.withMinimumAlpha(),
    )

    fun handleWebsocketMessage(rawJson: String): Boolean {
        socketParser.enabled = enabled && parseMapWebsocket.value
        return socketParser.parseMessage(rawJson)
    }

    private fun drawBorder(g: GuiGraphicsExtractor, w: Int, h: Int, color: Int, thickness: Int) {
        if ((color ushr 24) == 0) return
        val bw = thickness.coerceIn(1, minOf(w, h) / 2)
        g.fill(0, 0, w, bw, color)
        g.fill(0, h - bw, w, h, color)
        g.fill(0, bw, bw, h - bw, color)
        g.fill(w - bw, bw, w, h - bw, color)
    }

    private fun drawLive(g: GuiGraphicsExtractor, hud: HudElement) {
        if (!enabled || !Core.inDungeon || (hideInBoss.value && DungeonUtils.inBoss) || Dungeon.rooms.isEmpty()) return
        val pos = livePlayerPos() ?: return
        if (!MapGeometry.isInsideGrid(pos.first, pos.second)) return

        // Update current cell immediately on every render frame so entering a room has 0ms map latency.
        updatePlayerCell(pos.first, pos.second)
        socketParser.enabled = parseMapWebsocket.value
        if (lastDoorChanges != Dungeon.changes) {
            lastDoorChanges = Dungeon.changes
            doorGraph.rebuildFromLine()
        }

        val palette = currentPalette()
        val rs = effectiveRoomSize()
        val dw = effectiveDoorWidth()
        val pad = effectivePad()
        val (totalW, totalH) = mapDims(false)
        val mapH = totalH - if (showMapInfo.value) INFO_FOOTER_H else 0
        val borderW = outlineWidth.value.coerceIn(1, 5)

        g.pose().pushMatrix()
        try {
            g.pose().translate(hud.x.toFloat(), hud.y.toFloat())
            g.pose().scale(hud.scale, hud.scale)
            g.fill(0, 0, totalW, mapH, palette.background)
            drawBorder(g, totalW, mapH, palette.backgroundOutline, borderW)

            g.pose().pushMatrix()
            try {
                g.pose().translate(pad.toFloat(), pad.toFloat())
                renderVectorMap(g, palette, rs, dw)
                collectPlayerMarkers()
                drawPlayers(g, rs)
            } finally {
                g.pose().popMatrix()
            }
            if (showMapInfo.value) drawMapInfo(g, palette, totalW, mapH)
        } finally {
            g.pose().popMatrix()
        }
    }

    private fun renderVectorMap(g: GuiGraphicsExtractor, palette: MapPalette, rs: Int, dw: Int) {
        val cells = Dungeon.cells
        val hasMap = DungeonMapItemTracker.hasMapData
        val openedCells = BooleanArray(36)
        val gap = GRID - rs

        // Pass 1: opened rooms (Entrance, explored on map item, or walked into)
        for (room in Dungeon.rooms) {
            if (!isRoomOpened(room, hasMap)) continue
            val baseKind = MapRoomKind.fromCatalogueType(room.kind.type)
            val isEntrance = baseKind == MapRoomKind.ENTRANCE
            val explored = isEntrance || (hasMap && DungeonMapItemTracker.isRoomExplored(room.cells))
            val isMimic = explored && mimicCell >= 0 && mimicCell in room.cells
            val cm = if (explored && hasMap) DungeonMapItemTracker.roomCheckmark(room.cells) else MapCheckmark.NONE
            val isClearedNormal = baseKind == MapRoomKind.NORMAL && (cm == MapCheckmark.WHITE || cm == MapCheckmark.GREEN)
            val col = when {
                isMimic -> palette.roomColor(MapRoomKind.MIMIC)
                explored && isClearedNormal -> palette.roomNormalCleared
                explored -> palette.roomColor(baseKind)
                else -> palette.roomPending
            }
            for (n in room.cells) {
                if (n in 0..35) openedCells[n] = true
                val i = n / 6
                val j = n % 6
                val x = i * GRID
                val z = j * GRID
                g.fill(x, z, x + rs, z + rs, col)
                val east = i < 5 && cells[n + 6] === room
                val south = j < 5 && cells[n + 1] === room
                if (east && gap > 0) g.fill(x + rs, z, x + GRID, z + rs, col)
                if (south && gap > 0) g.fill(x, z + rs, x + rs, z + GRID, col)
                if (east && south && gap > 0 && cells[n + 7] === room) {
                    g.fill(x + rs, z + rs, x + GRID, z + GRID, col)
                }
            }
            if (princeCrowns.value && explored && !DungeonUtils.princeKilled && room.kind.name in PRINCE_ROOMS && room.cells.isNotEmpty()) {
                val last = room.cells.maxBy { (it / 6) * 100 + (it % 6) }
                drawPrinceCrown(g, (last / 6) * GRID + rs - 8, (last % 6) * GRID + rs - 7)
            }
        }

        // Pass 2: unopened / single-cell map-visible rooms (never join gaps so multi-cell shapes are never leaked)
        if (hasMap) {
            for (n in 0 until 36) {
                if (openedCells[n] || !DungeonMapItemTracker.isCellOnMap(n)) continue
                val i = n / 6
                val j = n % 6
                val x = i * GRID
                val z = j * GRID
                val cellExplored = DungeonMapItemTracker.isCellExplored(n)
                val cellCm = if (cellExplored) DungeonMapItemTracker.checkmarkOfCell(n) else MapCheckmark.NONE
                val col = when {
                    !cellExplored -> palette.roomUnknown
                    cellCm == MapCheckmark.WHITE || cellCm == MapCheckmark.GREEN -> palette.roomNormalCleared
                    else -> palette.roomNormal
                }
                g.fill(x, z, x + rs, z + rs, col)
                if (cellExplored) openedCells[n] = true
            }
        }

        // Pass 3: doors (only when at least one adjacent cell is opened)
        if (gap > 0) {
            val inset = (rs - dw) / 2f
            for (edge in 0 until 72) {
                val n = edge / 2
                val i = n / 6
                val j = n % 6
                val isEast = (edge and 1) == 1
                val ni = if (isEast) i + 1 else i
                val nj = if (isEast) j else j + 1
                val neighbor = if (ni in 0..5 && nj in 0..5) ni * 6 + nj else -1
                val adjOpened = openedCells[n] || (neighbor >= 0 && openedCells[neighbor])
                if (!adjOpened) continue
                val doorRaw = Dungeon.door(edge)
                val doorVisible = hasMap && DungeonMapItemTracker.isDoorVisible(edge)
                if (doorRaw == null && !doorVisible) continue
                val col = when {
                    doorRaw != null -> {
                        val kind = MapDoorKind.fromCatalogueDoor(doorRaw)
                        if (kind == MapDoorKind.BLOOD && !doorRaw.contains("open", ignoreCase = true) && neighbor >= 0 && (!openedCells[n] || !openedCells[neighbor])) {
                            dimArgb(palette.doorColor(kind), 0.6f)
                        } else if (kind == MapDoorKind.NORMAL && lcmStyle.value) {
                            val roomA = cells.getOrNull(n)
                            val roomB = if (neighbor >= 0) cells.getOrNull(neighbor) else null
                            if ((roomA == null || !openedCells[n]) || (roomB == null || !openedCells[neighbor])) palette.doorUnknown
                            else palette.doorColor(kind)
                        } else {
                            palette.doorColor(kind)
                        }
                    }
                    doorVisible -> when (DungeonMapItemTracker.doorMapColor(edge)) {
                        18 -> palette.doorBlood
                        119 -> palette.doorWither
                        82 -> palette.doorFairy
                        30 -> palette.roomEntrance
                        63 -> palette.doorNormal
                        else -> palette.doorUnknown
                    }
                    else -> palette.doorUnknown
                }
                val x = i * GRID
                val z = j * GRID
                g.pose().pushMatrix()
                try {
                    if (isEast) {
                        g.pose().translate(x + rs.toFloat(), z + inset)
                        g.fill(0, 0, gap, dw, col)
                    } else {
                        g.pose().translate(x + inset, z + rs.toFloat())
                        g.fill(0, 0, dw, gap, col)
                    }
                } finally {
                    g.pose().popMatrix()
                }
            }
        }

        // Pass 4: room names, secrets, checkmarks, and '?' icons
        drawRoomLabelsAndIcons(g, rs, hasMap, openedCells)
    }

    private fun drawPrinceCrown(g: GuiGraphicsExtractor, x: Int, y: Int) {
        val gold = 0xFFFFD700.toInt()
        val shade = 0xFFB8860B.toInt()
        g.fill(x, y + 4, x + 7, y + 6, shade)
        g.fill(x, y + 2, x + 7, y + 5, gold)
        g.fill(x, y + 1, x + 1, y + 2, gold)
        g.fill(x + 3, y, x + 4, y + 2, gold)
        g.fill(x + 6, y + 1, x + 7, y + 2, gold)
    }

    private fun drawRoomLabelsAndIcons(
        g: GuiGraphicsExtractor,
        rs: Int,
        hasMap: Boolean,
        openedCells: BooleanArray,
    ) {
        val font = mc.font
        val option = roomText.value
        val labelScale = textScaling.value.coerceIn(0.15f, 2.0f)
        val cmScale = checkmarkScale.value.coerceIn(0.4f, 2.5f)
        val cmStyle = checkmarkStyle.value

        for (room in Dungeon.rooms) {
            if (room.cells.isEmpty()) continue
            if (!isRoomOpened(room, hasMap)) continue
            val baseKind = MapRoomKind.fromCatalogueType(room.kind.type)
            if (baseKind == MapRoomKind.ENTRANCE || baseKind == MapRoomKind.BLOOD || baseKind == MapRoomKind.FAIRY) continue

            val explored = hasMap && DungeonMapItemTracker.isRoomExplored(room.cells)
            val cm = if (explored) DungeonMapItemTracker.roomCheckmark(room.cells) else MapCheckmark.NONE
            var sx = 0f
            var sz = 0f
            for (n in room.cells) {
                sx += (n / 6) * GRID + rs * 0.5f
                sz += (n % 6) * GRID + rs * 0.5f
            }
            val cx = sx / room.cells.size
            val cz = sz / room.cells.size

            val maxSec = room.kind.secrets.coerceAtLeast(0)
            val showText = explored && option != RoomTextOption.NONE && !(option == RoomTextOption.SECRETS && maxSec == 0)
            if (!showText) {
                if (showCheckmarks.value && cm != MapCheckmark.NONE && cm != MapCheckmark.UNEXPLORED) {
                    drawCheckIcon(g, cm, cx, cz, cmScale, cmStyle)
                }
                continue
            }

            val scanRoom = if (maxSec > 0) adm.ec.skyblock.DungeonScan.rooms.firstOrNull { sr ->
                sr.gridTiles.any { t -> (t.x * 6 + t.z) in room.cells } ||
                    (sr.name.isNotEmpty() && sr.name.equals(room.kind.name, ignoreCase = true))
            } else null
            val foundSec = if (maxSec > 0) when {
                cm == MapCheckmark.GREEN -> maxSec
                scanRoom != null -> scanRoom.foundSecrets.coerceIn(0, maxSec)
                else -> 0
            } else -1

            val lines = when (option) {
                RoomTextOption.NONE -> emptyList()
                RoomTextOption.NAME -> room.kind.name.split(' ')
                RoomTextOption.SECRETS -> if (maxSec > 0) listOf("$foundSec/$maxSec") else emptyList()
                RoomTextOption.BOTH -> buildList {
                    addAll(room.kind.name.split(' '))
                    if (maxSec > 0) add("$foundSec/$maxSec")
                }
            }
            if (lines.isEmpty()) continue

            val textCol = when (cm) {
                MapCheckmark.GREEN -> 0xFF55FF55.toInt()
                MapCheckmark.WHITE -> 0xFFFFFFFF.toInt()
                MapCheckmark.FAILED -> 0xFFFF5555.toInt()
                else -> 0xFFBBBBBB.toInt()
            }
            val lineH = font.lineHeight * labelScale
            val top = cz - (lines.size - 1) * lineH * 0.5f
            for (li in lines.indices) {
                val ln = lines[li]
                val col = if (option == RoomTextOption.SECRETS || (option == RoomTextOption.BOTH && li == lines.lastIndex && maxSec > 0)) {
                    when {
                        foundSec >= maxSec && maxSec > 0 -> 0xFF55FF55.toInt()
                        foundSec > 0 -> 0xFFFFFF55.toInt()
                        else -> 0xFFCCCCCC.toInt()
                    }
                } else textCol
                g.pose().pushMatrix()
                try {
                    g.pose().translate(cx, top + li * lineH)
                    g.pose().scale(labelScale, labelScale)
                    g.text(font, ln, -font.width(ln) / 2, -font.lineHeight / 2, col, true)
                } finally {
                    g.pose().popMatrix()
                }
            }
        }

        // Individual 1x1 unopened '?' icons (never leak multi-cell shape/centroid)
        if (hasMap && showQuestionMarks.value) {
            for (n in 0 until 36) {
                if (openedCells[n] || !DungeonMapItemTracker.isCellOnMap(n) || DungeonMapItemTracker.isCellExplored(n)) continue
                val cx = (n / 6) * GRID + rs * 0.5f
                val cz = (n % 6) * GRID + rs * 0.5f
                drawQuestionIcon(g, cx, cz, cmScale)
            }
        }
    }

    private fun drawCheckIcon(g: GuiGraphicsExtractor, mark: MapCheckmark, cx: Float, cz: Float, scale: Float, style: CheckmarkStyle) {
        g.pose().pushMatrix()
        try {
            g.pose().translate(cx, cz)
            if (style == CheckmarkStyle.TEXT) {
                val (glyph, col) = when (mark) {
                    MapCheckmark.GREEN -> "✓" to 0xFF55FF55.toInt()
                    MapCheckmark.WHITE -> "✓" to 0xFFFFFFFF.toInt()
                    MapCheckmark.FAILED -> "✕" to 0xFFFF5555.toInt()
                    else -> return
                }
                val s = 0.9f * scale
                g.pose().scale(s, s)
                g.text(mc.font, glyph, -mc.font.width(glyph) / 2, -mc.font.lineHeight / 2, col, true)
                return
            }
            val s = (if (style == CheckmarkStyle.ALT) 1.2f else 1.0f) * scale
            g.pose().scale(s, s)
            val outline = 0xFF000000.toInt()
            if (mark == MapCheckmark.FAILED) {
                val red = 0xFFFF3333.toInt()
                for (i in -3..3) {
                    g.fill(i - 1, i, i + 2, i + 1, outline)
                    g.fill(-i - 1, i, -i + 2, i + 1, outline)
                }
                for (i in -3..3) {
                    g.fill(i, i, i + 1, i + 1, red)
                    g.fill(-i, i, -i + 1, i + 1, red)
                }
            } else {
                val fill = if (mark == MapCheckmark.GREEN) 0xFF40FF40.toInt() else 0xFFFFFFFF.toInt()
                val pts = arrayOf(-3 to 0, -2 to 1, -1 to 2, 0 to 1, 1 to 0, 2 to -1, 3 to -2)
                for ((px, py) in pts) g.fill(px - 1, py - 1, px + 2, py + 2, outline)
                for ((px, py) in pts) g.fill(px, py, px + 1, py + 1, fill)
            }
        } finally {
            g.pose().popMatrix()
        }
    }

    private fun drawQuestionIcon(g: GuiGraphicsExtractor, cx: Float, cz: Float, scale: Float) {
        g.pose().pushMatrix()
        try {
            g.pose().translate(cx, cz)
            val s = 0.95f * scale
            g.pose().scale(s, s)
            g.text(mc.font, "?", -mc.font.width("?") / 2, -mc.font.lineHeight / 2, 0xFFAAAAAA.toInt(), true)
        } finally {
            g.pose().popMatrix()
        }
    }

    private fun drawExample(c: Canvas, w: Int, h: Int) {
        val palette = currentPalette()
        val rs = effectiveRoomSize()
        val dw = effectiveDoorWidth()
        val pad = effectivePad()
        val gap = GRID - rs

        c.fill(0, 0, w, h, palette.background)
        c.border(0, 0, w, h, palette.backgroundOutline)

        var sampleNormalIdx = 0
        for (room in SampleMapLayout.rooms) {
            val col = if (room.kind == MapRoomKind.NORMAL && sampleNormalIdx++ % 2 == 0) {
                palette.roomNormalCleared
            } else {
                palette.roomColor(room.kind)
            }
            for (cell in room.cells) {
                val x = pad + (cell / 6) * GRID
                val z = pad + (cell % 6) * GRID
                c.fill(x, z, x + rs, z + rs, col)
            }
            if (room.cells.size == 2 && gap > 0) {
                val a = room.cells[0]
                val b = room.cells[1]
                if (b - a == 6) {
                    val x = pad + (a / 6) * GRID + rs
                    val z = pad + (a % 6) * GRID
                    c.fill(x, z, x + gap, z + rs, col)
                }
            }
        }
        if (gap > 0) {
            val off = (rs - dw) / 2
            for (door in SampleMapLayout.doors) {
                val col = palette.doorColor(door.kind)
                val x = pad + door.cellI * GRID
                val z = pad + door.cellJ * GRID
                if (door.isEast) {
                    c.fill(x + rs, z + off, x + rs + gap, z + off + dw, col)
                } else {
                    c.fill(x + off, z + rs, x + off + dw, z + rs + gap, col)
                }
            }
        }
        val px = pad + 2 * GRID + rs / 2
        val pz = pad + 2 * GRID + rs / 2
        c.fill(px - 2, pz - 2, px + 2, pz + 2, ownMarkerColor.value.withMinimumAlpha())
    }

    private fun dimArgb(rgba: Int, factor: Float = 0.5f): Int {
        val a = rgba and 0xFF000000.toInt()
        val r = (((rgba ushr 16) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        val g = (((rgba ushr 8) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        val b = ((rgba and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        return a or (r shl 16) or (g shl 8) or b
    }

    private fun drawMapInfo(g: GuiGraphicsExtractor, palette: MapPalette, width: Int, topY: Int) {
        val font = mc.font
        val y0 = topY + 1
        val y1 = y0 + INFO_FOOTER_H - 1
        g.fill(0, y0, width, y1, palette.background)
        drawBorder(g, width, y1 - y0, palette.backgroundOutline, 1)
        val score = DungeonScore.total
        val scoreCol = when {
            score >= 300 -> "§a"
            score >= 270 -> "§e"
            else -> "§c"
        }
        val totalSec = DungeonUtils.totalSecrets
        val line1 = "§7Score:$scoreCol$score §8| §7Sec:§e${DungeonScore.secretsFound}/$totalSec"
        val line2 = "§7Cr:§6${DungeonScore.crypts} §8| §7D:§c${DungeonScore.deaths} §8| §7M:${if (DungeonScore.mimicKilled) "§a✓" else "§c✗"}"
        g.pose().pushMatrix()
        try {
            g.pose().translate(width * 0.5f, y0 + 3f)
            g.pose().scale(0.65f, 0.65f)
            g.text(font, line1, -font.width(line1) / 2, 0, 0xFFFFFFFF.toInt(), true)
            g.text(font, line2, -font.width(line2) / 2, font.lineHeight + 3, 0xFFFFFFFF.toInt(), true)
        } finally {
            g.pose().popMatrix()
        }
    }

    internal fun isValidTeammatePlayer(uuid: java.util.UUID, name: String, party: Map<String, DungeonParty.Member>): Boolean {
        if (uuid.version() != 4 || party.isEmpty()) return false
        return party.containsKey(name) || party.values.any { it.name.equals(name, ignoreCase = true) }
    }

    private fun shouldShowTeammateNames(): Boolean = when (playerNameMode.value) {
        PlayerNameMode.ALWAYS -> true
        PlayerNameMode.NEVER -> false
        PlayerNameMode.HOLD_LEAP -> {
            val held = mc.player?.mainHandItem?.itemId
            val screenTitle = mc.gui.screen()?.title?.string
            held == "INFINITE_SPIRIT_LEAP" || held == "SPIRIT_LEAP" || screenTitle in LEAP_TITLES
        }
    }

    private fun collectPlayerMarkers() {
        playerMarkers.clear()
        val level = mc.level ?: return
        val self = mc.player
        val party = DungeonParty.members
        val selfName = Core.youName.ifEmpty { self?.gameProfile?.name.orEmpty() }
        val seenNames = HashSet<String>(8)

        val pt = runCatching { mc.deltaTracker.getGameTimeDeltaPartialTick(true) }.getOrDefault(1f)
        val ptD = pt.toDouble()
        DungeonMapItemTracker.pruneStaleLive()
        DungeonMapItemTracker.smoothTrackedTeammates()

        for (player in level.players()) {
            val isSelf = player === self
            val pName = player.gameProfile.name
            if (!isSelf) {
                if (!showTeammates.value || !isValidTeammatePlayer(player.uuid, pName, party)) continue
            }
            val px = Mth.lerp(ptD, player.xo, player.x)
            val pz = Mth.lerp(ptD, player.zo, player.z)
            if (!MapGeometry.isInsideGrid(px, pz)) continue
            val yaw = Mth.rotLerp(pt, player.yRotO, player.yRot)
            val member = DungeonParty.find(pName) ?: if (isSelf && selfName.isNotEmpty()) DungeonParty.find(selfName) else null
            val clazz = member?.clazz.orEmpty()
            val skin = (player as? AbstractClientPlayer)?.skin?.body()?.texturePath()
            if (skin != null && pName.isNotEmpty()) skinCache[pName.lowercase()] = skin
            if (!isSelf && pName.isNotEmpty()) {
                DungeonMapItemTracker.recordLiveTeammate(pName, px, pz, yaw)
            }
            seenNames += pName.lowercase()
            val isLcm = clazz.equals("mage", ignoreCase = true) && !isSelf
            playerMarkers += MapPlayerMarker(
                name = pName,
                worldX = px,
                worldZ = pz,
                yaw = yaw,
                classColorRgba = SampleMapLayout.classColor(clazz),
                isSelf = isSelf,
                isLcm = isLcm,
                isDead = member?.dead == true,
                skinId = skin,
            )
        }

        if (showTeammates.value) {
            val conn = mc.connection
            for (member in party.values) {
                if (member.dead) continue
                val key = member.name.lowercase()
                if (key in seenNames || (selfName.isNotEmpty() && member.name.equals(selfName, ignoreCase = true))) continue
                val tracked = DungeonMapItemTracker.trackedTeammate(member.name) ?: continue
                if (!MapGeometry.isInsideGrid(tracked.worldX, tracked.worldZ)) continue
                val skin = skinCache[key] ?: conn?.getPlayerInfo(member.name)?.skin?.body()?.texturePath()?.also {
                    skinCache[key] = it
                }
                seenNames += key
                playerMarkers += MapPlayerMarker(
                    name = member.name,
                    worldX = tracked.worldX,
                    worldZ = tracked.worldZ,
                    yaw = tracked.yaw,
                    classColorRgba = SampleMapLayout.classColor(member.clazz),
                    isSelf = false,
                    isLcm = member.clazz.equals("mage", ignoreCase = true),
                    isDead = false,
                    skinId = skin,
                )
            }
        }

        if (playerMarkers.none { it.isSelf }) {
            val pos = livePlayerPos()
            if (pos != null && MapGeometry.isInsideGrid(pos.first, pos.second)) {
                val member = if (selfName.isNotEmpty()) DungeonParty.find(selfName) else null
                val skin = (self as? AbstractClientPlayer)?.skin?.body()?.texturePath()
                val yaw = if (self != null) Mth.rotLerp(pt, self.yRotO, self.yRot) else if (Pose.yaw.isNaN()) 0f else Pose.yaw
                playerMarkers += MapPlayerMarker(
                    name = selfName.ifEmpty { "You" },
                    worldX = pos.first,
                    worldZ = pos.second,
                    yaw = yaw,
                    classColorRgba = SampleMapLayout.classColor(member?.clazz.orEmpty()),
                    isSelf = true,
                    isLcm = false,
                    isDead = member?.dead == true,
                    skinId = skin,
                )
            }
        }
        playerMarkers.sortBy { if (it.isSelf) 1 else 0 }
    }

    private fun worldToMapCoord(world: Double, rs: Int): Float {
        val base = ((world - MapGeometry.GRID_ORIGIN) * GRID / MapGeometry.CELL_STRIDE).toFloat()
        return base + (rs - 16) * 0.5f
    }

    private fun drawPlayers(g: GuiGraphicsExtractor, rs: Int) {
        val font = mc.font
        val headScale = playerHeadScale.value.coerceIn(0.5f, 2.0f)
        val borderPx = playerClassColorSize.value.roundToInt().coerceIn(0, 3)
        val nameScale = playerNamesScaling.value.coerceIn(0.2f, 2.0f)
        val nameCol = playerNameColor.value.withMinimumAlpha()
        val pScale = playerPointerScale.value.coerceIn(0.5f, 2.5f)
        val outlineCol = pointerOutline.value.withMinimumAlpha()
        val ownCol = ownMarkerColor.value.withMinimumAlpha()
        val lcmCol = lcmPointerColor.value.withMinimumAlpha()
        val showNames = shouldShowTeammateNames()

        for (m in playerMarkers) {
            if (m.isDead) continue
            val mx = worldToMapCoord(m.worldX, rs)
            val mz = worldToMapCoord(m.worldZ, rs)
            val showHead = (m.skinId != null) && (!m.isSelf || ownPlayerHead.value)

            g.pose().pushMatrix()
            try {
                g.pose().translate(mx, mz)
                if (showNames && !m.isSelf && m.name.isNotEmpty()) {
                    g.pose().pushMatrix()
                    try {
                        g.pose().scale(nameScale, nameScale)
                        g.text(font, m.name, -font.width(m.name) / 2, 8, nameCol, true)
                    } finally {
                        g.pose().popMatrix()
                    }
                }
                g.pose().rotate(Math.toRadians(180.0 + m.yaw).toFloat())
                if (showHead && m.skinId != null) {
                    g.pose().scale(headScale, headScale)
                    val back = 4 + borderPx
                    if (borderPx > 0) g.fill(-back, -back, back, back, m.classColorRgba)
                    PlayerFaceExtractor.extractRenderState(g, m.skinId, -4, -4, 8, true, false, -1)
                } else {
                    val col = if (m.isSelf) ownCol else if (m.isLcm) lcmCol else m.classColorRgba
                    drawPointer(g, col, outlineCol, pScale)
                }
            } finally {
                g.pose().popMatrix()
            }
        }
    }

    private fun drawPixelMarker(g: GuiGraphicsExtractor, rows: Array<String>, color: Int) {
        for (y in rows.indices) {
            for (x in 0 until 8) {
                val shade = when (rows[y][x]) {
                    'b' -> 0xBC
                    'e' -> 0xE0
                    'f' -> 0xFF
                    '1' -> 0
                    else -> continue
                }
                val c = if (shade == 0) 0xFF000000.toInt() else {
                    fun ch(sh: Int) = ((color shr sh and 0xFF) * shade / 255) shl sh
                    (color and 0xFF000000.toInt()) or ch(16) or ch(8) or ch(0)
                }
                g.fill(x - 4, y - 4, x - 3, y - 3, c)
            }
        }
    }

    private fun ensureArrowTextures() {
        if (arrowTexturesReady) return
        arrowTexturesReady = true
        val poly = arrayOf(
            floatArrayOf(0f, -4.25f),
            floatArrayOf(3.25f, 3.75f),
            floatArrayOf(0f, 1.75f),
            floatArrayOf(-3.25f, 3.75f),
        )
        fun inside(x: Float, y: Float): Boolean {
            var hit = false
            var j = poly.size - 1
            for (i in poly.indices) {
                val xi = poly[i][0]; val yi = poly[i][1]
                val xj = poly[j][0]; val yj = poly[j][1]
                if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) hit = !hit
                j = i
            }
            return hit
        }
        fun segDistSq(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
            val abx = bx - ax; val aby = by - ay
            val lenSq = abx * abx + aby * aby
            if (lenSq <= 1e-8f) return (px - ax) * (px - ax) + (py - ay) * (py - ay)
            val t = (((px - ax) * abx + (py - ay) * aby) / lenSq).coerceIn(0f, 1f)
            val dx = px - (ax + t * abx); val dy = py - (ay + t * aby)
            return dx * dx + dy * dy
        }
        val growSq = ARROW_OUTLINE_GROW * ARROW_OUTLINE_GROW
        val scale = (ARROW_HALF_EXTENT * 2f) / ARROW_TEX_SIZE
        val imgOutline = NativeImage(ARROW_TEX_SIZE, ARROW_TEX_SIZE, true)
        val imgFill = NativeImage(ARROW_TEX_SIZE, ARROW_TEX_SIZE, true)
        for (py in 0 until ARROW_TEX_SIZE) {
            for (px in 0 until ARROW_TEX_SIZE) {
                var fh = 0; var oh = 0
                for (sy in 0 until 4) {
                    val y = -ARROW_HALF_EXTENT + (py + (sy + 0.5f) * 0.25f) * scale
                    for (sx in 0 until 4) {
                        val x = -ARROW_HALF_EXTENT + (px + (sx + 0.5f) * 0.25f) * scale
                        if (inside(x, y)) { fh++; oh++ } else {
                            for (i in poly.indices) {
                                val a = poly[i]; val b = poly[(i + 1) % poly.size]
                                if (segDistSq(x, y, a[0], a[1], b[0], b[1]) <= growSq) { oh++; break }
                            }
                        }
                    }
                }
                if (fh > 0) imgFill.setPixel(px, py, 0x00FFFFFF or (Math.round(fh * (255f / 16f)).coerceIn(0, 255) shl 24))
                if (oh > 0) imgOutline.setPixel(px, py, 0x00FFFFFF or (Math.round(oh * (255f / 16f)).coerceIn(0, 255) shl 24))
            }
        }
        mc.textureManager.register(arrowOutlineId, DynamicTexture({ "ec_map_arrow_outline" }, imgOutline))
        mc.textureManager.register(arrowFillId, DynamicTexture({ "ec_map_arrow_fill" }, imgFill))
    }

    private fun drawPointer(g: GuiGraphicsExtractor, fillRgba: Int, outlineRgba: Int, scale: Float) {
        g.pose().pushMatrix()
        try {
            g.pose().scale(scale, scale)
            when (pointerStyle.value) {
                PointerStyle.VANILLA -> drawPixelMarker(g, vanillaMarker, fillRgba)
                PointerStyle.LEGACY -> drawPixelMarker(g, legacyMarker, fillRgba)
                PointerStyle.DOT -> {
                    if ((outlineRgba ushr 24) != 0) g.fill(-3, -3, 4, 4, outlineRgba)
                    g.fill(-2, -2, 3, 3, fillRgba)
                }
                PointerStyle.CROSS -> {
                    if ((outlineRgba ushr 24) != 0) {
                        g.fill(-4, -1, 5, 2, outlineRgba)
                        g.fill(-1, -4, 2, 5, outlineRgba)
                    }
                    g.fill(-3, 0, 4, 1, fillRgba)
                    g.fill(0, -3, 1, 4, fillRgba)
                }
                PointerStyle.ADM, PointerStyle.ARROW, PointerStyle.TRIANGLE -> {
                    ensureArrowTextures()
                    g.blit(RenderPipelines.GUI_TEXTURED, arrowOutlineId, -5, -5, 0f, 0f, 10, 10, 10, 10, outlineRgba)
                    g.blit(RenderPipelines.GUI_TEXTURED, arrowFillId, -5, -5, 0f, 0f, 10, 10, 10, 10, fillRgba)
                }
            }
        } finally {
            g.pose().popMatrix()
        }
    }
}
