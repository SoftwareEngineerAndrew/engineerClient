package adm.ec.features.map

import adm.ec.events.LevelEvent
import adm.ec.events.TickEvent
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
import adm.line.Run
import com.mojang.blaze3d.platform.NativeImage
import net.minecraft.client.gui.GuiGraphicsExtractor
import net.minecraft.client.gui.components.PlayerFaceExtractor
import net.minecraft.client.player.AbstractClientPlayer
import net.minecraft.client.renderer.RenderPipelines
import net.minecraft.client.renderer.texture.DynamicTexture
import net.minecraft.resources.Identifier
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Clean-room Dungeon Map module (34 settings) backed directly by Freshgineer's
 * `adm.line.Dungeon` and `adm.line.Pose`.
 *
 * The room/door grid is baked into a single DynamicTexture strictly when
 * `Dungeon.changes`, palette colors, or prediction toggle change.
 */
object DungeonMap : Module(
    name = "Dungeon Map",
    category = Category.DUNGEON,
    description = "Clean-room dungeon map backed by Freshgineer line state.",
) {
    // --- Top-level appearance (4) ---
    val backgroundOutline = +ColorSetting("Background Outline", Color(0xFF1F1F24.toInt()), true, desc = "Outline border around the map frame.")
    val backgroundColor = +ColorSetting("Background Color", Color(0xA0101014.toInt()), true, desc = "Map background fill color.")
    val roomText = +SelectorSetting("Room Text", RoomTextOption.BOTH, desc = "Text rendered over discovered rooms.")
    val textScaling = +NumberSetting("Text Scaling", 0.65f, 0.3f..1.5f, 0.05f, desc = "Scale factor for room text labels.")

    // --- Players group (1 + 10 = 11) ---
    val playersGroup = +DropdownSetting("Players", false, desc = "Player head, pointer, and name settings.")
    val showTeammates = +BooleanSetting("Show Teammates", true, desc = "Show dungeon party teammates on the map.").withDependency { playersGroup.value }
    val playerNamesScaling = +NumberSetting("Player Names Scaling", 0.55f, 0.3f..1.5f, 0.05f, desc = "Scale of teammate name tags on the map.").withDependency { playersGroup.value }
    val playerNameColor = +ColorSetting("Player Name Color", Colors.WHITE, true, desc = "Color used for teammate names on the map.").withDependency { playersGroup.value }
    val ownPlayerHead = +BooleanSetting("Own Player Head", false, desc = "Render your own player head instead of only a pointer.").withDependency { playersGroup.value }
    val playerHeadScale = +NumberSetting("Player Head Scale", 1.0f, 0.5f..2.0f, 0.05f, desc = "Scale factor for player head icons.").withDependency { playersGroup.value }
    val playerClassColorSize = +NumberSetting("Player Class Color Size", 1.0f, 0.0f..3.0f, 0.25f, desc = "Border width around player icons tinted by dungeon class.").withDependency { playersGroup.value }
    val playerPointerScale = +NumberSetting("Player Pointer Scale", 1.0f, 0.5f..2.5f, 0.05f, desc = "Scale factor for player directional pointers.").withDependency { playersGroup.value }
    val pointerStyle = +SelectorSetting("Pointer Style", PointerStyle.ARROW, desc = "Shape of player directional pointers.").withDependency { playersGroup.value }
    val pointerOutline = +ColorSetting("Pointer Outline", Color(0xFF000000.toInt()), true, desc = "Outline color drawn around player pointers.").withDependency { playersGroup.value }
    val lcmPointerColor = +ColorSetting("LCM Pointer Color", Color(0xFF55FFFF.toInt()), true, desc = "Highlight pointer color for LCM players.").withDependency { playersGroup.value }

    // --- Room Colors group (1 + 11 = 12) ---
    val roomColorsGroup = +DropdownSetting("Room Colors", false, desc = "Colors for each dungeon room type.")
    val normalRoomColor = +ColorSetting("Normal Room (Uncleared)", Color(0xFF5A3010.toInt()), true, desc = "Dark brown color for uncleared normal rooms.").withDependency { roomColorsGroup.value }
    val clearedNormalRoomColor = +ColorSetting("Normal Room (Cleared)", Color(0xFFA86F38.toInt()), true, desc = "Light brown color for cleared normal rooms.").withDependency { roomColorsGroup.value }
    val puzzleRoomColor = +ColorSetting("Puzzle Room", Color(0xFF7B2EA6.toInt()), true, desc = "Color for puzzle rooms.").withDependency { roomColorsGroup.value }
    val trapRoomColor = +ColorSetting("Trap Room", Color(0xFFD87F33.toInt()), true, desc = "Color for trap rooms.").withDependency { roomColorsGroup.value }
    val bloodRoomColor = +ColorSetting("Blood Room", Color(0xFFFF2222.toInt()), true, desc = "Color for the Watcher (Blood) room.").withDependency { roomColorsGroup.value }
    val entranceRoomColor = +ColorSetting("Entrance Room", Color(0xFF1D9E1D.toInt()), true, desc = "Color for the dungeon entrance room.").withDependency { roomColorsGroup.value }
    val fairyRoomColor = +ColorSetting("Fairy Room", Color(0xFFF27FA5.toInt()), true, desc = "Color for the Fairy room.").withDependency { roomColorsGroup.value }
    val championRoomColor = +ColorSetting("Champion Room", Color(0xFFE5C82E.toInt()), true, desc = "Color for Champion (Yellow) miniboss rooms.").withDependency { roomColorsGroup.value }
    val rareRoomColor = +ColorSetting("Rare Room", Color(0xFF8C5320.toInt()), true, desc = "Color for rare dungeon rooms.").withDependency { roomColorsGroup.value }
    val mimicRoomColor = +ColorSetting("Mimic Room", Color(0xFFAA1111.toInt()), true, desc = "Color for the room containing the Mimic.").withDependency { roomColorsGroup.value }
    val pendingRoomColor = +ColorSetting("Pending Room", Color(0xFF3E3E48.toInt()), true, desc = "Color for predicted unexplored rooms.").withDependency { roomColorsGroup.value }
    val unknownRoomColor = +ColorSetting("Unknown Room", Color(0xFF28282E.toInt()), true, desc = "Color for unknown/unclassified rooms.").withDependency { roomColorsGroup.value }

    /** Replaces legacy bright cyan (#4ADCF8) imported pending room colors with neutral slate gray. */
    fun sanitizeLegacyPendingColor() {
        val c = pendingRoomColor.value.rgba
        if ((c and 0x00FFFFFF) == 0x004ADCF8) {
            pendingRoomColor.value = Color(0xFF3E3E48.toInt())
        }
    }

    // --- Door Colors group (1 + 5 = 6) ---
    val doorColorsGroup = +DropdownSetting("Door Colors", false, desc = "Colors for each dungeon door type.")
    val normalDoorColor = +ColorSetting("Normal Door", Color(0xFF6B3A11.toInt()), true, desc = "Color for normal unlocked doors.").withDependency { doorColorsGroup.value }
    val witherDoorColor = +ColorSetting("Wither Door", Color(0xFF0A0A0A.toInt()), true, desc = "Color for locked Wither doors.").withDependency { doorColorsGroup.value }
    val bloodDoorColor = +ColorSetting("Blood Door", Color(0xFFFF2222.toInt()), true, desc = "Color for the Blood door.").withDependency { doorColorsGroup.value }
    val fairyDoorColor = +ColorSetting("Fairy Door", Color(0xFFF27FA5.toInt()), true, desc = "Color for the Fairy door.").withDependency { doorColorsGroup.value }
    val unknownDoorColor = +ColorSetting("Unknown Door", Color(0xFF44444E.toInt()), true, desc = "Color for unknown doors.").withDependency { doorColorsGroup.value }

    // --- Extra toggles (5) ---
    val legitMap = +BooleanSetting("Legit Map", true, desc = "Only show rooms and doors discovered on the dungeon map item (no pre-run or behind-door scan).")
    val showCheckmarks = +BooleanSetting("Show Checkmarks", true, desc = "Draw white, green, and failed checkmarks on dungeon rooms.")
    val showMapInfo = +BooleanSetting("Show Map Info", true, desc = "Show score, secrets, crypts, deaths, and mimic below the map.")
    val hideInBoss = +BooleanSetting("Hide In Boss", true, desc = "Hide the dungeon map during the boss fight.")
    val disablePrediction = +BooleanSetting("Disable Prediction", true, desc = "Disable frontier prediction for adjacent unexplored rooms.")
    val parseMapWebsocket = +BooleanSetting("Parse map websocket", false, desc = "Accept and parse optional map websocket sync packets.")

    val doorGraph = DungeonDoorGraph()
    val socketParser = MapSocketParser()

    private val textureId: Identifier = Identifier.fromNamespaceAndPath("adm", "ec_dungeon_map")
    private var backingImage: NativeImage? = null
    private var backingTexture: DynamicTexture? = null
    private var bakedChanges = -1
    private var bakedMapVersion = -1
    private var bakedLegit = true
    private var bakedPaletteHash = 0L
    private var bakedPredictionOff = true
    private val playerMarkers = ArrayList<MapPlayerMarker>(8)
    private val skinCache = HashMap<String, Identifier>(8)
    private var mimicCell = -1
    private var hudRegistered = false
    private const val INFO_FOOTER_H = 22

    private val hudFeature = object : Feature("ec_dungeon_map_hud", enabled) {}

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
                        HudEngine.mix(currentPalette().contentHash(), Dungeon.changes),
                        DungeonMapItemTracker.version * 31 + DungeonScore.version,
                    )
                }
            },
            bake = { canvas, example ->
                val h = MapGeometry.MAP_SIZE + if (showMapInfo.value) INFO_FOOTER_H else 0
                if (example) drawExample(canvas)
                MapGeometry.MAP_SIZE to h
            },
            live = { g, kh -> drawLive(g, kh) },
        )
        runCatching { HudEngine.register(kitHud) }
    }

    fun reset() {
        bakedChanges = -1
        bakedMapVersion = -1
        bakedPaletteHash = 0L
        mimicCell = -1
        playerMarkers.clear()
        skinCache.clear()
        doorGraph.reset()
        socketParser.reset()
        DungeonMapItemTracker.reset()
    }

    fun setMimicRoomCell(cell: Int) {
        if (cell in 0..35 && mimicCell != cell) {
            mimicCell = cell
            bakedChanges = -1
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

    private fun drawLive(g: GuiGraphicsExtractor, hud: HudElement) {
        if (!enabled || !Core.inDungeon || (hideInBoss.value && DungeonUtils.inBoss) || Dungeon.rooms.isEmpty()) return
        val pos = livePlayerPos() ?: return
        if (!MapGeometry.isInsideGrid(pos.first, pos.second)) return

        socketParser.enabled = parseMapWebsocket.value
        val palette = currentPalette()
        val pHash = palette.contentHash()
        val predOff = disablePrediction.value
        val legit = legitMap.value
        val mapVer = DungeonMapItemTracker.version
        if (bakedChanges != Dungeon.changes || bakedMapVersion != mapVer || bakedLegit != legit || bakedPaletteHash != pHash || bakedPredictionOff != predOff) {
            bake(palette, predOff, legit)
            bakedPaletteHash = pHash
            bakedPredictionOff = predOff
            bakedLegit = legit
            bakedMapVersion = mapVer
            bakedChanges = Dungeon.changes
            doorGraph.rebuildFromLine()
        }

        val size = MapGeometry.MAP_SIZE
        g.pose().pushMatrix()
        try {
            g.pose().translate(hud.x.toFloat(), hud.y.toFloat())
            g.pose().scale(hud.scale, hud.scale)
            g.blit(RenderPipelines.GUI_TEXTURED, textureId, 0, 0, 0f, 0f, size, size, size, size)
            drawRoomLabels(g, legit)
            if (showCheckmarks.value) drawCheckmarks(g, legit)
            collectPlayerMarkers()
            drawPlayers(g)
            if (showMapInfo.value) drawMapInfo(g, palette, size)
        } finally {
            g.pose().popMatrix()
        }
    }

    private fun drawExample(c: Canvas) {
        val palette = currentPalette()
        val size = MapGeometry.MAP_SIZE
        c.fill(0, 0, size, size, palette.background)
        c.border(0, 0, size, size, palette.backgroundOutline)

        val occupied = HashMap<Int, MapRoomKind>()
        var sampleNormalIdx = 0
        for (room in SampleMapLayout.rooms) {
            val col = if (room.kind == MapRoomKind.NORMAL && sampleNormalIdx++ % 2 == 0) {
                palette.roomNormalCleared
            } else {
                palette.roomColor(room.kind)
            }
            for (cell in room.cells) {
                occupied[cell] = room.kind
                val x = MapGeometry.cellPixelOrigin(cell / 6)
                val z = MapGeometry.cellPixelOrigin(cell % 6)
                c.fill(x, z, x + MapGeometry.CELL_PX, z + MapGeometry.CELL_PX, col)
            }
            if (room.cells.size == 2) {
                val a = room.cells[0]
                val b = room.cells[1]
                if (b - a == 6) {
                    val x = MapGeometry.cellPixelOrigin(a / 6) + MapGeometry.CELL_PX
                    val z = MapGeometry.cellPixelOrigin(a % 6)
                    c.fill(x, z, x + MapGeometry.GAP_PX, z + MapGeometry.CELL_PX, col)
                }
            }
        }
        for (door in SampleMapLayout.doors) {
            val col = palette.doorColor(door.kind)
            val x = MapGeometry.cellPixelOrigin(door.cellI)
            val z = MapGeometry.cellPixelOrigin(door.cellJ)
            val off = (MapGeometry.CELL_PX - MapGeometry.DOOR_THICK_PX) / 2
            if (door.isEast) {
                c.fill(x + MapGeometry.CELL_PX, z + off, x + MapGeometry.CELL_PX + MapGeometry.GAP_PX, z + off + MapGeometry.DOOR_THICK_PX, col)
            } else {
                c.fill(x + off, z + MapGeometry.CELL_PX, x + off + MapGeometry.DOOR_THICK_PX, z + MapGeometry.CELL_PX + MapGeometry.GAP_PX, col)
            }
        }
        val px = MapGeometry.cellPixelOrigin(2) + MapGeometry.CELL_PX / 2
        val pz = MapGeometry.cellPixelOrigin(2) + MapGeometry.CELL_PX / 2
        c.fill(px - 2, pz - 2, px + 2, pz + 2, 0xFFFFFFFF.toInt())
    }

    private fun bake(palette: MapPalette, predOff: Boolean, legit: Boolean) {
        val size = MapGeometry.MAP_SIZE
        val img = backingImage ?: NativeImage(size, size, true).also {
            backingImage = it
            backingTexture = DynamicTexture({ "adm ec dungeon map" }, it).also { tex ->
                mc.textureManager.register(textureId, tex)
            }
        }

        // Background + outline frame.
        img.fillRect(0, 0, size, size, palette.background)
        if ((palette.backgroundOutline ushr 24) != 0) {
            img.fillRect(0, 0, size, 1, palette.backgroundOutline)
            img.fillRect(0, size - 1, size, 1, palette.backgroundOutline)
            img.fillRect(0, 0, 1, size, palette.backgroundOutline)
            img.fillRect(size - 1, 0, 1, size, palette.backgroundOutline)
        }

        val cells = Dungeon.cells
        if (!predOff && !legit) {
            val pending = MapFrontierPredictor.predictedPendingCells(cells, Dungeon.doors)
            for (n in pending) {
                val x = MapGeometry.cellPixelOrigin(n / 6)
                val z = MapGeometry.cellPixelOrigin(n % 6)
                img.fillRect(x, z, MapGeometry.CELL_PX, MapGeometry.CELL_PX, palette.roomPending)
            }
        }

        val hasMap = DungeonMapItemTracker.hasMapData
        val drawnCells = BooleanArray(36)
        for (room in Dungeon.rooms) {
            val baseKind = MapRoomKind.fromCatalogueType(room.kind.type)
            val isEntrance = baseKind == MapRoomKind.ENTRANCE
            val onMap = isEntrance || (hasMap && DungeonMapItemTracker.isRoomOnMap(room.cells))
            if (legit && !onMap) continue
            val explored = isEntrance || (hasMap && DungeonMapItemTracker.isRoomExplored(room.cells))
            val isMimic = explored && mimicCell >= 0 && mimicCell in room.cells
            val cm = if (explored && hasMap) DungeonMapItemTracker.roomCheckmark(room.cells) else MapCheckmark.NONE
            val isClearedNormal = baseKind == MapRoomKind.NORMAL && (cm == MapCheckmark.WHITE || cm == MapCheckmark.GREEN)
            val col = when {
                isMimic -> palette.roomColor(MapRoomKind.MIMIC)
                explored && isClearedNormal -> palette.roomNormalCleared
                explored -> palette.roomColor(baseKind)
                onMap -> palette.roomUnknown
                else -> palette.roomUnknown
            }
            for (n in room.cells) {
                if (n in 0..35) drawnCells[n] = true
                val i = n / 6
                val j = n % 6
                val x = MapGeometry.cellPixelOrigin(i)
                val z = MapGeometry.cellPixelOrigin(j)
                img.fillRect(x, z, MapGeometry.CELL_PX, MapGeometry.CELL_PX, col)
                val east = i < 5 && cells[n + 6] === room
                val south = j < 5 && cells[n + 1] === room
                if (east) img.fillRect(x + MapGeometry.CELL_PX, z, MapGeometry.GAP_PX, MapGeometry.CELL_PX, col)
                if (south) img.fillRect(x, z + MapGeometry.CELL_PX, MapGeometry.CELL_PX, MapGeometry.GAP_PX, col)
                if (east && south && cells[n + 7] === room) {
                    img.fillRect(x + MapGeometry.CELL_PX, z + MapGeometry.CELL_PX, MapGeometry.GAP_PX, MapGeometry.GAP_PX, col)
                }
            }
        }
        // Draw undiscovered '?' rooms (or any map-visible cells) not yet scanned into Dungeon.rooms.
        if (hasMap) {
            for (n in 0 until 36) {
                if (drawnCells[n] || !DungeonMapItemTracker.isCellOnMap(n)) continue
                val i = n / 6
                val j = n % 6
                val x = MapGeometry.cellPixelOrigin(i)
                val z = MapGeometry.cellPixelOrigin(j)
                val cellExplored = DungeonMapItemTracker.isCellExplored(n)
                val cellCm = if (cellExplored) DungeonMapItemTracker.checkmarkOfCell(n) else MapCheckmark.NONE
                val col = when {
                    !cellExplored -> palette.roomUnknown
                    cellCm == MapCheckmark.WHITE || cellCm == MapCheckmark.GREEN -> palette.roomNormalCleared
                    else -> palette.roomNormal
                }
                img.fillRect(x, z, MapGeometry.CELL_PX, MapGeometry.CELL_PX, col)
            }
        }

        val off = (MapGeometry.CELL_PX - MapGeometry.DOOR_THICK_PX) / 2
        for (edge in 0 until 72) {
            val doorRaw = Dungeon.door(edge) ?: continue
            val n = edge / 2
            val i = n / 6
            val j = n % 6
            val isEast = (edge and 1) == 1
            val ni = if (isEast) i + 1 else i
            val nj = if (isEast) j else j + 1
            val neighbor = if (ni in 0..5 && nj in 0..5) ni * 6 + nj else -1
            if (legit) {
                val doorVisible = hasMap && DungeonMapItemTracker.isDoorVisible(edge)
                val adjExplored = (cells[n]?.kind?.type?.equals("entrance", true) == true) ||
                    (hasMap && (DungeonMapItemTracker.isCellExplored(n) || (neighbor >= 0 && DungeonMapItemTracker.isCellExplored(neighbor))))
                if (!doorVisible && !adjExplored) continue
            }
            val col = palette.doorColor(MapDoorKind.fromCatalogueDoor(doorRaw))
            val x = MapGeometry.cellPixelOrigin(i)
            val z = MapGeometry.cellPixelOrigin(j)
            if (!isEast) {
                img.fillRect(x + off, z + MapGeometry.CELL_PX, MapGeometry.DOOR_THICK_PX, MapGeometry.GAP_PX, col)
            } else {
                img.fillRect(x + MapGeometry.CELL_PX, z + off, MapGeometry.GAP_PX, MapGeometry.DOOR_THICK_PX, col)
            }
        }

        backingTexture?.upload()
    }

    private fun drawRoomLabels(g: GuiGraphicsExtractor, legit: Boolean) {
        val option = roomText.value
        if (option == RoomTextOption.NONE) return
        val font = mc.font
        val scale = textScaling.value.coerceIn(0.25f, 2f)
        val hasMap = DungeonMapItemTracker.hasMapData

        for (room in Dungeon.rooms) {
            if (room.cells.isEmpty()) continue
            val isEntrance = room.kind.type.equals("entrance", ignoreCase = true)
            val explored = isEntrance || (hasMap && DungeonMapItemTracker.isRoomExplored(room.cells))
            if (legit && !explored) continue
            val maxSec = room.kind.secrets.coerceAtLeast(0)
            val cm = DungeonMapItemTracker.roomCheckmark(room.cells)
            val foundSec = if (maxSec > 0) {
                val scanRoom = adm.ec.skyblock.DungeonScan.rooms.firstOrNull { sr ->
                    sr.gridTiles.any { t -> (t.x * 6 + t.z) in room.cells } ||
                        (sr.name.isNotEmpty() && sr.name.equals(room.kind.name, ignoreCase = true))
                }
                when {
                    cm == MapCheckmark.GREEN -> maxSec
                    scanRoom != null -> scanRoom.foundSecrets.coerceIn(0, maxSec)
                    else -> 0
                }
            } else -1
            val lines = when (option) {
                RoomTextOption.NONE -> continue
                RoomTextOption.NAME -> if (room.kind.name.length > 10 && ' ' in room.kind.name) room.kind.name.split(' ', limit = 2) else listOf(room.kind.name)
                RoomTextOption.SECRETS -> if (maxSec > 0) listOf("$foundSec/$maxSec") else continue
                RoomTextOption.BOTH -> {
                    val out = ArrayList<String>(2)
                    out.add(room.kind.name)
                    if (maxSec > 0) out.add("$foundSec/$maxSec")
                    out
                }
            }
            val textCol = when {
                !explored -> 0xFF999999.toInt()
                cm == MapCheckmark.GREEN -> 0xFF55FF55.toInt()
                cm == MapCheckmark.WHITE -> 0xFFFFFFFF.toInt()
                cm == MapCheckmark.FAILED -> 0xFFFF5555.toInt()
                else -> 0xFFEEEEEE.toInt()
            }
            val secCol = when {
                foundSec >= maxSec && maxSec > 0 -> 0xFF55FF55.toInt()
                foundSec > 0 -> 0xFFFFFF55.toInt()
                else -> 0xFFAAAAAA.toInt()
            }
            var sx = 0f
            var sz = 0f
            for (n in room.cells) {
                sx += MapGeometry.cellPixelOrigin(n / 6) + MapGeometry.CELL_PX * 0.5f
                sz += MapGeometry.cellPixelOrigin(n % 6) + MapGeometry.CELL_PX * 0.5f
            }
            val cx = sx / room.cells.size
            val cz = sz / room.cells.size
            g.pose().pushMatrix()
            try {
                g.pose().translate(cx, cz)
                g.pose().scale(scale, scale)
                val totalH = lines.size * font.lineHeight
                var ly = -totalH / 2
                for ((li, ln) in lines.withIndex()) {
                    val tw = font.width(ln)
                    val col = if (option == RoomTextOption.SECRETS || (option == RoomTextOption.BOTH && li == lines.lastIndex && maxSec > 0)) secCol else textCol
                    g.text(font, ln, -tw / 2, ly, col, true)
                    ly += font.lineHeight
                }
            } finally {
                g.pose().popMatrix()
            }
        }
    }

    private fun drawCheckmarks(g: GuiGraphicsExtractor, legit: Boolean) {
        val font = mc.font
        val hasMap = DungeonMapItemTracker.hasMapData
        val coveredCells = BooleanArray(36)
        for (room in Dungeon.rooms) {
            if (room.cells.isEmpty()) continue
            for (c in room.cells) if (c in 0..35) coveredCells[c] = true
            val isEntrance = room.kind.type.equals("entrance", ignoreCase = true)
            if (isEntrance) continue
            val onMap = hasMap && DungeonMapItemTracker.isRoomOnMap(room.cells)
            if (legit && !onMap) continue
            val explored = hasMap && DungeonMapItemTracker.isRoomExplored(room.cells)
            val cm = DungeonMapItemTracker.roomCheckmark(room.cells)
            val (glyph, col) = when {
                !explored && onMap -> "?" to 0xFFAAAAAA.toInt()
                cm == MapCheckmark.GREEN -> "✓" to 0xFF55FF55.toInt()
                cm == MapCheckmark.WHITE -> "✓" to 0xFFFFFFFF.toInt()
                cm == MapCheckmark.FAILED -> "✕" to 0xFFFF5555.toInt()
                cm == MapCheckmark.UNEXPLORED -> "?" to 0xFFAAAAAA.toInt()
                else -> continue
            }
            var sx = 0f
            var sz = 0f
            for (n in room.cells) {
                sx += MapGeometry.cellPixelOrigin(n / 6) + MapGeometry.CELL_PX * 0.5f
                sz += MapGeometry.cellPixelOrigin(n % 6) + MapGeometry.CELL_PX * 0.5f
            }
            val cx = sx / room.cells.size
            val cz = sz / room.cells.size
            g.pose().pushMatrix()
            try {
                g.pose().translate(cx, cz)
                g.pose().scale(0.85f, 0.85f)
                val tw = font.width(glyph)
                g.text(font, glyph, -tw / 2, -font.lineHeight / 2, col, true)
            } finally {
                g.pose().popMatrix()
            }
        }
        if (hasMap) {
            for (n in 0 until 36) {
                if (coveredCells[n] || !DungeonMapItemTracker.isCellOnMap(n) || DungeonMapItemTracker.isCellExplored(n)) continue
                val cx = MapGeometry.cellPixelOrigin(n / 6) + MapGeometry.CELL_PX * 0.5f
                val cz = MapGeometry.cellPixelOrigin(n % 6) + MapGeometry.CELL_PX * 0.5f
                g.pose().pushMatrix()
                try {
                    g.pose().translate(cx, cz)
                    g.pose().scale(0.85f, 0.85f)
                    val tw = font.width("?")
                    g.text(font, "?", -tw / 2, -font.lineHeight / 2, 0xFFAAAAAA.toInt(), true)
                } finally {
                    g.pose().popMatrix()
                }
            }
        }
    }

    private fun dimArgb(rgba: Int, factor: Float = 0.5f): Int {
        val a = rgba and 0xFF000000.toInt()
        val r = (((rgba ushr 16) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        val g = (((rgba ushr 8) and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        val b = ((rgba and 0xFF) * factor).roundToInt().coerceIn(0, 255)
        return a or (r shl 16) or (g shl 8) or b
    }

    private fun drawMapInfo(g: GuiGraphicsExtractor, palette: MapPalette, size: Int) {
        val font = mc.font
        val y0 = size + 1
        val y1 = size + INFO_FOOTER_H
        g.fill(0, y0, size, y1, palette.background)
        if ((palette.backgroundOutline ushr 24) != 0) {
            g.fill(0, y0, size, y0 + 1, palette.backgroundOutline)
            g.fill(0, y1 - 1, size, y1, palette.backgroundOutline)
            g.fill(0, y0, 1, y1, palette.backgroundOutline)
            g.fill(size - 1, y0, size, y1, palette.backgroundOutline)
        }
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
            g.pose().translate(size * 0.5f, y0 + 3f)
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
            // Strictly ignore mobs/NPCs/decoys (only real v4 UUID party members are teammates).
            if (!isSelf) {
                if (!showTeammates.value || !isValidTeammatePlayer(player.uuid, pName, party)) continue
            }
            val px = net.minecraft.util.Mth.lerp(ptD, player.xo, player.x)
            val pz = net.minecraft.util.Mth.lerp(ptD, player.zo, player.z)
            if (!MapGeometry.isInsideGrid(px, pz)) continue
            val yaw = net.minecraft.util.Mth.rotLerp(pt, player.yRotO, player.yRot)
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

        // Fall back to Hypixel dungeon map decorations for living teammates outside entity tracking distance.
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
                val yaw = if (self != null) net.minecraft.util.Mth.rotLerp(pt, self.yRotO, self.yRot) else if (Pose.yaw.isNaN()) 0f else Pose.yaw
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
        // Always draw self last so you are never hidden beneath teammates.
        playerMarkers.sortBy { if (it.isSelf) 1 else 0 }
    }

    private fun drawPlayers(g: GuiGraphicsExtractor) {
        val font = mc.font
        val headPx = ((8f * playerHeadScale.value).roundToInt() and -2).coerceIn(4, 18)
        val borderPx = playerClassColorSize.value.roundToInt().coerceIn(0, 3)
        val nameScale = playerNamesScaling.value.coerceIn(0.25f, 2f)
        val nameCol = playerNameColor.value.withMinimumAlpha()
        val pScale = playerPointerScale.value.coerceIn(0.5f, 3f)
        val outlineCol = pointerOutline.value.withMinimumAlpha()
        val lcmCol = lcmPointerColor.value.withMinimumAlpha()

        for (m in playerMarkers) {
            if (m.isDead) continue
            val mx = MapGeometry.worldToPixel(m.worldX)
            val mz = MapGeometry.worldToPixel(m.worldZ)
            val showHead = (m.skinId != null) && (!m.isSelf || ownPlayerHead.value)

            if (showHead && m.skinId != null) {
                g.pose().pushMatrix()
                try {
                    g.pose().translate(mx, mz)
                    val half = headPx * 0.5f
                    val hx = -headPx / 2
                    val hz = -headPx / 2
                    if (borderPx > 0) {
                        g.fill(hx - borderPx, hz - borderPx, hx + headPx + borderPx, hz + headPx + borderPx, m.classColorRgba)
                    }
                    PlayerFaceExtractor.extractRenderState(g, m.skinId, hx, hz, headPx, true, false, -1)
                    // Draw a crisp directional facing chevron just outside the head border so yaw is always clear.
                    val arrowColor = if (m.isSelf) 0xFFFFFFFF.toInt() else m.classColorRgba
                    drawHeadFacingArrow(g, half + borderPx, m.yaw, arrowColor, outlineCol)
                } finally {
                    g.pose().popMatrix()
                }
            } else {
                val col = if (m.isLcm) lcmCol else if (m.isSelf) 0xFFFFFFFF.toInt() else m.classColorRgba
                drawPointer(g, mx, mz, m.yaw, col, outlineCol, pScale)
            }

            if (!m.isSelf && m.name.isNotEmpty()) {
                g.pose().pushMatrix()
                try {
                    g.pose().translate(mx, mz + headPx * 0.55f + 2f)
                    g.pose().scale(nameScale, nameScale)
                    val tw = font.width(m.name)
                    g.text(font, m.name, -tw / 2, 0, nameCol, true)
                } finally {
                    g.pose().popMatrix()
                }
            }
        }
    }

    private fun drawHeadFacingArrow(
        g: GuiGraphicsExtractor,
        radius: Float,
        yaw: Float,
        fillRgba: Int,
        outlineRgba: Int,
    ) {
        val hasOutline = (outlineRgba ushr 24) != 0
        val rad = Math.toRadians(yaw.toDouble()).toFloat()
        g.pose().pushMatrix()
        try {
            g.pose().rotate(rad)
            val baseY = (radius + 0.5f).roundToInt()
            val tipY = baseY + 3
            val halfW = 2
            for (dy in 0..3) {
                val y = tipY - dy
                val w = (halfW * dy) / 3
                if (hasOutline) g.fill(-w - 1, y, w + 2, y + 1, outlineRgba)
                if (dy in 1..3) g.fill(-w, y, w + 1, y + 1, fillRgba)
            }
            if (hasOutline) g.fill(-halfW - 1, baseY - 1, halfW + 2, baseY, outlineRgba)
        } finally {
            g.pose().popMatrix()
        }
    }

    private fun drawPointer(
        g: GuiGraphicsExtractor,
        cx: Float,
        cz: Float,
        yaw: Float,
        fillRgba: Int,
        outlineRgba: Int,
        scale: Float,
    ) {
        val r = (2f * scale).roundToInt().coerceAtLeast(1)
        val hasOutline = (outlineRgba ushr 24) != 0

        when (pointerStyle.value) {
            PointerStyle.DOT -> {
                g.pose().pushMatrix()
                try {
                    g.pose().translate(cx, cz)
                    if (hasOutline) g.fill(-r - 1, -r - 1, r + 2, r + 2, outlineRgba)
                    g.fill(-r, -r, r + 1, r + 1, fillRgba)
                } finally {
                    g.pose().popMatrix()
                }
            }
            PointerStyle.CROSS -> {
                g.pose().pushMatrix()
                try {
                    g.pose().translate(cx, cz)
                    if (hasOutline) {
                        g.fill(-r - 2, -1, r + 3, 2, outlineRgba)
                        g.fill(-1, -r - 2, 2, r + 3, outlineRgba)
                    }
                    g.fill(-r - 1, 0, r + 2, 1, fillRgba)
                    g.fill(0, -r - 1, 1, r + 2, fillRgba)
                } finally {
                    g.pose().popMatrix()
                }
            }
            PointerStyle.ARROW, PointerStyle.TRIANGLE -> {
                // Minecraft yaw: 0 = +Z (south), 90 = -X (west), 180 = -Z (north), -90 = +X (east)
                val rad = Math.toRadians(yaw.toDouble()).toFloat()
                g.pose().pushMatrix()
                try {
                    g.pose().translate(cx, cz)
                    g.pose().rotate(rad)
                    val s = scale.coerceIn(0.6f, 2.2f)
                    val tipY = (4f * s).roundToInt()
                    val backY = -(3f * s).roundToInt()
                    val halfW = (3f * s).roundToInt()
                    // Pointed tip at tipY (dy = 0 -> w = 0), wide flat base at backY (dy = totalRows -> w = halfW).
                    val totalRows = (tipY - backY).coerceAtLeast(3)
                    for (dy in 0..totalRows) {
                        val t = dy.toFloat() / totalRows.toFloat()
                        val w = (halfW * t).roundToInt()
                        val y = tipY - dy
                        if (hasOutline) {
                            g.fill(-w - 1, y, w + 2, y + 1, outlineRgba)
                        }
                        if (dy in 1 until totalRows) {
                            g.fill(-w, y, w + 1, y + 1, fillRgba)
                        }
                    }
                    if (hasOutline) {
                        g.fill(-halfW - 1, backY - 1, halfW + 2, backY, outlineRgba)
                    }
                } finally {
                    g.pose().popMatrix()
                }
            }
        }
    }
}
